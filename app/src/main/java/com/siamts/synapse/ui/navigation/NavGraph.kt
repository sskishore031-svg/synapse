package com.siamts.synapse.ui.navigation

import com.siamts.synapse.AppScreen

object NavTabs {
    const val HOME = 0
    const val LEARN = 1
    const val QUIZ = 2
    const val NOTES = 3
    const val PROFILE = 4
}

object NavGraph {
    /**
     * Resolves the bottom navigation bar active tab index (0..4) for any screen.
     * Sub-routes like ProgressAnalytics, Achievements, and Settings properly map
     * to PROFILE (4) so the Profile tab remains actively highlighted.
     * Returns -1 for non-tab screens (Splash, Welcome, Login, SignUp, etc.).
     */
    fun getTabForScreen(screen: AppScreen): Int {
        return when (screen) {
            is AppScreen.Dashboard,
            is AppScreen.Home -> NavTabs.HOME

            is AppScreen.SubjectSelection,
            is AppScreen.Roadmap,
            is AppScreen.DynamicChapterLesson,
            is AppScreen.Lesson,
            is AppScreen.LessonPart2,
            is AppScreen.QuadraticLesson,
            is AppScreen.QuadraticLessonPart2,
            is AppScreen.AlgorithmsLesson,
            is AppScreen.AlgorithmsLessonPart2,
            is AppScreen.DataVisualizationLesson,
            is AppScreen.DataVisualizationLessonPart2,
            is AppScreen.WavesLesson,
            is AppScreen.WavesLessonPart2,
            is AppScreen.ChemicalBondingLesson,
            is AppScreen.ChemicalBondingLessonPart2,
            is AppScreen.SubjectDetail,
            is AppScreen.BrainMap,
            is AppScreen.Flashcards -> NavTabs.LEARN

            is AppScreen.QuizHomeSelection,
            is AppScreen.SubjectQuizSelection,
            is AppScreen.DynamicQuizAttempt,
            is AppScreen.DynamicQuizResults,
            is AppScreen.DynamicQuizReview,
            is AppScreen.Quiz,
            is AppScreen.MixedQuiz,
            is AppScreen.QuizResults,
            is AppScreen.QuizReviewAnswers,
            is AppScreen.MathematicsPractice,
            is AppScreen.MathematicsChapterQuiz,
            is AppScreen.QuizIntro,
            is AppScreen.QuizResult -> NavTabs.QUIZ

            is AppScreen.NotesHome,
            is AppScreen.NotesList,
            is AppScreen.SavedNotes,
            is AppScreen.MixedSavedNotes,
            is AppScreen.NotesGenerator,
            is AppScreen.NoteSavedSuccess,
            is AppScreen.NoteDownloadedSuccess,
            is AppScreen.MathematicsNotes -> NavTabs.NOTES

            is AppScreen.Profile,
            is AppScreen.ProgressAnalytics,
            is AppScreen.Settings,
            is AppScreen.PersonalInfo,
            is AppScreen.Achievements,
            is AppScreen.StudyGoals,
            is AppScreen.LanguageSelection,
            is AppScreen.NotificationsSettings,
            is AppScreen.HelpSupport,
            is AppScreen.AboutSynapse,
            is AppScreen.WhatsNew,
            is AppScreen.TermsOfService,
            is AppScreen.PrivacyPolicy,
            is AppScreen.OpenSourceLicenses -> NavTabs.PROFILE

            else -> -1
        }
    }

    /**
     * Determines whether the unified Bottom Navigation Bar should be visible.
     */
    fun shouldShowBottomBar(screen: AppScreen): Boolean {
        return getTabForScreen(screen) != -1
    }

    /**
     * Maps a bottom navigation tab index to its root screen destination.
     */
    fun getScreenForTab(tabIndex: Int): AppScreen {
        return when (tabIndex) {
            NavTabs.HOME -> AppScreen.Dashboard
            NavTabs.LEARN -> AppScreen.SubjectSelection
            NavTabs.QUIZ -> AppScreen.QuizHomeSelection
            NavTabs.NOTES -> AppScreen.NotesHome
            NavTabs.PROFILE -> AppScreen.Profile
            else -> AppScreen.Dashboard
        }
    }
}

/**
 * Canonical in-app navigation routes for AI chat commands and routing shortcuts.
 */
object NavRoutes {
    const val HOME = "home"
    const val LEARN = "learn"
    const val QUIZ_HUB = "quiz_hub"
    const val MISTAKE_VAULT = "mistake_vault"
    const val NOTES = "notes"
    const val PROFILE = "profile"
    const val SETTINGS = "settings"
    const val ANALYTICS = "analytics"
    const val NOTIFICATIONS = "notifications"

    /**
     * Resolves an in-app navigation command (e.g., "navigate to home screen", "open notes",
     * "go to mistake vault", "show settings", "take me to profile", "open quiz hub") to its canonical route.
     */
    fun parseNavigationRoute(input: String): String? {
        val lower = input.lowercase(java.util.Locale.ROOT).trim()
        val clean = lower.replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        val words = clean.split(" ")

        val hasNavPrefix = clean.contains("go to") || clean.contains("navigate to") ||
                clean.contains("open") || clean.contains("take me to") ||
                clean.contains("show") || clean.contains("switch to") ||
                clean.contains("view") || clean.startsWith("to ") ||
                words.firstOrNull() in setOf("goto", "open", "show", "launch", "view")

        fun matchesAny(vararg keywords: String): Boolean {
            if (keywords.any { clean == it || clean == "$it screen" || clean == "$it tab" || clean == "$it page" || clean == "$it vault" }) return true
            if (hasNavPrefix && keywords.any { clean.contains(it) }) return true
            return false
        }

        return when {
            matchesAny("home", "dashboard") -> HOME
            matchesAny("mistake", "mistakes", "mistake vault", "error vault") -> MISTAKE_VAULT
            matchesAny("quiz hub", "quiz screen", "quizzes", "quiz") &&
                    !clean.contains("start") && !clean.contains("take") &&
                    !clean.contains("practice") && !clean.contains("mcq") -> QUIZ_HUB
            matchesAny("learn", "subjects", "courses", "tracks", "track catalog") -> LEARN
            matchesAny("notes", "saved notes", "note organizer", "notes organizer") &&
                    !clean.contains("save this") && !clean.contains("save note") &&
                    !clean.contains("save as") && !clean.contains("create note") -> NOTES
            matchesAny("notifications", "notification", "notification settings", "alerts", "reminders") -> NOTIFICATIONS
            matchesAny("settings", "setting", "app settings", "preferences") && !clean.contains("notification") -> SETTINGS
            matchesAny("profile", "my profile", "profile settings", "user profile") -> PROFILE
            matchesAny("analytics", "progress", "streak", "stats", "performance") -> ANALYTICS
            else -> null
        }
    }
}
