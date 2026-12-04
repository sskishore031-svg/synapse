package com.siamts.synapse.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siamts.synapse.data.local.AuthSessionState
import com.siamts.synapse.data.local.ChapterDao
import com.siamts.synapse.data.local.LearningTaskDao
import com.siamts.synapse.data.local.LearningTaskEntity
import com.siamts.synapse.data.local.QuizDao
import com.siamts.synapse.data.local.QuizLocalDatabase
import com.siamts.synapse.data.local.SessionManager
import com.siamts.synapse.data.repository.HomeRepository
import com.siamts.synapse.data.repository.HomeRepositoryImpl
import com.siamts.synapse.data.repository.SubjectCatalogRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * ViewModel managing Student Dashboard state, real-time stats from local SQLite/Room tables,
 * user-created learning plan tasks, and persistent session sync.
 */
class DashboardViewModel(
    private val repository: HomeRepository = HomeRepositoryImpl(),
    private val sessionManager: SessionManager? = SessionManager.getInstanceOrNull(),
    private val chapterDao: ChapterDao = QuizLocalDatabase.getChapterDao(),
    private val quizDao: QuizDao = QuizLocalDatabase.getInstance(),
    private val learningTaskDao: LearningTaskDao = QuizLocalDatabase.getLearningTaskDao(),
    private val catalogRepo: SubjectCatalogRepository? = try { SubjectCatalogRepository.getInstance() } catch (_: Throwable) { null },
    private val learningPlanApi: com.siamts.synapse.data.remote.LearningPlanApi = com.siamts.synapse.data.remote.RetrofitClient.learningPlanApi
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        DashboardUiState(
            isLoading = false,
            dateText = formatCurrentDate()
        )
    )
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private var progressJob: kotlinx.coroutines.Job? = null
    private var lastObservedUserId: Int = -1

    init {
        observeUserSession()
        observeLessonProgress()
        loadLocalStatsAndTasks()
        loadDashboardData()
    }

    private fun observeLessonProgress(explicitUserId: String? = null) {
        val progressDao = com.siamts.synapse.data.local.SynapseDatabase.getLessonProgressDao()
        progressJob?.cancel()
        progressJob = viewModelScope.launch(Dispatchers.IO) {
            val user = sessionManager?.getSessionUser()
            val userId = explicitUserId ?: (user?.id ?: 1).toString()
            progressDao.observeProgressForUser(userId).collect { progressList ->
                val completedIds = progressList.filter { it.isCompleted }.map { it.lessonId }.toSet()
                val quizRecords = try { quizDao.getAllRecords() } catch (_: Throwable) { emptyList() }
                val quizChapterIds = quizRecords.map { it.chapterId }.toSet()
                val allCompletedLessons = (completedIds + quizChapterIds).filter { it.isNotBlank() }.distinct()
                val totalTopics = 20
                val distinctTopicsDone = allCompletedLessons.size.coerceAtMost(totalTopics)
                val overallPercent = ((distinctTopicsDone.toFloat() / totalTopics.toFloat()) * 100).toInt().coerceIn(0, 100)

                val progressMsg = when {
                    distinctTopicsDone == 0 -> "Welcome! Every lesson builds your foundation."
                    distinctTopicsDone < 5 -> "Great start! Keep building your momentum."
                    distinctTopicsDone < 15 -> "Great work! Every lesson makes a new connection."
                    else -> "Outstanding progress! You're mastering your curriculum."
                }

                _uiState.update { current ->
                    current.copy(
                        overallProgress = overallPercent,
                        topicsDone = distinctTopicsDone,
                        totalTopics = totalTopics,
                        progressMessage = progressMsg
                    )
                }
            }
        }
    }

    private fun formatCurrentDate(): String {
        return try {
            SimpleDateFormat("EEEE, d MMMM", Locale.US).format(Date()).uppercase(Locale.US)
        } catch (_: Throwable) {
            "TODAY"
        }
    }

    private fun observeUserSession() {
        val manager = sessionManager ?: SessionManager.getInstanceOrNull() ?: return
        viewModelScope.launch {
            manager.sessionStateFlow.collect { sessionState ->
                if (sessionState is AuthSessionState.Authenticated) {
                    val realName = sessionState.user.name.takeIf { it.isNotBlank() } ?: "Student"
                    val photoUrl = sessionState.user.photoUrl
                    val newUid = sessionState.user.id
                    _uiState.update { current ->
                        current.copy(
                            userName = realName,
                            profilePhotoUri = photoUrl
                        )
                    }
                    if (newUid > 0 && newUid != lastObservedUserId) {
                        lastObservedUserId = newUid
                        _uiState.update { current ->
                            current.copy(overallProgress = 0, topicsDone = 0, quizScore = 0, studyStreakDays = 0, todayPlanItems = emptyList())
                        }
                        try {
                            com.siamts.synapse.data.local.UserProgressSyncManager.pullAndHydrateProgress(
                                userId = newUid,
                                email = sessionState.user.email,
                                forceRefresh = true
                            )
                        } catch (_: Throwable) {}
                        observeLessonProgress(newUid.toString())
                        loadLocalStatsAndTasks()
                        loadDashboardData()
                    }
                } else if (sessionState is AuthSessionState.Unauthenticated) {
                    lastObservedUserId = -1
                    progressJob?.cancel()
                    _uiState.value = DashboardUiState(dateText = formatCurrentDate())
                }
            }
        }
    }

    fun loadLocalStatsAndTasks() {
        viewModelScope.launch(Dispatchers.IO) {
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val user = manager?.getSessionUser()
            val userName = user?.name?.takeIf { it.isNotBlank() } ?: _uiState.value.userName.ifBlank { "Student" }
            val photo = user?.photoUrl ?: _uiState.value.profilePhotoUri

            val studySessions = try { QuizLocalDatabase.getStudySessionDao().getAllSessions() } catch (_: Throwable) { emptyList() }
            val quizRecords = try { quizDao.getAllRecords() } catch (_: Throwable) { emptyList() }
            val chapters = try { chapterDao.getAllChapters() } catch (_: Throwable) { emptyList() }
            val userIdStr = (user?.id ?: 1).toString()
            val progressList = try { com.siamts.synapse.data.local.SynapseDatabase.getLessonProgressDao().getProgressForUser(userIdStr) } catch (_: Throwable) { emptyList() }

            val completedProgressIds = progressList.filter { it.isCompleted }.map { it.lessonId }
            val completedChapters = chapters.filter { it.isAttempted }.map { it.id }
            val quizChapters = quizRecords.map { it.chapterId }
            val distinctTopicsDone = (completedProgressIds + completedChapters + quizChapters).filter { it.isNotBlank() }.distinct().size.coerceAtMost(20)

            // 1. Streak from DataStore (0 for new users with no completed topics or quizzes)
            val streakDays = if (distinctTopicsDone > 0 || quizRecords.isNotEmpty() || studySessions.isNotEmpty()) {
                val dates = studySessions.map { it.studyDate }.filter { it.isNotBlank() }.distinct().sortedDescending()
                if (dates.isNotEmpty()) {
                    manager?.recordActiveStudyDay() ?: manager?.getStudyStreak() ?: dates.size
                } else {
                    manager?.recordActiveStudyDay() ?: manager?.getStudyStreak() ?: 0
                }
            } else {
                0
            }

            if (streakDays in listOf(3, 7, 14)) {
                try {
                    val ctx = com.siamts.synapse.SynapseApplication.getAppContext()
                    val prefs = ctx.getSharedPreferences("synapse_milestones", android.content.Context.MODE_PRIVATE)
                    val key = "streak_milestone_$streakDays"
                    if (!prefs.getBoolean(key, false)) {
                        prefs.edit().putBoolean(key, true).apply()
                        com.siamts.synapse.notification.SynapseNotificationHelper.showMilestoneUnlockedNotification(
                            ctx,
                            "Awesome consistency! You hit a $streakDays-day streak milestone."
                        )
                    }
                } catch (_: Throwable) { }
            }

            val avgScore = if (quizRecords.isNotEmpty()) {
                (quizRecords.map { (it.score * 100) / it.totalQuestions.coerceAtLeast(1) }.average()).toInt()
            } else {
                0
            }

            val totalTopics = 20
            val overallPercent = if (totalTopics > 0) {
                ((distinctTopicsDone.toFloat() / totalTopics.toFloat()) * 100).toInt().coerceIn(0, 100)
            } else {
                0
            }

            val progressMsg = when {
                distinctTopicsDone == 0 -> "Welcome! Every lesson builds your foundation."
                distinctTopicsDone < 5 -> "Great start! Keep building your momentum."
                distinctTopicsDone < 15 -> "Great work! Every lesson makes a new connection."
                else -> "Outstanding progress! You're mastering your curriculum."
            }

            // 3. User-created Learning Plan tasks synced from MySQL (auth/tasks.php) with SQLite fallback
            val mgr = sessionManager ?: SessionManager.getInstanceOrNull()
            val activeUid = mgr?.getUserIdCached()?.takeIf { it > 0 } ?: 1
            val activeEmail = mgr?.getUserEmailCached()
            val remoteTasks = try {
                val resp = learningPlanApi.getLearningPlan(userId = activeUid, email = activeEmail)
                android.util.Log.d("DashboardViewModel", "tasks.php HTTP=${resp.code()} count=${resp.body()?.tasks?.size ?: 0}")
                if (resp.isSuccessful && resp.body()?.status == "success") {
                    resp.body()?.tasks?.map { dto ->
                        LearningTaskEntity(
                            id = dto.id.toLongOrNull() ?: 0L,
                            userId = activeUid,
                            title = dto.title,
                            category = dto.category ?: "Lesson",
                            duration = dto.duration ?: "15 min",
                            isCompleted = dto.isCompleted
                        )
                    }
                } else null
            } catch (t: Throwable) {
                android.util.Log.e("DashboardViewModel", "tasks.php error: ${t.message}")
                null
            }
            val tasks = remoteTasks ?: try { learningTaskDao.getAllTasks() } catch (_: Throwable) { emptyList() }
            val planItems = tasks.map { t ->
                PlanItem(
                    id = t.id.toString(),
                    title = t.title,
                    category = t.category,
                    duration = t.duration,
                    iconEmoji = when (t.category.lowercase(Locale.ROOT)) {
                        "quiz" -> "❓"
                        "revision" -> "🎴"
                        else -> "▶"
                    },
                    isCompleted = t.isCompleted
                )
            }

            val totalMinutes = tasks.sumOf {
                it.duration.filter { c -> c.isDigit() }.toIntOrNull() ?: 15
            }
            val totalTimeText = if (totalMinutes > 0) "${totalMinutes} min" else "0 min"

            _uiState.update { current ->
                current.copy(
                    userName = userName,
                    profilePhotoUri = photo,
                    dateText = formatCurrentDate(),
                    overallProgress = overallPercent,
                    progressMessage = progressMsg,
                    topicsDone = distinctTopicsDone,
                    totalTopics = totalTopics,
                    quizScore = avgScore,
                    quizzesAttempted = quizRecords.size,
                    studyStreakDays = streakDays,
                    todayPlanTotalTime = totalTimeText,
                    todayPlanItems = planItems
                )
            }
        }
    }

    fun addLearningTask(title: String, category: String = "Lesson", duration: String = "15 min") {
        if (title.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val activeUid = (sessionManager ?: SessionManager.getInstanceOrNull())?.getUserIdCached()?.takeIf { it > 0 } ?: 1
            val entity = LearningTaskEntity(
                userId = activeUid,
                title = title.trim(),
                category = category.trim().ifBlank { "Lesson" },
                duration = duration.trim().ifBlank { "15 min" },
                isCompleted = false
            )
            learningTaskDao.insertTask(entity)
            loadLocalStatsAndTasks()

            // Dual-Sync: Call POST learning_plan.php & push stats to sync_progress.php
            try {
                val user = sessionManager?.getSessionUser()
                learningPlanApi.addLearningTask(
                    title = title.trim(),
                    category = category.trim().ifBlank { "Lesson" },
                    duration = duration.trim().ifBlank { "15 min" },
                    userId = user?.id,
                    email = user?.email
                )
                com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(activeUid, user?.email)
            } catch (e: Exception) {
                android.util.Log.e("DashboardViewModel", "Remote addLearningTask failed", e)
            }
        }
    }

    fun toggleTaskCompletion(taskIdStr: String, isCompleted: Boolean) {
        val taskId = taskIdStr.toLongOrNull() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            learningTaskDao.updateTaskCompletion(taskId, isCompleted)
            loadLocalStatsAndTasks()

            // Dual-Sync: Call POST learning_plan.php?action=toggle & push progress
            try {
                val user = sessionManager?.getSessionUser()
                val uid = user?.id?.takeIf { it > 0 } ?: (sessionManager?.getUserIdCached()?.takeIf { it > 0 } ?: 1)
                learningPlanApi.toggleLearningTask(
                    taskId = taskId,
                    isCompleted = if (isCompleted) 1 else 0,
                    userId = uid,
                    email = user?.email
                )
                com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(uid, user?.email)
            } catch (e: Exception) {
                android.util.Log.e("DashboardViewModel", "Remote toggleLearningTask failed", e)
            }
        }
    }

    fun deleteLearningTask(taskIdStr: String) {
        val taskId = taskIdStr.toLongOrNull() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            learningTaskDao.deleteTask(taskId)
            loadLocalStatsAndTasks()

            // Dual-Sync: Call POST learning_plan.php?action=delete
            try {
                val user = sessionManager?.getSessionUser()
                learningPlanApi.deleteLearningTask(
                    taskId = taskId,
                    userId = user?.id,
                    email = user?.email
                )
            } catch (e: Exception) {
                android.util.Log.e("DashboardViewModel", "Remote deleteLearningTask failed", e)
            }
        }
    }

    fun syncFromServer(isPullToRefresh: Boolean = false) {
        viewModelScope.launch {
            if (isPullToRefresh) {
                _uiState.update { it.copy(isRefreshing = true) }
            }
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val user = manager?.getSessionUser()
            val uid = user?.id?.takeIf { it > 0 } ?: manager?.getUserIdCached()?.takeIf { it > 0 } ?: 0
            if (uid > 0) {
                try {
                    com.siamts.synapse.data.local.UserProgressSyncManager.pullAndHydrateProgress(
                        userId = uid,
                        email = user?.email ?: manager?.getUserEmailCached(),
                        forceRefresh = true
                    )
                } catch (_: Throwable) {}
                observeLessonProgress(uid.toString())
            }
            loadLocalStatsAndTasks()
            loadDashboardData()
            if (isPullToRefresh) {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun loadDashboardData(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            loadLocalStatsAndTasks()

            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val user = manager?.getSessionUser()

            repository.getHomeDashboard(userId = user?.id, email = user?.email).fold(
                onSuccess = { data ->
                    val recTitle = data.brainMap?.recommendationTitle ?: "Start Track 1: Python & Coding Logic"
                    val recSub = data.brainMap?.recommendationSubtitle ?: "Begin your 2-minute daily concept lessons · 15 min"

                    _uiState.update { current ->
                        current.copy(
                            recommendedTitle = recTitle,
                            recommendedSubtitle = recSub
                        )
                    }
                },
                onFailure = {
                    // Local state remains pristine offline
                }
            )
        }
    }

    fun onTabSelected(index: Int) {
        _uiState.update { it.copy(selectedTab = index) }
    }

    fun onPlanItemClicked(itemId: String) {
        // Toggle plan item completion on click
        val item = _uiState.value.todayPlanItems.firstOrNull { it.id == itemId }
        if (item != null) {
            toggleTaskCompletion(itemId, !item.isCompleted)
        }
    }

    fun onAskAiTutorClicked() {
        // Handled in UI layer
    }

    fun retry() {
        loadDashboardData(forceRefresh = true)
    }

    fun refresh() {
        loadDashboardData(forceRefresh = true)
    }
}
