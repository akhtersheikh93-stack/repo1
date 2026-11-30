package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DailyQuizPayload
import com.example.data.DataUiState
import com.example.data.QuizAttempt
import com.example.data.QuizQuestionRecord
import com.example.data.UpscAiRepository
import com.example.data.UpscFirestoreRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private const val TAG = "QuizViewModel"
private const val STOP_TIMEOUT_MILLIS = 5000L

data class SubjectMasteryStat(
    val subject: String,
    val attemptCount: Int,
    val avgAccuracy: Int,
    val questionsSolved: Int
)

data class TrendPoint(
    val label: String,
    val accuracyPercent: Int,
    val upscScore: Double
)

data class QuizProgressAnalytics(
    val todayDateKey: String = currentDateKey(),
    val completedTodayCount: Int = 0,
    val questionsTodayCount: Int = 0,
    val currentStreakDays: Int = 0,
    val totalAttempts: Int = 0,
    val totalQuestionsSolved: Int = 0,
    val avgAccuracyPercent: Int = 0,
    val bestUpscScore: Double = 0.0,
    val trendPoints: List<TrendPoint> = emptyList(),
    val subjectMastery: List<SubjectMasteryStat> = emptyList()
)

sealed interface QuizSessionState {
    data object Hub : QuizSessionState
    data class Generating(val topic: String, val subject: String) : QuizSessionState
    data class Active(
        val payload: DailyQuizPayload,
        val currentIndex: Int = 0,
        val selectedAnswers: Map<Int, Int> = emptyMap(),
        val elapsedSeconds: Int = 0,
        val isSubmitting: Boolean = false
    ) : QuizSessionState
    data class Review(
        val attempt: QuizAttempt,
        val savedQuestionIndices: Set<Int> = emptySet()
    ) : QuizSessionState
    data class Error(val message: String) : QuizSessionState
}

fun currentDateKey(offsetDays: Int = 0): String {
    val cal = Calendar.getInstance()
    if (offsetDays != 0) cal.add(Calendar.DAY_OF_YEAR, offsetDays)
    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    return sdf.format(cal.time)
}

fun formatPrettyDate(): String {
    val sdf = SimpleDateFormat("EEE, dd MMM yyyy", Locale.US)
    return sdf.format(Date())
}

class QuizViewModel(
    private val aiRepository: UpscAiRepository,
    private val firestoreRepository: UpscFirestoreRepository,
    private val currentUserId: String
) : ViewModel() {

    private var timerJob: Job? = null

    private val _sessionState = MutableStateFlow<QuizSessionState>(QuizSessionState.Hub)
    val sessionState: StateFlow<QuizSessionState> = _sessionState.asStateFlow()

    private val _selectedSubject = MutableStateFlow("GS-II Polity & Constitution")
    val selectedSubject: StateFlow<String> = _selectedSubject.asStateFlow()

    private val _topicInput = MutableStateFlow("Fundamental Rights & Writs (Art. 12–35)")
    val topicInput: StateFlow<String> = _topicInput.asStateFlow()

    private val _difficulty = MutableStateFlow("UPSC Prelims Standard")
    val difficulty: StateFlow<String> = _difficulty.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    val attemptsState: StateFlow<DataUiState<List<QuizAttempt>>> =
        firestoreRepository.observeQuizAttempts(currentUserId)
            .map<List<QuizAttempt>, DataUiState<List<QuizAttempt>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing quiz attempts", rootError)
                emit(DataUiState.Error(rootError.localizedMessage ?: "Failed to load quiz progress."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = DataUiState.Loading
            )

    val analyticsState: StateFlow<QuizProgressAnalytics> = attemptsState
        .map { uiState ->
            when (uiState) {
                is DataUiState.Success -> computeAnalytics(uiState.data)
                else -> QuizProgressAnalytics()
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = QuizProgressAnalytics()
        )

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    fun updateSubject(subject: String) {
        _selectedSubject.value = subject
    }

    fun updateTopicInput(topic: String) {
        _topicInput.value = topic
    }

    fun updateDifficulty(diff: String) {
        _difficulty.value = diff
    }

    fun launchQuizForTopic(topic: String, subject: String) {
        _topicInput.value = topic
        if (subject.isNotBlank() && subject != "General / All GS") {
            _selectedSubject.value = subject
        }
        startDailyMockQuiz()
    }

    fun startDailyMockQuiz() {
        val topic = _topicInput.value.trim().ifBlank { "UPSC General Studies High-Yield Mix" }
        val subject = _selectedSubject.value.trim().ifBlank { "General Studies" }
        val diff = _difficulty.value
        val today = currentDateKey()

        stopTimer()
        viewModelScope.launch {
            _sessionState.value = QuizSessionState.Generating(topic = topic, subject = subject)
            try {
                val payload = aiRepository.generateDailyMockQuiz(
                    topic = topic,
                    subject = subject,
                    difficulty = diff,
                    dateKey = today
                )
                _sessionState.value = QuizSessionState.Active(
                    payload = payload,
                    currentIndex = 0,
                    selectedAnswers = emptyMap(),
                    elapsedSeconds = 0
                )
                startTimer()
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Quiz generation timed out", e)
                _sessionState.value = QuizSessionState.Error(
                    "Mock quiz generation timed out after 60 seconds. Please tap Retry."
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Quiz generation failed", e)
                _sessionState.value = QuizSessionState.Error(
                    e.localizedMessage ?: "Failed to generate 10-question UPSC mock quiz."
                )
            }
        }
    }

    fun selectAnswer(questionIndex: Int, optionIndex: Int) {
        _sessionState.update { state ->
            if (state !is QuizSessionState.Active) return@update state
            val updated = state.selectedAnswers.toMutableMap()
            if (updated[questionIndex] == optionIndex) {
                updated.remove(questionIndex) // Allow deselecting to skip (UPSC negative marking strategy)
            } else {
                updated[questionIndex] = optionIndex
            }
            state.copy(selectedAnswers = updated)
        }
    }

    fun goToQuestion(index: Int) {
        _sessionState.update { state ->
            if (state !is QuizSessionState.Active) return@update state
            val bounded = index.coerceIn(0, state.payload.questions.lastIndex)
            state.copy(currentIndex = bounded)
        }
    }

    fun nextQuestion() {
        val state = _sessionState.value as? QuizSessionState.Active ?: return
        if (state.currentIndex < state.payload.questions.lastIndex) {
            goToQuestion(state.currentIndex + 1)
        }
    }

    fun previousQuestion() {
        val state = _sessionState.value as? QuizSessionState.Active ?: return
        if (state.currentIndex > 0) {
            goToQuestion(state.currentIndex - 1)
        }
    }

    fun submitActiveQuiz() {
        val active = _sessionState.value as? QuizSessionState.Active ?: return
        if (active.isSubmitting) return

        stopTimer()
        _sessionState.value = active.copy(isSubmitting = true)

        val records = active.payload.questions.mapIndexed { idx, q ->
            QuizQuestionRecord(
                question = q.question,
                options = q.options,
                correctIndex = q.correctIndex,
                selectedIndex = active.selectedAnswers[idx] ?: -1,
                explanation = q.explanation,
                source = q.authenticSource,
                subtopic = q.subtopic
            )
        }

        viewModelScope.launch {
            val result = firestoreRepository.saveQuizAttempt(
                topic = active.payload.topic,
                subject = active.payload.subject,
                dateKey = active.payload.dateKey,
                durationSeconds = active.elapsedSeconds,
                records = records
            )
            result.fold(
                onSuccess = { attempt ->
                    _sessionState.value = QuizSessionState.Review(attempt = attempt)
                    _feedbackMessage.value = "Daily 10-Q attempt saved to your progress tracker."
                },
                onFailure = { err ->
                    // Even if cloud save fails, still show local review so aspirant never loses explanations
                    val total = records.size
                    val correct = records.count { it.selectedIndex == it.correctIndex }
                    val skipped = records.count { it.selectedIndex < 0 }
                    val wrong = total - correct - skipped
                    val acc = ((correct.toDouble() / total) * 100.0).roundToInt()
                    val upscScore = (((correct * 2.0 - wrong * (2.0 / 3.0)) * 100.0).roundToInt()) / 100.0
                    val localAttempt = QuizAttempt(
                        id = "",
                        userId = currentUserId,
                        topic = active.payload.topic,
                        subject = active.payload.subject,
                        dateKey = active.payload.dateKey,
                        totalQuestions = total,
                        correctCount = correct,
                        wrongCount = wrong,
                        skippedCount = skipped,
                        accuracyPercent = acc,
                        upscScore = upscScore,
                        durationSeconds = active.elapsedSeconds,
                        sourcesSummary = records.map { it.source }.distinct(),
                        questions = records
                    )
                    _sessionState.value = QuizSessionState.Review(attempt = localAttempt)
                    _feedbackMessage.value = "Review ready (cloud sync error: ${err.localizedMessage ?: "offline"})."
                }
            )
        }
    }

    fun openPastAttempt(attempt: QuizAttempt) {
        stopTimer()
        _sessionState.value = QuizSessionState.Review(attempt = attempt)
    }

    fun exitToHub() {
        stopTimer()
        _sessionState.value = QuizSessionState.Hub
    }

    fun deleteAttempt(attemptId: String) {
        if (attemptId.isBlank()) return
        viewModelScope.launch {
            val result = firestoreRepository.deleteQuizAttempt(attemptId)
            result.fold(
                onSuccess = { _feedbackMessage.value = "Quiz attempt removed from history." },
                onFailure = { err -> _feedbackMessage.value = err.localizedMessage ?: "Could not delete attempt." }
            )
        }
    }

    fun saveQuestionToRevisionVault(questionIndex: Int, record: QuizQuestionRecord, subject: String) {
        viewModelScope.launch {
            val correctOption = record.options.getOrElse(record.correctIndex) { "" }
            val result = firestoreRepository.saveRevisionNote(
                title = record.subtopic.ifBlank { record.question.take(80) },
                subject = subject.ifBlank { "UPSC Prelims Revision" },
                noteType = "SUMMARY",
                gist = "Correct Answer: $correctOption. ${record.explanation}",
                bulletPoints = listOf(
                    "Question Tested: ${record.question}",
                    "Correct Answer: $correctOption",
                    "Key Explanation: ${record.explanation}"
                ),
                prelimsFacts = listOf("Source verified: ${record.source}"),
                mainsAngle = "",
                mnemonic = "",
                sources = listOf(record.source.ifBlank { "NCERT / Standard UPSC Reference" })
            )
            result.fold(
                onSuccess = {
                    _sessionState.update { state ->
                        if (state is QuizSessionState.Review) {
                            state.copy(savedQuestionIndices = state.savedQuestionIndices + questionIndex)
                        } else state
                    }
                    _feedbackMessage.value = "Saved question takeaway to your Revision Vault."
                },
                onFailure = { err ->
                    _feedbackMessage.value = err.localizedMessage ?: "Failed to save takeaway."
                }
            )
        }
    }

    private fun startTimer() {
        stopTimer()
        timerJob = viewModelScope.launch {
            while (true) {
                delay(1000L)
                _sessionState.update { state ->
                    if (state is QuizSessionState.Active && !state.isSubmitting) {
                        state.copy(elapsedSeconds = state.elapsedSeconds + 1)
                    } else state
                }
            }
        }
    }

    private fun stopTimer() {
        timerJob?.cancel()
        timerJob = null
    }

    private fun computeAnalytics(attempts: List<QuizAttempt>): QuizProgressAnalytics {
        val today = currentDateKey()
        if (attempts.isEmpty()) {
            return QuizProgressAnalytics(todayDateKey = today)
        }

        val todayAttempts = attempts.filter { it.dateKey == today }
        val completedToday = todayAttempts.size
        val questionsToday = todayAttempts.sumOf { it.totalQuestions }

        // Compute consecutive day streak ending today or yesterday
        val activeDates = attempts.map { it.dateKey }.toSet()
        var streak = 0
        var offset = if (today in activeDates) 0 else -1
        while (currentDateKey(offset) in activeDates) {
            streak++
            offset--
        }

        val totalQuestions = attempts.sumOf { it.totalQuestions }
        val avgAcc = attempts.map { it.accuracyPercent }.average().roundToInt()
        val bestScore = attempts.maxOf { it.upscScore }

        // Chronological trend points (last 10 attempts oldest -> newest)
        val chronological = attempts.take(10).reversed()
        val trendPoints = chronological.mapIndexed { idx, att ->
            val shortDate = if (att.dateKey.length == 10) att.dateKey.substring(5) else "#${idx + 1}"
            TrendPoint(
                label = shortDate,
                accuracyPercent = att.accuracyPercent,
                upscScore = att.upscScore
            )
        }

        val mastery = attempts.groupBy { it.subject.ifBlank { "General Studies" } }
            .map { (subj, list) ->
                SubjectMasteryStat(
                    subject = subj,
                    attemptCount = list.size,
                    avgAccuracy = list.map { it.accuracyPercent }.average().roundToInt(),
                    questionsSolved = list.sumOf { it.totalQuestions }
                )
            }
            .sortedByDescending { it.attemptCount }

        return QuizProgressAnalytics(
            todayDateKey = today,
            completedTodayCount = completedToday,
            questionsTodayCount = questionsToday,
            currentStreakDays = streak,
            totalAttempts = attempts.size,
            totalQuestionsSolved = totalQuestions,
            avgAccuracyPercent = avgAcc,
            bestUpscScore = bestScore,
            trendPoints = trendPoints,
            subjectMastery = mastery
        )
    }

    override fun onCleared() {
        super.onCleared()
        stopTimer()
    }
}
