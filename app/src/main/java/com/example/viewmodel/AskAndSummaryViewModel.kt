package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DataUiState
import com.example.data.RevisionNote
import com.example.data.TopicAnswerState
import com.example.data.TopicSummaryResult
import com.example.data.UpscAiRepository
import com.example.data.UpscFirestoreRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "AskSummaryVM"
private const val STOP_TIMEOUT_MILLIS = 5000L

sealed interface SummaryGenState {
    data object Idle : SummaryGenState
    data object Loading : SummaryGenState
    data class Success(val result: TopicSummaryResult, val isSaved: Boolean = false) : SummaryGenState
    data class Error(val message: String) : SummaryGenState
}

class AskAndSummaryViewModel(
    private val aiRepository: UpscAiRepository,
    private val firestoreRepository: UpscFirestoreRepository,
    private val currentUserId: String
) : ViewModel() {

    private var activeAskJob: Job? = null

    private val _askState = MutableStateFlow(TopicAnswerState())
    val askState: StateFlow<TopicAnswerState> = _askState.asStateFlow()

    private val _summaryGenState = MutableStateFlow<SummaryGenState>(SummaryGenState.Idle)
    val summaryGenState: StateFlow<SummaryGenState> = _summaryGenState.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    // Two-tier Flow error unwrapping protecting Compose from cancellation crashes
    val savedNotesState: StateFlow<DataUiState<List<RevisionNote>>> =
        firestoreRepository.observeRevisionNotes(currentUserId)
            .map<List<RevisionNote>, DataUiState<List<RevisionNote>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing revision notes", rootError)
                emit(DataUiState.Error(rootError.localizedMessage ?: "Failed to load saved revision notes."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = DataUiState.Loading
            )

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    fun askTopic(query: String, subjectFocus: String) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return

        activeAskJob?.cancel()
        activeAskJob = viewModelScope.launch {
            _askState.value = TopicAnswerState(
                query = cleanQuery,
                subject = subjectFocus,
                markdownContent = "",
                webSources = emptyList(),
                isStreaming = true,
                isCompleted = false,
                isSaved = false,
                errorMessage = null
            )
            try {
                aiRepository.askTopicStream(cleanQuery, subjectFocus).collect { update ->
                    _askState.update { current ->
                        current.copy(
                            markdownContent = update.accumulatedText,
                            webSources = update.webSources,
                            isStreaming = true
                        )
                    }
                }
                if (_askState.value.markdownContent.isBlank()) {
                    _askState.update {
                        it.copy(
                            isStreaming = false,
                            errorMessage = "No response was generated. Please refine your UPSC topic and retry."
                        )
                    }
                } else {
                    _askState.update { it.copy(isStreaming = false, isCompleted = true) }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Topic answer timed out", e)
                _askState.update {
                    it.copy(
                        isStreaming = false,
                        errorMessage = "Request timed out after 60 seconds. Please try again."
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Topic answer failed", e)
                _askState.update {
                    it.copy(
                        isStreaming = false,
                        errorMessage = e.localizedMessage ?: "Could not fetch answer. Check connection and try again."
                    )
                }
            }
        }
    }

    fun saveCurrentAnswerToVault() {
        val current = _askState.value
        if (current.markdownContent.isBlank() || current.isSaved) return

        viewModelScope.launch {
            val parsed = parseMarkdownAnswerForVault(
                title = current.query,
                subject = current.subject,
                markdown = current.markdownContent,
                webSources = current.webSources.map { it.title }
            )
            val result = firestoreRepository.saveRevisionNote(
                title = parsed.title,
                subject = parsed.subject,
                noteType = "ANSWER",
                gist = parsed.gist,
                bulletPoints = parsed.bulletPoints,
                prelimsFacts = parsed.prelimsFacts,
                mainsAngle = parsed.mainsAngle,
                mnemonic = parsed.mnemonic,
                sources = parsed.sources
            )
            result.fold(
                onSuccess = {
                    _askState.update { it.copy(isSaved = true) }
                    _feedbackMessage.value = "Saved concise brief to your Revision Vault."
                },
                onFailure = { err ->
                    _feedbackMessage.value = err.localizedMessage ?: "Could not save note."
                }
            )
        }
    }

    fun generateQuickSummary(topic: String, subject: String) {
        val cleanTopic = topic.trim()
        if (cleanTopic.isBlank()) return

        viewModelScope.launch {
            _summaryGenState.value = SummaryGenState.Loading
            try {
                val summary = aiRepository.generateSummary(cleanTopic, subject)
                _summaryGenState.value = SummaryGenState.Success(summary, isSaved = false)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Summary generation timed out", e)
                _summaryGenState.value = SummaryGenState.Error("Summary timed out after 60 seconds. Please retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Summary generation failed", e)
                _summaryGenState.value = SummaryGenState.Error(
                    e.localizedMessage ?: "Failed to generate summary."
                )
            }
        }
    }

    fun saveGeneratedSummaryToVault() {
        val state = _summaryGenState.value
        if (state !is SummaryGenState.Success || state.isSaved) return
        val s = state.result

        viewModelScope.launch {
            val result = firestoreRepository.saveRevisionNote(
                title = s.title,
                subject = s.subject,
                noteType = "SUMMARY",
                gist = s.gist,
                bulletPoints = s.bulletPoints,
                prelimsFacts = s.prelimsFacts,
                mainsAngle = s.mainsAngle,
                mnemonic = s.mnemonic,
                sources = s.sources
            )
            result.fold(
                onSuccess = {
                    _summaryGenState.value = state.copy(isSaved = true)
                    _feedbackMessage.value = "Summary card saved to your Revision Vault."
                },
                onFailure = { err ->
                    _feedbackMessage.value = err.localizedMessage ?: "Could not save summary."
                }
            )
        }
    }

    fun togglePinNote(note: RevisionNote) {
        viewModelScope.launch {
            val result = firestoreRepository.togglePinNote(note.id, !note.pinned)
            result.onFailure { err ->
                _feedbackMessage.value = err.localizedMessage ?: "Could not update pin status."
            }
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch {
            val result = firestoreRepository.deleteRevisionNote(noteId)
            result.fold(
                onSuccess = { _feedbackMessage.value = "Removed note from Revision Vault." },
                onFailure = { err -> _feedbackMessage.value = err.localizedMessage ?: "Failed to delete note." }
            )
        }
    }

    private fun parseMarkdownAnswerForVault(
        title: String,
        subject: String,
        markdown: String,
        webSources: List<String>
    ): TopicSummaryResult {
        val sections = LinkedHashMap<String, MutableList<String>>()
        var currentHeader = "GIST"
        sections[currentHeader] = mutableListOf()

        markdown.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.startsWith("##")) {
                currentHeader = line.removePrefix("##").trim().uppercase()
                sections.putIfAbsent(currentHeader, mutableListOf())
            } else if (line.isNotBlank()) {
                sections.getOrPut(currentHeader) { mutableListOf() }.add(line)
            }
        }

        fun findLines(vararg keywords: String): List<String> {
            return sections.entries
                .firstOrNull { (k, _) -> keywords.any { kw -> k.contains(kw, ignoreCase = true) } }
                ?.value
                ?.map { it.removePrefix("- ").removePrefix("* ").removePrefix("• ").replace("**", "").trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
        }

        val gist = findLines("GIST", "CORE").joinToString(" ")
            .ifBlank { markdown.replace("#", "").replace("**", "").trim().take(320) }
        val bullets = findLines("HIGH-YIELD", "REVISION", "POINTS")
            .ifEmpty {
                markdown.lines()
                    .map { it.trim() }
                    .filter { it.startsWith("-") || it.startsWith("*") || it.startsWith("•") }
                    .map { it.drop(1).replace("**", "").trim() }
                    .filter { it.isNotBlank() }
                    .ifEmpty { listOf(gist) }
            }
        val prelims = findLines("PRELIMS", "TRAP")
        val mains = findLines("MAINS", "GS RELEVANCE").joinToString(" ")
        val mnemonic = findLines("MEMORY", "HOOK", "MNEMONIC").joinToString(" ")
        val parsedSources = (findLines("AUTHENTIC", "SOURCE") + webSources).distinct()

        return TopicSummaryResult(
            title = title,
            subject = subject.ifBlank { "General Studies" },
            gist = gist,
            bulletPoints = bullets,
            prelimsFacts = prelims,
            mainsAngle = mains,
            mnemonic = mnemonic,
            sources = parsedSources.ifEmpty { listOf("NCERT / Standard UPSC Reference") }
        )
    }
}
