package com.example.data

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "UpscAiRepository"
private const val MODEL_NAME = "gemini-3.8-flash"
private const val AI_TIMEOUT_MS = 60_000L

data class StreamChunkUpdate(
    val accumulatedText: String,
    val webSources: List<WebSourceLink>
)

class UpscAiRepository {

    // Lazily initialized models — never evaluate Firebase.ai eagerly at class construction time.
    private val groundedAskModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            tools = listOf(Tool.googleSearch()),
            systemInstruction = content {
                text(
                    """
                    You are Sankalp UPSC, an authoritative Indian Civil Services (UPSC CSE) mentor and rapid-revision tutor.
                    STRICT RULES:
                    1. Answer ANY topic from the internet or UPSC syllabus using ONLY authentic, verifiable sources:
                       NCERT textbooks, Constitution of India, PIB (Press Information Bureau), PRS Legislative Research,
                       Economic Survey, Union Budget, RBI, NITI Aayog, Supreme Court of India judgments, UN/WHO/IMF/World Bank reports,
                       and standard UPSC references (M. Laxmikanth, Spectrum, G.C. Leong, Ramesh Singh, Shankar IAS).
                    2. NEVER fabricate statistics, dates, articles, or court cases. If a detail is uncertain, state so clearly.
                    3. Write in the EASIEST, clearest, and most concise bullet-point format for busy aspirants to revise in 60 seconds.
                    4. Always organize your answer cleanly using these exact headings:
                       ## 30-Second Core Gist
                       (2 crisp sentences in plain, easy language)
                       ## High-Yield Revision Points
                       (5–7 concise bullet points with bold key terms, articles, or dates)
                       ## Prelims Traps & Facts
                       (2–3 sharp exam pointers UPSC loves testing)
                       ## Mains Angle (GS Relevance)
                       (2 concise points linking GS paper & balanced analytical takeaway)
                       ## Memory Hook
                       (1 short mnemonic or recall cue)
                       ## Authentic Sources
                       (Bullet list of exact official/standard sources used)
                    """.trimIndent()
                )
            }
        )
    }

    private val fallbackAskModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            systemInstruction = content {
                text(
                    """
                    You are Sankalp UPSC, an authoritative Indian Civil Services (UPSC CSE) mentor and rapid-revision tutor.
                    Use ONLY authentic UPSC sources (NCERT, PIB, PRS Legislative Research, Constitution of India, Economic Survey, RBI,
                    Supreme Court judgments, UN/WHO reports, M. Laxmikanth, Spectrum, Shankar IAS).
                    Write in the easiest, most concise bullet-point format for quick revision and retention.
                    Use exact headings:
                    ## 30-Second Core Gist
                    ## High-Yield Revision Points
                    ## Prelims Traps & Facts
                    ## Mains Angle (GS Relevance)
                    ## Memory Hook
                    ## Authentic Sources
                    """.trimIndent()
                )
            }
        )
    }

    private val summarySchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Clean, crisp UPSC revision card title"),
            "subject" to Schema.string(description = "Relevant GS paper and subject tag"),
            "gist" to Schema.string(description = "Easy-to-understand 2-sentence core gist for 30-second revision"),
            "bulletPoints" to Schema.array(
                items = Schema.string(),
                description = "5 to 8 concise, high-retention bullet points with exact facts, articles, or dates"
            ),
            "prelimsFacts" to Schema.array(
                items = Schema.string(),
                description = "3 to 4 Prelims-specific facts, committees, or common elimination traps"
            ),
            "mainsAngle" to Schema.string(description = "Concise Mains GS significance, challenge, and way forward in 2-3 sentences"),
            "mnemonic" to Schema.string(description = "Short memorable mnemonic or recall hook"),
            "sources" to Schema.array(
                items = Schema.string(),
                description = "2 to 5 authentic sources used (NCERT, PIB, PRS, Constitution, RBI, Economic Survey, etc.)"
            )
        )
    )

    private val summaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = summarySchema
            },
            systemInstruction = content {
                text(
                    "You are an expert UPSC CSE revision note author. Distill any topic into ultra-clear, easy-to-remember " +
                        "concise points grounded strictly in authentic sources (NCERT, PIB, PRS Legislative Research, " +
                        "Constitution of India, Economic Survey, RBI, Supreme Court rulings, and standard UPSC textbooks)."
                )
            }
        )
    }

    private val quizSchema = Schema.obj(
        properties = mapOf(
            "questions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "question" to Schema.string(
                            description = "UPSC Prelims-style MCQ stem (include statement-based 1/2/3 questions and conceptual questions)"
                        ),
                        "options" to Schema.array(
                            items = Schema.string(),
                            description = "Exactly 4 concise answer choices without A/B/C/D prefixes"
                        ),
                        "correctIndex" to Schema.integer(
                            description = "Zero-based index (0, 1, 2, or 3) of the single correct option"
                        ),
                        "explanation" to Schema.string(
                            description = "Clear, easy-to-revise 2-4 sentence explanation stating why the correct answer is right and clarifying key distractors"
                        ),
                        "authenticSource" to Schema.string(
                            description = "Specific authentic source (e.g., 'Constitution of India, Art. 32; M. Laxmikanth', 'NCERT Class XI Economics', 'PIB / Ministry of Finance', 'PRS India')"
                        ),
                        "subtopic" to Schema.string(
                            description = "Specific UPSC micro-subtopic tested by this question"
                        )
                    )
                ),
                description = "Exactly 10 distinct high-quality UPSC Prelims multiple-choice questions"
            )
        )
    )

    private val quizModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = quizSchema
            },
            systemInstruction = content {
                text(
                    "You are a senior UPSC CSE Prelims question setter. Generate EXACTLY 10 original, exam-realistic " +
                        "multiple-choice questions strictly grounded in authentic sources (NCERT, Constitution of India, PIB, " +
                        "PRS Legislative Research, Economic Survey, RBI, Supreme Court judgments, standard UPSC texts). " +
                        "Mix UPSC statement-based questions ('Consider the following statements: 1. ... 2. ... Which of the above is/are correct?'), " +
                        "pair-matching, and crisp conceptual questions. Every question must have exactly 4 distinct options, " +
                        "an unambiguous single correct answer (correctIndex 0..3), an easy-to-retain explanation, and a real authentic source citation."
                )
            }
        )
    }

    private val scheduleSchema = Schema.obj(
        properties = mapOf(
            "title" to Schema.string(description = "Motivating concise schedule title"),
            "tasks" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "dayLabel" to Schema.string(description = "Day label like 'Day 1', 'Day 2', etc."),
                        "timeSlot" to Schema.string(description = "Practical time block e.g. '06:30 - 08:30 (2h)'"),
                        "subject" to Schema.string(description = "UPSC GS subject tag"),
                        "topic" to Schema.string(description = "Concise actionable study & revision goal"),
                        "sourceBook" to Schema.string(description = "Authentic source book or official portal (e.g., NCERT Class XI, M. Laxmikanth, PIB, PRS)")
                    )
                ),
                description = "Actionable study blocks covering the requested plan with built-in daily revision and 10-Q mock practice (12 to 28 blocks)"
            )
        )
    )

    private val scheduleModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = scheduleSchema
            },
            systemInstruction = content {
                text(
                    "You are a pragmatic UPSC CSE topper and study planner for busy aspirants (including working professionals and full-time candidates). " +
                        "Design realistic, sustainable study blocks with spaced revision, daily current affairs (PIB/PRS), and a daily 10-question mock quiz slot. " +
                        "Recommend ONLY authentic UPSC sources (NCERTs, Laxmikanth, Spectrum, Economic Survey, PIB, PRS India, Shankar IAS, G.C. Leong)."
                )
            }
        )
    }

    fun askTopicStream(query: String, subjectFocus: String): Flow<StreamChunkUpdate> = flow {
        val prompt = buildString {
            append("Topic / Query: ").append(query.trim()).append("\n")
            if (subjectFocus.isNotBlank() && subjectFocus != "General / All GS") {
                append("UPSC GS Focus: ").append(subjectFocus).append("\n")
            }
            append(
                "Provide the easiest, most concise revision-friendly answer in crisp bullet points using ONLY authentic sources. " +
                    "Follow the exact section headings."
            )
        }

        val accumulated = StringBuilder()
        val seenUrls = LinkedHashSet<String>()
        val collectedSources = mutableListOf<WebSourceLink>()

        try {
            withTimeout(AI_TIMEOUT_MS) {
                groundedAskModel.generateContentStream(prompt).collect { chunk ->
                    val piece = chunk.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        accumulated.append(piece)
                    }
                    chunk.candidates.firstOrNull()?.groundingMetadata?.groundingChunks?.forEach { gChunk ->
                        val web = gChunk.web
                        val url = web?.uri.orEmpty()
                        val title = web?.title.orEmpty()
                        if (url.isNotBlank() && seenUrls.add(url)) {
                            collectedSources.add(
                                WebSourceLink(
                                    title = title.ifBlank { url },
                                    url = url
                                )
                            )
                        }
                    }
                    if (accumulated.isNotEmpty()) {
                        emit(
                            StreamChunkUpdate(
                                accumulatedText = accumulated.toString(),
                                webSources = collectedSources.toList()
                            )
                        )
                    }
                }
            }
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Grounded topic stream timed out", e)
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // If search grounding tool is unavailable on a project tier, retry once cleanly with standard model.
            if (accumulated.isEmpty()) {
                Log.w(TAG, "Grounded search stream failed (${e.message}); falling back to standard model", e)
                withTimeout(AI_TIMEOUT_MS) {
                    fallbackAskModel.generateContentStream(prompt).collect { chunk ->
                        val piece = chunk.text.orEmpty()
                        if (piece.isNotEmpty()) {
                            accumulated.append(piece)
                            emit(
                                StreamChunkUpdate(
                                    accumulatedText = accumulated.toString(),
                                    webSources = emptyList()
                                )
                            )
                        }
                    }
                }
            } else {
                Log.e(TAG, "Grounded topic stream failed mid-stream", e)
                throw e
            }
        }
    }

    suspend fun generateSummary(topic: String, subject: String): TopicSummaryResult {
        val prompt = """
            Create a rapid-revision UPSC summary card for: "$topic"
            GS Subject Context: $subject
            Keep every point ultra-concise, accurate, easy to memorize, and strictly backed by authentic UPSC sources.
        """.trimIndent()

        val response = withTimeout(AI_TIMEOUT_MS) {
            summaryModel.generateContent(prompt)
        }
        val rawJson = response.text?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("AI returned an empty summary response.")

        val obj = JSONObject(rawJson)
        return TopicSummaryResult(
            title = obj.optString("title", topic).trim().ifBlank { topic },
            subject = obj.optString("subject", subject).trim().ifBlank { subject },
            gist = obj.optString("gist", "").trim(),
            bulletPoints = obj.optJSONArray("bulletPoints").toStringList(),
            prelimsFacts = obj.optJSONArray("prelimsFacts").toStringList(),
            mainsAngle = obj.optString("mainsAngle", "").trim(),
            mnemonic = obj.optString("mnemonic", "").trim(),
            sources = obj.optJSONArray("sources").toStringList()
        )
    }

    suspend fun generateDailyMockQuiz(
        topic: String,
        subject: String,
        difficulty: String,
        dateKey: String
    ): DailyQuizPayload {
        val prompt = """
            Generate today's ($dateKey) Daily UPSC Prelims 10-Question Mock Quiz.
            Topic: $topic
            Subject / GS Paper: $subject
            Difficulty Level: $difficulty
            Requirements:
            - Generate EXACTLY 10 unique, non-repetitive MCQs.
            - Include a balanced mix of UPSC statement-based ("Consider the following statements...") and conceptual/factual MCQs.
            - Each question MUST have exactly 4 distinct options and a valid correctIndex (0, 1, 2, or 3).
            - Provide a concise, clear revision-friendly explanation for EVERY question.
            - Cite ONLY authentic UPSC sources (NCERT, Constitution of India, PIB, PRS Legislative Research, Economic Survey, RBI, Supreme Court judgments, standard textbooks).
        """.trimIndent()

        val response = withTimeout(AI_TIMEOUT_MS) {
            quizModel.generateContent(prompt)
        }
        val rawJson = response.text?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("AI returned an empty quiz response.")

        val obj = JSONObject(rawJson)
        val arr = obj.optJSONArray("questions")
            ?: throw IllegalStateException("Quiz JSON missing questions array.")

        val parsed = mutableListOf<GeneratedQuizQuestion>()
        for (i in 0 until arr.length()) {
            val q = arr.optJSONObject(i) ?: continue
            val questionText = q.optString("question", "").trim()
            val options = q.optJSONArray("options").toStringList().take(4)
            if (questionText.isBlank() || options.size < 4) continue
            val rawIndex = q.optInt("correctIndex", 0)
            val safeIndex = rawIndex.coerceIn(0, options.lastIndex)
            parsed.add(
                GeneratedQuizQuestion(
                    question = questionText,
                    options = options,
                    correctIndex = safeIndex,
                    explanation = q.optString("explanation", "").trim()
                        .ifBlank { "Refer to the cited authentic source for full details." },
                    authenticSource = q.optString("authenticSource", "NCERT / Standard UPSC Reference").trim(),
                    subtopic = q.optString("subtopic", topic).trim()
                )
            )
        }

        if (parsed.isEmpty()) {
            throw IllegalStateException("Could not generate valid UPSC quiz questions. Please retry.")
        }

        return DailyQuizPayload(
            topic = topic.trim(),
            subject = subject.trim(),
            difficulty = difficulty,
            dateKey = dateKey,
            questions = parsed.take(10)
        )
    }

    suspend fun generateStudySchedule(
        examStage: String,
        dailyHours: Int,
        durationDays: Int,
        focusSubjects: List<String>,
        weakAreas: String
    ): GeneratedStudyPlan {
        val visibleDays = durationDays.coerceAtMost(7)
        val prompt = """
            Design a practical, high-retention UPSC CSE study schedule.
            Target Stage: $examStage
            Daily Study Budget: $dailyHours hours/day
            Total Plan Horizon: $durationDays days (detail the first $visibleDays core cycle days with 3–4 focused blocks per day, totaling 14 to 24 blocks).
            Focus Subjects: ${focusSubjects.joinToString(", ")}
            Special Focus / Weak Areas: ${weakAreas.ifBlank { "Balanced revision + daily 10-question mock quiz + PIB/PRS current affairs" }}
            Requirements:
            - Include dedicated spaced-revision slots and a daily 10-Q mock quiz review block.
            - For each block, specify ONLY authentic UPSC sources (NCERT, Laxmikanth, Spectrum, Economic Survey, PIB, PRS India, Shankar IAS, G.C. Leong).
            - Keep topics concise and achievable for busy aspirants.
        """.trimIndent()

        val response = withTimeout(AI_TIMEOUT_MS) {
            scheduleModel.generateContent(prompt)
        }
        val rawJson = response.text?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("AI returned an empty study schedule response.")

        val obj = JSONObject(rawJson)
        val title = obj.optString("title", "$durationDays-Day $examStage UPSC Plan").trim()
        val tasksArr = obj.optJSONArray("tasks")
            ?: throw IllegalStateException("Study schedule JSON missing tasks array.")

        val tasks = mutableListOf<StudyTaskItem>()
        for (i in 0 until tasksArr.length()) {
            val item = tasksArr.optJSONObject(i) ?: continue
            val topic = item.optString("topic", "").trim()
            if (topic.isBlank()) continue
            tasks.add(
                StudyTaskItem(
                    taskId = "slot_${i + 1}",
                    dayLabel = item.optString("dayLabel", "Day ${(i / 3) + 1}").trim(),
                    timeSlot = item.optString("timeSlot", "Study Block").trim(),
                    subject = item.optString("subject", focusSubjects.firstOrNull() ?: "General Studies").trim(),
                    topic = topic,
                    sourceBook = item.optString("sourceBook", "NCERT / PIB / Standard Text").trim(),
                    completed = false
                )
            )
        }

        if (tasks.isEmpty()) {
            throw IllegalStateException("Generated schedule contained no study blocks. Please retry.")
        }

        return GeneratedStudyPlan(
            title = title,
            examStage = examStage,
            dailyHours = dailyHours,
            durationDays = durationDays,
            focusSubjects = focusSubjects,
            tasks = tasks.take(40)
        )
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        val list = mutableListOf<String>()
        for (i in 0 until length()) {
            val s = optString(i, "").trim()
            if (s.isNotBlank()) list.add(s)
        }
        return list
    }
}
