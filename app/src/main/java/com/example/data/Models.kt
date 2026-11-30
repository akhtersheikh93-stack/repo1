package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

@Keep
@IgnoreExtraProperties
data class RevisionNote(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val subject: String = "",
    val noteType: String = "SUMMARY",
    val gist: String = "",
    val bulletPoints: List<String> = emptyList(),
    val prelimsFacts: List<String> = emptyList(),
    val mainsAngle: String = "",
    val mnemonic: String = "",
    val sources: List<String> = emptyList(),
    val pinned: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class QuizQuestionRecord(
    val question: String = "",
    val options: List<String> = emptyList(),
    val correctIndex: Int = 0,
    val selectedIndex: Int = -1,
    val explanation: String = "",
    val source: String = "",
    val subtopic: String = ""
)

@Keep
@IgnoreExtraProperties
data class QuizAttempt(
    @DocumentId val id: String = "",
    val userId: String = "",
    val topic: String = "",
    val subject: String = "",
    val dateKey: String = "",
    val totalQuestions: Int = 10,
    val correctCount: Int = 0,
    val wrongCount: Int = 0,
    val skippedCount: Int = 0,
    val accuracyPercent: Int = 0,
    val upscScore: Double = 0.0,
    val durationSeconds: Int = 0,
    val sourcesSummary: List<String> = emptyList(),
    val questions: List<QuizQuestionRecord> = emptyList(),
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class StudyTaskItem(
    val taskId: String = "",
    val dayLabel: String = "",
    val timeSlot: String = "",
    val subject: String = "",
    val topic: String = "",
    val sourceBook: String = "",
    val completed: Boolean = false
)

@Keep
@IgnoreExtraProperties
data class StudyPlan(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "",
    val examStage: String = "INTEGRATED",
    val dailyHours: Int = 6,
    val durationDays: Int = 7,
    val focusSubjects: List<String> = emptyList(),
    val tasks: List<StudyTaskItem> = emptyList(),
    val completedTaskCount: Int = 0,
    val totalTaskCount: Int = 0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

// --- AI & UI Domain Models ---

data class WebSourceLink(
    val title: String,
    val url: String
)

data class TopicAnswerState(
    val query: String = "",
    val subject: String = "General / All GS",
    val markdownContent: String = "",
    val webSources: List<WebSourceLink> = emptyList(),
    val isStreaming: Boolean = false,
    val isCompleted: Boolean = false,
    val isSaved: Boolean = false,
    val errorMessage: String? = null
)

data class TopicSummaryResult(
    val title: String,
    val subject: String,
    val gist: String,
    val bulletPoints: List<String>,
    val prelimsFacts: List<String>,
    val mainsAngle: String,
    val mnemonic: String,
    val sources: List<String>
)

data class GeneratedQuizQuestion(
    val question: String,
    val options: List<String>,
    val correctIndex: Int,
    val explanation: String,
    val authenticSource: String,
    val subtopic: String
)

data class DailyQuizPayload(
    val topic: String,
    val subject: String,
    val difficulty: String,
    val dateKey: String,
    val questions: List<GeneratedQuizQuestion>
)

data class GeneratedStudyPlan(
    val title: String,
    val examStage: String,
    val dailyHours: Int,
    val durationDays: Int,
    val focusSubjects: List<String>,
    val tasks: List<StudyTaskItem>
)

sealed interface DataUiState<out T> {
    data object Loading : DataUiState<Nothing>
    data class Success<T>(val data: T) : DataUiState<T>
    data class Error(val message: String) : DataUiState<Nothing>
}

object UpscCatalog {
    val gsSubjects = listOf(
        "GS-I History & Culture",
        "GS-I Geography",
        "GS-II Polity & Constitution",
        "GS-II International Relations",
        "GS-III Indian Economy",
        "GS-III Environment & Ecology",
        "GS-III Science & Tech",
        "GS-IV Ethics & Integrity",
        "Current Affairs (PIB/PRS)"
    )

    val quickAskTopics = listOf(
        "Basic Structure Doctrine & Art. 368",
        "RBI Monetary Policy Committee & Repo Rate",
        "Anti-Defection Law (10th Schedule)",
        "Ramsar Wetlands & Biodiversity Act",
        "Uniform Civil Code (Art. 44)",
        "Finance Commission & Fiscal Federalism",
        "ISRO Gaganyaan & Aditya-L1",
        "Indus Valley Civilization Sites"
    )

    val quizTopicsBySubject: Map<String, List<String>> = mapOf(
        "GS-II Polity & Constitution" to listOf(
            "Fundamental Rights & Writs (Art. 12–35)",
            "Parliament, Money Bills & Anti-Defection",
            "Centre-State Relations & Finance Commission",
            "Constitutional Bodies (ECI, CAG, UPSC)"
        ),
        "GS-III Indian Economy" to listOf(
            "RBI Monetary Policy & Inflation Targeting",
            "Union Budget, FRBM & Fiscal Deficit",
            "Balance of Payments, WTO & Foreign Trade",
            "Agriculture, MSP & Food Security"
        ),
        "GS-I History & Culture" to listOf(
            "Indus Valley, Vedic & Mauryan Empire",
            "Indian National Movement (1905–1947)",
            "Temple Architecture & Classical Dances",
            "Bhakti & Sufi Movements"
        ),
        "GS-I Geography" to listOf(
            "Indian Monsoon & Jet Streams",
            "Himalayan & Peninsular River Systems",
            "Soils, Natural Vegetation & Minerals",
            "Ocean Currents, El Nino & Plate Tectonics"
        ),
        "GS-III Environment & Ecology" to listOf(
            "National Parks, Biosphere Reserves & Ramsar",
            "UNFCCC, COP Climate Treaties & Carbon Markets",
            "Wildlife Protection Act & Project Tiger",
            "Air Quality, EIA & Biodiversity Hotspots"
        ),
        "GS-III Science & Tech" to listOf(
            "ISRO Missions, Orbits & Launch Vehicles",
            "Biotechnology, CRISPR & mRNA Vaccines",
            "AI Governance, Quantum Tech & 5G/6G",
            "Nuclear Energy & Defence Missiles"
        ),
        "GS-II International Relations" to listOf(
            "India's Neighbourhood First & BIMSTEC",
            "QUAD, BRICS, G20 & SCO Summits",
            "UN Security Council Reforms & Global South",
            "India–ASEAN & Indo-Pacific Strategy"
        ),
        "GS-IV Ethics & Integrity" to listOf(
            "Foundational Civil Services Values (Nolan)",
            "Emotional Intelligence in Administration",
            "Probity, RTI & Citizen Charters",
            "Moral Thinkers: Gandhi, Kant & Kautilya"
        ),
        "Current Affairs (PIB/PRS)" to listOf(
            "Recent Supreme Court Landmark Judgments",
            "Key Parliamentary Bills & Acts (PRS)",
            "Flagship Union Government Schemes (PIB)",
            "Global Indices & Reports in News"
        )
    )

    val authenticSourcePillars = listOf(
        "NCERT Textbooks",
        "PIB & India.gov.in",
        "PRS Legislative Research",
        "Constitution of India",
        "Economic Survey & RBI",
        "Supreme Court Reports"
    )
}
