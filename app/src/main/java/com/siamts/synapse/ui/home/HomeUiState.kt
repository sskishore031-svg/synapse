package com.siamts.synapse.ui.home

data class QuickAction(
    val id: String,
    val title: String,
    val subtitle: String,
    val iconEmoji: String,
    val isHighlighted: Boolean = false,
)

data class RecentSession(
    val id: String,
    val chapterId: Int = 0,
    val title: String,
    val category: String,
    val subjectSlug: String? = null,
    val timeAgo: String,
    val progress: Float,
)

data class HomeSubjectItem(
    val id: Int,
    val name: String,
    val slug: String,
    val iconSymbol: String,
    val colorHex: String,
    val totalChapters: Int,
    val completedChapters: Int,
    val progressPercent: Int,
    val isInterested: Boolean = false
)

/**
 * UI State for the Home / Dashboard Screen following Clean MVVM architecture.
 */
data class HomeUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val userName: String = "Student",
    val greeting: String = "Hello,",
    val mindPower: Int = 0,
    val profilePhotoUri: String? = null,
    val course: String = "Placement & Micro-Learning Prep",
    val interests: String = "Python, SQL, AI, Aptitude",
    val overallProgress: Int = 0,
    val progressMessage: String = "",
    val topicsDone: Int = 0,
    val totalTopics: Int = 20,
    val quizScore: Int = 0,
    val quizzesAttempted: Int = 0,
    val latestQuizScore: Int = 0,
    val studyStreakDays: Int = 0,
    val bestStreakDays: Int = 0,
    val weeklyActiveDays: List<Boolean> = listOf(false, false, false, false, false, false, false),
    val todayGoalPercent: Int = 0,
    val dailyTasks: List<com.siamts.synapse.data.local.LearningTaskEntity> = emptyList(),
    val showAddTaskDialog: Boolean = false,
    val continueChapterTitle: String? = null,
    val continueSubjectSlug: String? = null,
    val continueChapterId: Int = 0,
    val searchQuery: String = "",
    val quickActions: List<QuickAction> = listOf(
        QuickAction("1", "Neural Chat", "AI Companion", "🧠", true),
        QuickAction("2", "Summarizer", "Instant Insights", "⚡"),
        QuickAction("3", "Flashcards", "Memory Boost", "🎴"),
        QuickAction("4", "Quiz Gen", "Test Knowledge", "🎯"),
    ),
    val recentSessions: List<RecentSession> = emptyList(),
    val subjects: List<HomeSubjectItem> = emptyList(),
    val selectedTab: Int = 0,
)
