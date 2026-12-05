package com.siamts.synapse.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siamts.synapse.data.local.SessionManager
import com.siamts.synapse.data.repository.HomeRepository
import com.siamts.synapse.data.repository.HomeRepositoryImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Clean MVVM ViewModel managing Home Screen state, live MySQL data fetching, and interactions.
 */
class HomeViewModel(
    private val repository: HomeRepository = HomeRepositoryImpl(),
    private val sessionManager: SessionManager? = SessionManager.getInstanceOrNull(),
    private val quizDao: com.siamts.synapse.data.local.QuizDao = com.siamts.synapse.data.local.QuizLocalDatabase.getInstance(),
    private val chapterDao: com.siamts.synapse.data.local.ChapterDao = com.siamts.synapse.data.local.QuizLocalDatabase.getChapterDao(),
    private val taskDao: com.siamts.synapse.data.local.LearningTaskDao = com.siamts.synapse.data.local.QuizLocalDatabase.getLearningTaskDao()
) : ViewModel() {

    private val _uiState = MutableStateFlow(HomeUiState(isLoading = false))
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    init {
        observeUserSession()
        observeLessonProgress()
        loadLocalStats()
        loadDailyTasks()
        loadHomeData()
    }

    private var lessonProgressJob: kotlinx.coroutines.Job? = null

    private fun observeLessonProgress(explicitUserId: String? = null) {
        val progressDao = com.siamts.synapse.data.local.SynapseDatabase.getLessonProgressDao()
        lessonProgressJob?.cancel()
        lessonProgressJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val userId = explicitUserId ?: (manager?.getSessionUser()?.id ?: 1).toString()
            try {
                // Only backfill for the actual logged-in user — never double-write to userId "1"
                com.siamts.synapse.data.local.SynapseDatabase.backfillQuizProgressFromQuizRecords(userId)
            } catch (_: Throwable) {}

            progressDao.observeProgressForUser(userId).collect { progressList ->
                val totalTopics = 20
                // Two-stage completion credits: conceptDone = +0.5 credit (+10%), quizDone = +0.5 credit (+10%)
                val totalCredits = progressList.sumOf { (if (it.conceptDone || it.lessonCompleted) 0.5 else 0.0) + (if (it.quizDone || it.quizCompleted) 0.5 else 0.0) }
                val overallPercent = ((totalCredits / totalTopics.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                val distinctTopicsDone = totalCredits.toInt().coerceAtMost(totalTopics)

                _uiState.update { current ->
                    current.copy(
                        overallProgress = overallPercent,
                        topicsDone = distinctTopicsDone,
                        totalTopics = totalTopics
                    )
                }
            }
        }
    }

    private var lastObservedUserId: Int = -1

    private fun observeUserSession() {
        val manager = sessionManager ?: SessionManager.getInstanceOrNull() ?: return
        viewModelScope.launch {
            manager.sessionStateFlow.collect { sessionState ->
                if (sessionState is com.siamts.synapse.data.local.AuthSessionState.Authenticated) {
                    val realName = sessionState.user.name.takeIf { it.isNotBlank() } ?: "Student"
                    val newUserId = sessionState.user.id
                    _uiState.update { current ->
                        current.copy(
                            userName = realName,
                            profilePhotoUri = sessionState.user.photoUrl
                        )
                    }
                    // If the userId changed (account switch), pull remote progress & reload all stats cleanly
                    if (newUserId != lastObservedUserId && newUserId > 0) {
                        lastObservedUserId = newUserId
                        _uiState.update { current ->
                            current.copy(
                                overallProgress = 0,
                                topicsDone = 0,
                                quizScore = 0,
                                studyStreakDays = 0,
                                quizzesAttempted = 0,
                                dailyTasks = emptyList(),
                                recentSessions = emptyList()
                            )
                        }
                        try {
                            com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(
                                userId = newUserId,
                                email = sessionState.user.email
                            )
                            com.siamts.synapse.data.local.UserProgressSyncManager.pullAndHydrateProgress(
                                userId = newUserId,
                                email = sessionState.user.email
                            )
                        } catch (_: Throwable) {}
                        observeLessonProgress(newUserId.toString())
                        loadLocalStats()
                        loadDailyTasks()
                        loadHomeData()
                    }
                } else if (sessionState is com.siamts.synapse.data.local.AuthSessionState.Unauthenticated) {
                    lastObservedUserId = -1
                    lessonProgressJob?.cancel()
                    _uiState.update { current ->
                        current.copy(
                            overallProgress = 0,
                            topicsDone = 0,
                            quizScore = 0,
                            studyStreakDays = 0,
                            quizzesAttempted = 0,
                            dailyTasks = emptyList(),
                            recentSessions = emptyList(),
                            userName = ""
                        )
                    }
                }
            }
        }
    }

    private fun loadLocalStats() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val user = manager?.getSessionUser()
            val userName = user?.name?.takeIf { it.isNotBlank() } ?: _uiState.value.userName.ifBlank { "Student" }

            // Strictly filter study sessions by current user
            val studySessions = try {
                com.siamts.synapse.data.local.QuizLocalDatabase.getStudySessionDao().getAllSessions()
            } catch (_: Throwable) { emptyList() }
            val quizRecords = try { quizDao.getAllRecords() } catch (_: Throwable) { emptyList() }
            val userIdStr = (user?.id ?: 1).toString()
            // Strict per-user progress only — never merge with userId "1" for other accounts
            val progressList = try {
                val dao = com.siamts.synapse.data.local.SynapseDatabase.getLessonProgressDao()
                dao.getProgressForUser(userIdStr)
            } catch (_: Throwable) { emptyList() }

            val totalCredits = progressList.sumOf { (if (it.conceptDone || it.lessonCompleted) 0.5 else 0.0) + (if (it.quizDone || it.quizCompleted) 0.5 else 0.0) }
            val distinctTopicsDone = totalCredits.toInt().coerceAtMost(20)

            val streak = if (distinctTopicsDone > 0 || quizRecords.isNotEmpty() || studySessions.isNotEmpty()) {
                val dates = studySessions.map { it.studyDate }.filter { it.isNotBlank() }.distinct().sortedDescending()
                if (dates.isNotEmpty()) {
                    manager?.recordActiveStudyDay() ?: manager?.getStudyStreak() ?: dates.size
                } else {
                    manager?.recordActiveStudyDay() ?: manager?.getStudyStreak() ?: 0
                }
            } else {
                0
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

            val activeDates = studySessions.map { it.studyDate }.filter { it.isNotBlank() }.distinct()
            val cal = java.util.Calendar.getInstance()
            cal.firstDayOfWeek = java.util.Calendar.MONDAY
            cal.set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.MONDAY)
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            val currentWeekDates = (0..6).map { offset ->
                val c = cal.clone() as java.util.Calendar
                c.add(java.util.Calendar.DAY_OF_MONTH, offset)
                sdf.format(c.time)
            }
            val weeklyBooleans = currentWeekDates.map { it in activeDates }
            val bestStreak = maxOf(streak, activeDates.size)

            _uiState.update { current ->
                current.copy(
                    userName = userName,
                    overallProgress = overallPercent,
                    topicsDone = distinctTopicsDone,
                    totalTopics = totalTopics,
                    quizScore = avgScore,
                    quizzesAttempted = quizRecords.size,
                    studyStreakDays = streak,
                    bestStreakDays = bestStreak,
                    weeklyActiveDays = weeklyBooleans
                )
            }
        }
    }

    fun loadDailyTasks() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val mgr = sessionManager ?: SessionManager.getInstanceOrNull()
            val activeUid = mgr?.getUserIdCached()?.takeIf { it > 0 } ?: 1
            val activeEmail = mgr?.getUserEmailCached()

            val remoteTasks = try {
                val resp = com.siamts.synapse.data.remote.RetrofitClient.learningPlanApi.getLearningPlan(
                    userId = activeUid,
                    email = activeEmail
                )
                android.util.Log.d("HomeViewModel", "tasks.php HTTP=${resp.code()} count=${resp.body()?.tasks?.size ?: 0}")
                if (resp.isSuccessful && resp.body()?.status == "success") {
                    resp.body()?.tasks?.map { dto ->
                        com.siamts.synapse.data.local.LearningTaskEntity(
                            id = dto.id.toLongOrNull() ?: 0L,
                            userId = activeUid,
                            title = dto.title,
                            duration = dto.duration ?: "15 min",
                            isCompleted = dto.isCompleted
                        )
                    }
                } else null
            } catch (t: Throwable) {
                android.util.Log.e("HomeViewModel", "tasks.php error: ${t.message}")
                null
            }

            val tasks = remoteTasks ?: try { taskDao.getAllTasks() } catch (_: Throwable) { emptyList() }
            val completedCount = tasks.count { it.isCompleted }
            val goalPct = if (tasks.isNotEmpty()) {
                ((completedCount.toFloat() / tasks.size.toFloat()) * 100).toInt().coerceIn(0, 100)
            } else if (_uiState.value.topicsDone > 0) {
                ((_uiState.value.topicsDone.toFloat() / _uiState.value.totalTopics.toFloat()) * 100).toInt().coerceIn(0, 100)
            } else {
                0
            }
            _uiState.update { current ->
                current.copy(
                    dailyTasks = tasks,
                    todayGoalPercent = goalPct
                )
            }
        }
    }

    fun addStudyTask(title: String, duration: String = "15 min") {
        if (title.isBlank()) return
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val activeUid = (sessionManager ?: SessionManager.getInstanceOrNull())?.getUserIdCached()?.takeIf { it > 0 } ?: 1
            val newTask = com.siamts.synapse.data.local.LearningTaskEntity(
                userId = activeUid,
                title = title.trim(),
                duration = duration.trim(),
                isCompleted = false
            )
            try {
                taskDao.insertTask(newTask)
                runCatching {
                    com.siamts.synapse.data.remote.RetrofitClient.learningPlanApi.addLearningTask(
                        title = newTask.title,
                        duration = newTask.duration
                    )
                }
                com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(
                    activeUid,
                    sessionManager?.getUserEmailCached()
                )
            } catch (_: Throwable) {}
            loadDailyTasks()
        }
    }

    fun toggleStudyTask(taskId: Long, isCompleted: Boolean) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                taskDao.updateTaskCompletion(taskId, isCompleted)
                runCatching {
                    com.siamts.synapse.data.remote.RetrofitClient.learningPlanApi.toggleLearningTask(
                        taskId = taskId,
                        isCompleted = if (isCompleted) 1 else 0
                    )
                }
                val uid = sessionManager?.getUserIdCached()?.takeIf { it > 0 } ?: 1
                com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(
                    uid,
                    sessionManager?.getUserEmailCached()
                )
            } catch (_: Throwable) {}
            loadDailyTasks()
        }
    }

    fun deleteStudyTask(taskId: Long) {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                taskDao.deleteTask(taskId)
                runCatching {
                    com.siamts.synapse.data.remote.RetrofitClient.learningPlanApi.deleteLearningTask(
                        taskId = taskId
                    )
                }
            } catch (_: Throwable) {}
            loadDailyTasks()
        }
    }

    fun setAddTaskDialogVisible(visible: Boolean) {
        _uiState.update { it.copy(showAddTaskDialog = visible) }
    }

    fun loadHomeData(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null) }
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            val user = manager?.getSessionUser()

            repository.getHomeDashboard(userId = user?.id, email = user?.email).fold(
                onSuccess = { data ->
                    val student = data.student
                    val studentName = user?.name?.takeIf { it.isNotBlank() } ?: student?.name?.takeIf { it.isNotBlank() } ?: _uiState.value.userName.ifBlank { "Student" }
                    val serverPhoto = listOfNotNull(
                        student?.photoUrl,
                        student?.avatarUrl,
                        student?.profilePhoto,
                        student?.profileImage
                    ).firstOrNull { it.isNotBlank() }
                    val photoUrl = serverPhoto ?: user?.photoUrl
                    if (!serverPhoto.isNullOrBlank() && serverPhoto != user?.photoUrl) {
                        manager?.updateUserPhoto(serverPhoto)
                    }
                    val courseText = user?.course?.takeIf { it.isNotBlank() } ?: student?.course?.takeIf { it.isNotBlank() } ?: "Placement & Micro-Learning Prep"
                    val interestsText = if (!student?.interests.isNullOrEmpty()) {
                        "Interests: " + student?.interests?.joinToString(", ")
                    } else {
                        "Interests: Python, SQL, AI, Aptitude"
                    }

                    val sessions = data.recentSessions.map { s ->
                        RecentSession(
                            id = s.id,
                            chapterId = s.chapterId,
                            title = s.title,
                            category = s.category,
                            subjectSlug = s.subjectSlug,
                            timeAgo = s.timeAgo,
                            progress = s.progress
                        )
                    }

                    val subjects = data.subjects.map { sb ->
                        HomeSubjectItem(
                            id = sb.id,
                            name = sb.name,
                            slug = sb.slug,
                            iconSymbol = sb.iconSymbol,
                            colorHex = sb.colorHex,
                            totalChapters = sb.totalChapters,
                            completedChapters = sb.completedChapters,
                            progressPercent = sb.progressPercent,
                            isInterested = sb.isInterested
                        )
                    }

                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            errorMessage = null,
                            userName = studentName,
                            greeting = data.greeting.ifBlank { "Welcome Back," },
                            mindPower = current.overallProgress,
                            profilePhotoUri = photoUrl,
                            course = courseText,
                            interests = interestsText,
                            progressMessage = data.progressMessage,
                            continueChapterTitle = data.continueLearning?.chapterTitle,
                            continueSubjectSlug = data.continueLearning?.subjectSlug,
                            continueChapterId = data.continueLearning?.chapterId ?: 0,
                            recentSessions = sessions,
                            subjects = subjects
                        )
                    }
                },
                onFailure = { error ->
                    _uiState.update { current ->
                        current.copy(
                            isLoading = false,
                            errorMessage = null // Keep local dashboard pristine offline
                        )
                    }
                }
            )
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onTabSelected(index: Int) {
        _uiState.update { it.copy(selectedTab = index) }
    }

    fun onActionClicked(actionId: String) {
        // Navigation callback handled at UI layer
    }

    fun onSessionClicked(sessionId: String) {
        // Navigation callback handled at UI layer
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
            loadLocalStats()
            loadDailyTasks()
            loadHomeData()
            if (isPullToRefresh) {
                _uiState.update { it.copy(isRefreshing = false) }
            }
        }
    }

    fun retry() {
        syncFromServer(isPullToRefresh = true)
    }

    fun refresh() {
        syncFromServer(isPullToRefresh = true)
    }
}
