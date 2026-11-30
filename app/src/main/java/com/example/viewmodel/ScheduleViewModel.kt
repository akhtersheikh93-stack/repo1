package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.DataUiState
import com.example.data.StudyPlan
import com.example.data.UpscAiRepository
import com.example.data.UpscFirestoreRepository
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "ScheduleVM"
private const val STOP_TIMEOUT_MILLIS = 5000L

sealed interface ScheduleGenState {
    data object Idle : ScheduleGenState
    data object Generating : ScheduleGenState
    data class Error(val message: String) : ScheduleGenState
}

class ScheduleViewModel(
    private val aiRepository: UpscAiRepository,
    private val firestoreRepository: UpscFirestoreRepository,
    private val currentUserId: String
) : ViewModel() {

    private val _genState = MutableStateFlow<ScheduleGenState>(ScheduleGenState.Idle)
    val genState: StateFlow<ScheduleGenState> = _genState.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    val studyPlansState: StateFlow<DataUiState<List<StudyPlan>>> =
        firestoreRepository.observeStudyPlans(currentUserId)
            .map<List<StudyPlan>, DataUiState<List<StudyPlan>>> { DataUiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing study plans", rootError)
                emit(DataUiState.Error(rootError.localizedMessage ?: "Failed to load study schedules."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
                initialValue = DataUiState.Loading
            )

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    fun generateAndSaveSchedule(
        examStage: String,
        dailyHours: Int,
        durationDays: Int,
        focusSubjects: List<String>,
        weakAreas: String
    ) {
        val safeSubjects = focusSubjects.ifEmpty {
            listOf("GS-II Polity & Constitution", "GS-III Indian Economy", "Current Affairs (PIB/PRS)")
        }
        viewModelScope.launch {
            _genState.value = ScheduleGenState.Generating
            try {
                val generated = aiRepository.generateStudySchedule(
                    examStage = examStage,
                    dailyHours = dailyHours,
                    durationDays = durationDays,
                    focusSubjects = safeSubjects,
                    weakAreas = weakAreas
                )
                val saveRes = firestoreRepository.saveStudyPlan(generated)
                saveRes.fold(
                    onSuccess = {
                        _genState.value = ScheduleGenState.Idle
                        _feedbackMessage.value = "Personalized study schedule created & synced."
                    },
                    onFailure = { err ->
                        _genState.value = ScheduleGenState.Error(
                            err.localizedMessage ?: "Generated schedule could not be saved."
                        )
                    }
                )
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Schedule generation timed out", e)
                _genState.value = ScheduleGenState.Error("Schedule generation timed out. Please retry.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Schedule generation failed", e)
                _genState.value = ScheduleGenState.Error(
                    e.localizedMessage ?: "Could not generate study schedule."
                )
            }
        }
    }

    fun toggleTaskCompletion(plan: StudyPlan, taskId: String) {
        val updatedTasks = plan.tasks.map { task ->
            if (task.taskId == taskId) task.copy(completed = !task.completed) else task
        }
        viewModelScope.launch {
            val res = firestoreRepository.updateStudyPlanTasks(plan.id, updatedTasks)
            res.onFailure { err ->
                _feedbackMessage.value = err.localizedMessage ?: "Failed to update study task."
            }
        }
    }

    fun deletePlan(planId: String) {
        viewModelScope.launch {
            val res = firestoreRepository.deleteStudyPlan(planId)
            res.fold(
                onSuccess = { _feedbackMessage.value = "Study schedule deleted." },
                onFailure = { err -> _feedbackMessage.value = err.localizedMessage ?: "Failed to delete schedule." }
            )
        }
    }
}
