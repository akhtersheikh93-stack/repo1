package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlin.math.roundToInt

class UpscFirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    // Always resolve custom enterprise database ID from firebase_applet_config.xml
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    // --- 1. REVISION NOTES ---

    fun observeRevisionNotes(userId: String): Flow<List<RevisionNote>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch for revisionNotes observer." }
        val path = "users/$uid/revisionNotes"
        emitAll(
            db.collection("users").document(uid).collection("revisionNotes")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        RevisionNote::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedWith(
                        compareByDescending<RevisionNote> { it.pinned }
                            .thenByDescending { it.createdAt ?: Timestamp(0, 0) }
                    )
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveRevisionNote(
        title: String,
        subject: String,
        noteType: String,
        gist: String,
        bulletPoints: List<String>,
        prelimsFacts: List<String>,
        mainsAngle: String,
        mnemonic: String,
        sources: List<String>
    ): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/revisionNotes"
        return try {
            val uid = requireUserId()
            val docRef = db.collection("users").document(uid).collection("revisionNotes").document()
            docPath = docRef.path

            val safeTitle = title.trim().ifBlank { "UPSC Revision Note" }.take(200)
            val safeSubject = subject.trim().ifBlank { "General Studies" }.take(80)
            val safeType = if (noteType == "ANSWER") "ANSWER" else "SUMMARY"
            val safeGist = gist.trim().ifBlank { safeTitle }.take(2000)
            val safeBullets = bulletPoints.map { it.trim() }.filter { it.isNotBlank() }
                .ifEmpty { listOf(safeGist) }.take(25)
            val safePrelims = prelimsFacts.map { it.trim() }.filter { it.isNotBlank() }.take(15)
            val safeMains = mainsAngle.trim().take(1500)
            val safeMnemonic = mnemonic.trim().take(500)
            val safeSources = sources.map { it.trim() }.filter { it.isNotBlank() }.take(15)

            // Exact keyset aligned with firestore.rules (no "id" key because @DocumentId is used)
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "subject" to safeSubject,
                "noteType" to safeType,
                "gist" to safeGist,
                "bulletPoints" to safeBullets,
                "prelimsFacts" to safePrelims,
                "mainsAngle" to safeMains,
                "mnemonic" to safeMnemonic,
                "sources" to safeSources,
                "pinned" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun togglePinNote(noteId: String, newPinned: Boolean): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/revisionNotes/$noteId"
        return try {
            val uid = requireUserId()
            require(noteId.isNotBlank()) { "Note ID must not be blank." }
            val docRef = db.collection("users").document(uid)
                .collection("revisionNotes").document(noteId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "pinned" to newPinned,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteRevisionNote(noteId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/revisionNotes/$noteId"
        return try {
            val uid = requireUserId()
            require(noteId.isNotBlank()) { "Note ID must not be blank." }
            val docRef = db.collection("users").document(uid)
                .collection("revisionNotes").document(noteId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- 2. QUIZ ATTEMPTS (DAILY 10-Q PROGRESS TRACKING) ---

    fun observeQuizAttempts(userId: String): Flow<List<QuizAttempt>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch for quizAttempts observer." }
        val path = "users/$uid/quizAttempts"
        emitAll(
            db.collection("users").document(uid).collection("quizAttempts")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        QuizAttempt::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveQuizAttempt(
        topic: String,
        subject: String,
        dateKey: String,
        durationSeconds: Int,
        records: List<QuizQuestionRecord>
    ): Result<QuizAttempt> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/quizAttempts"
        return try {
            val uid = requireUserId()
            val safeRecords = records.take(20)
            require(safeRecords.isNotEmpty()) { "Quiz attempt must contain at least one question." }

            val total = safeRecords.size
            val correct = safeRecords.count { it.selectedIndex == it.correctIndex }
            val skipped = safeRecords.count { it.selectedIndex < 0 }
            val wrong = total - correct - skipped
            val accuracy = ((correct.toDouble() / total.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
            val rawScore = (correct * 2.0) - (wrong * (2.0 / 3.0))
            val upscScore = ((rawScore * 100.0).roundToInt() / 100.0).coerceIn(-20.0, 40.0)
            val safeDuration = durationSeconds.coerceIn(0, 14400)
            val safeDateKey = if (Regex("^[0-9]{4}-[0-9]{2}-[0-9]{2}$").matches(dateKey)) {
                dateKey
            } else {
                "2026-11-28"
            }

            val sourcesSummary = safeRecords.map { it.source.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(20)

            val questionMaps = safeRecords.map { q ->
                mapOf(
                    "question" to q.question.take(800),
                    "options" to q.options.take(4).map { it.take(300) },
                    "correctIndex" to q.correctIndex,
                    "selectedIndex" to q.selectedIndex,
                    "explanation" to q.explanation.take(1000),
                    "source" to q.source.take(200),
                    "subtopic" to q.subtopic.take(150)
                )
            }

            val docRef = db.collection("users").document(uid).collection("quizAttempts").document()
            docPath = docRef.path

            val safeTopic = topic.trim().ifBlank { "UPSC Daily Mock" }.take(180)
            val safeSubject = subject.trim().ifBlank { "General Studies" }.take(80)

            val payload = mapOf(
                "userId" to uid,
                "topic" to safeTopic,
                "subject" to safeSubject,
                "dateKey" to safeDateKey,
                "totalQuestions" to total,
                "correctCount" to correct,
                "wrongCount" to wrong,
                "skippedCount" to skipped,
                "accuracyPercent" to accuracy,
                "upscScore" to upscScore,
                "durationSeconds" to safeDuration,
                "sourcesSummary" to sourcesSummary,
                "questions" to questionMaps,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()

            Result.success(
                QuizAttempt(
                    id = docRef.id,
                    userId = uid,
                    topic = safeTopic,
                    subject = safeSubject,
                    dateKey = safeDateKey,
                    totalQuestions = total,
                    correctCount = correct,
                    wrongCount = wrong,
                    skippedCount = skipped,
                    accuracyPercent = accuracy,
                    upscScore = upscScore,
                    durationSeconds = safeDuration,
                    sourcesSummary = sourcesSummary,
                    questions = safeRecords,
                    createdAt = Timestamp.now(),
                    updatedAt = Timestamp.now()
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteQuizAttempt(attemptId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/quizAttempts/$attemptId"
        return try {
            val uid = requireUserId()
            require(attemptId.isNotBlank()) { "Attempt ID must not be blank." }
            val docRef = db.collection("users").document(uid)
                .collection("quizAttempts").document(attemptId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }

    // --- 3. STUDY PLANS ---

    fun observeStudyPlans(userId: String): Flow<List<StudyPlan>> = flow {
        val uid = requireUserId()
        check(uid == userId) { "Signed-in user mismatch for studyPlans observer." }
        val path = "users/$uid/studyPlans"
        emitAll(
            db.collection("users").document(uid).collection("studyPlans")
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        StudyPlan::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedByDescending { it.createdAt ?: Timestamp(0, 0) }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val ex = firestoreError ?: (error as? Exception)
                    if (ex != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(ex, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    suspend fun saveStudyPlan(plan: GeneratedStudyPlan): Result<String> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/studyPlans"
        return try {
            val uid = requireUserId()
            val safeTasks = plan.tasks.take(60)
            require(safeTasks.isNotEmpty()) { "Study plan must contain at least one task." }

            val safeStage = when (plan.examStage) {
                "PRELIMS", "MAINS", "INTEGRATED" -> plan.examStage
                else -> "INTEGRATED"
            }
            val safeSubjects = plan.focusSubjects.map { it.trim() }
                .filter { it.isNotBlank() }
                .ifEmpty { listOf("General Studies") }
                .take(12)

            val taskMaps = safeTasks.map { t ->
                mapOf(
                    "taskId" to t.taskId,
                    "dayLabel" to t.dayLabel.take(40),
                    "timeSlot" to t.timeSlot.take(60),
                    "subject" to t.subject.take(80),
                    "topic" to t.topic.take(300),
                    "sourceBook" to t.sourceBook.take(200),
                    "completed" to t.completed
                )
            }

            val docRef = db.collection("users").document(uid).collection("studyPlans").document()
            docPath = docRef.path

            val payload = mapOf(
                "userId" to uid,
                "title" to plan.title.trim().ifBlank { "UPSC Study Schedule" }.take(200),
                "examStage" to safeStage,
                "dailyHours" to plan.dailyHours.coerceIn(1, 16),
                "durationDays" to plan.durationDays.coerceIn(1, 90),
                "focusSubjects" to safeSubjects,
                "tasks" to taskMaps,
                "completedTaskCount" to safeTasks.count { it.completed },
                "totalTaskCount" to safeTasks.size,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateStudyPlanTasks(planId: String, updatedTasks: List<StudyTaskItem>): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/studyPlans/$planId"
        return try {
            val uid = requireUserId()
            require(planId.isNotBlank()) { "Study plan ID must not be blank." }
            val safeTasks = updatedTasks.take(60)
            require(safeTasks.isNotEmpty()) { "Study plan tasks cannot be empty." }

            val taskMaps = safeTasks.map { t ->
                mapOf(
                    "taskId" to t.taskId,
                    "dayLabel" to t.dayLabel.take(40),
                    "timeSlot" to t.timeSlot.take(60),
                    "subject" to t.subject.take(80),
                    "topic" to t.topic.take(300),
                    "sourceBook" to t.sourceBook.take(200),
                    "completed" to t.completed
                )
            }
            val completedCount = safeTasks.count { it.completed }
            val docRef = db.collection("users").document(uid)
                .collection("studyPlans").document(planId)
            docPath = docRef.path
            docRef.update(
                mapOf(
                    "tasks" to taskMaps,
                    "completedTaskCount" to completedCount,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun deleteStudyPlan(planId: String): Result<Unit> {
        var docPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/studyPlans/$planId"
        return try {
            val uid = requireUserId()
            require(planId.isNotBlank()) { "Study plan ID must not be blank." }
            val docRef = db.collection("users").document(uid)
                .collection("studyPlans").document(planId)
            docPath = docRef.path
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docPath)
            Result.failure(e)
        }
    }
}
