package com.siamts.synapse.data.local

import com.siamts.synapse.data.remote.FullProgressPushRequest
import com.siamts.synapse.data.remote.RemoteLessonProgressDto
import com.siamts.synapse.data.remote.RemoteNoteDto
import com.siamts.synapse.data.remote.RemoteQuizAttemptDto
import com.siamts.synapse.data.remote.RetrofitClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates strict per-user MySQL <-> local Room DB state synchronization.
 *
 * - On login / account switch: calls `sync_progress.php?action=pull` for the specific `userId`
 *   and hydrates local Room DB + SessionManager scoped keys.
 * - On lesson / quiz / note completion & logout: pushes the user's progress to
 *   `sync_progress.php` (`action="push"`) in the background.
 */
object UserProgressSyncManager {

    private val syncScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    @Volatile
    private var lastPulledUserId: Int = -1

    @Volatile
    private var lastPullTimestampMs: Long = 0L

    fun resetPullCache() {
        lastPulledUserId = -1
        lastPullTimestampMs = 0L
    }

    /**
     * Pulls ALL saved progress (lesson_progress, quiz_attempts, user_notes, streak, study_goal, study_minutes)
     * for [userId] from MySQL (`sync_progress.php?action=pull`) and hydrates Room DB + SessionManager.
     */
    suspend fun pullAndHydrateProgress(
        userId: Int,
        email: String? = null,
        forceRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (userId <= 0) return@withContext false
        val now = System.currentTimeMillis()
        if (!forceRefresh && lastPulledUserId == userId) return@withContext true
        if (forceRefresh && lastPulledUserId == userId && (now - lastPullTimestampMs) < 1200L) {
            return@withContext true
        }

        try {
            val response = RetrofitClient.progressApi.pullProgress(
                action = "pull",
                userId = userId,
                email = email
            )
            if (!response.isSuccessful) return@withContext false
            val body = response.body() ?: return@withContext false
            if (!body.status.equals("success", ignoreCase = true)) return@withContext false

            // Guard against cross-user mismatch if server returned a different userId
            if (body.userId > 0 && body.userId != userId) return@withContext false

            lastPulledUserId = userId
            lastPullTimestampMs = System.currentTimeMillis()
            val userIdStr = userId.toString()

            val progressDao = SynapseDatabase.getLessonProgressDao()
            val quizDao = SynapseDatabase.getInstance()
            val notesDao = SynapseDatabase.getNotesDao()
            val sm = SessionManager.getInstanceOrNull()

            // 1. Hydrate lesson_progress strictly under this userId (merging flags safely)
            val existingProgressMap = progressDao.getProgressForUser(userIdStr)
                .associateBy { "${TrackMapping.normalizeTrackId(it.trackId)}_${it.chapterIndex}" }

            body.lessonProgress.forEach { remote ->
                val normTrack = TrackMapping.normalizeTrackId(remote.trackId)
                val idx = if (remote.chapterIndex in 1..5) remote.chapterIndex
                else TrackMapping.chapterIndex(remote.lessonId, normTrack)
                val existingRow = existingProgressMap["${normTrack}_$idx"]
                val lessonId = remote.lessonId.ifBlank {
                    TrackMapping.canonicalLessonNumericId(normTrack, idx).toString()
                }
                val cDone = remote.conceptDone || remote.lessonCompleted || (existingRow?.conceptDone == true)
                val qDone = remote.quizDone || remote.quizCompleted || (existingRow?.quizDone == true)
                if (cDone || qDone || remote.isCompleted) {
                    progressDao.saveProgress(
                        LessonProgressEntity(
                            lessonId = lessonId,
                            trackId = normTrack,
                            userId = userIdStr,
                            chapterIndex = idx,
                            conceptDone = cDone,
                            quizDone = qDone,
                            lessonCompleted = cDone,
                            quizCompleted = qDone,
                            isCompleted = true,
                            completedAt = maxOf(remote.completedAt, existingRow?.completedAt ?: 0L)
                                .takeIf { it > 0L } ?: System.currentTimeMillis()
                        )
                    )
                }
            }

            // 2. Hydrate quiz_attempts strictly under this userId (avoid duplicates)
            val existingRecords = quizDao.getAllRecords()
            body.quizAttempts.forEach { qa ->
                val alreadyExists = existingRecords.any { rec ->
                    rec.userId == userId &&
                        rec.subjectId.equals(qa.subjectId, ignoreCase = true) &&
                        rec.chapterId == qa.chapterId &&
                        rec.score == qa.score &&
                        rec.totalQuestions == qa.totalQuestions
                }
                if (!alreadyExists) {
                    quizDao.insertQuizRecord(
                        QuizRecordEntity(
                            userId = userId,
                            subjectId = qa.subjectId,
                            chapterId = qa.chapterId,
                            score = qa.score,
                            totalQuestions = qa.totalQuestions.coerceAtLeast(1),
                            completedAt = if (qa.completedAt > 0L) qa.completedAt else System.currentTimeMillis()
                        )
                    )
                }
            }

            // 3. Hydrate user_notes strictly under this userId
            body.userNotes.forEach { note ->
                if (note.content.isNotBlank()) {
                    notesDao.insertNote(
                        NoteEntity(
                            userId = userId,
                            subjectId = note.subjectId,
                            chapterId = note.chapterId,
                            title = note.title.ifBlank { "Study Note" },
                            content = note.content,
                            category = "SUBJECT",
                            trackName = TrackMapping.formatSubjectDisplayName(note.subjectId),
                            createdAt = if (note.createdAt > 0L) note.createdAt else System.currentTimeMillis()
                        )
                    )
                }
            }

            // 4. Hydrate streak, study_goal, and study_minutes scoped to this userId
            sm?.setStudyStreak(
                streak = body.streak.coerceAtLeast(0),
                lastActiveDate = body.lastActiveDate,
                userId = userId
            )
            body.studyGoal?.takeIf { it.isNotBlank() }?.let { goal ->
                sm?.setStudyGoal(goal = goal, userId = userId)
            }
            if (body.studyMinutes > 0) {
                sm?.setStudyMinutes(minutes = body.studyMinutes, userId = userId)
            }

            // Ensure any restored quiz_attempts also credit chapter quizDone for this user only
            SynapseDatabase.backfillQuizProgressFromQuizRecords(userIdStr)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Pushes all local progress for [userId] to MySQL (`sync_progress.php` with `action="push"`).
     */
    suspend fun pushFullProgress(userId: Int, email: String? = null) = withContext(Dispatchers.IO) {
        if (userId <= 0) return@withContext
        try {
            val userIdStr = userId.toString()
            val progressList = SynapseDatabase.getLessonProgressDao().getProgressForUser(userIdStr)
            val quizRecords = SynapseDatabase.getInstance().getAllRecords().filter { it.userId == userId }
            val notesList = SynapseDatabase.getNotesDao().getAllNotes(userId)
            val sm = SessionManager.getInstanceOrNull()
            val streak = sm?.getStudyStreak(userId) ?: 0
            val goal = sm?.getStudyGoal(userId) ?: "25 min / day"
            val minutes = sm?.getStudyMinutes(userId) ?: 0
            val distinctCredits = progressList
                .distinctBy { "${TrackMapping.normalizeTrackId(it.trackId)}_${it.chapterIndex}" }
                .sumOf {
                    val c = if (it.conceptDone || it.lessonCompleted) 0.5 else 0.0
                    val q = if (it.quizDone || it.quizCompleted) 0.5 else 0.0
                    c + q
                }
            val overallPct = ((distinctCredits / 20.0) * 100.0).toInt().coerceIn(0, 100)

            val request = FullProgressPushRequest(
                action = "push",
                userId = userId,
                email = email ?: sm?.getUserEmailCached(),
                lessonProgress = progressList.map { lp ->
                    RemoteLessonProgressDto(
                        lessonId = lp.lessonId,
                        trackId = lp.trackId,
                        userId = userIdStr,
                        chapterIndex = lp.chapterIndex,
                        conceptDone = lp.conceptDone,
                        quizDone = lp.quizDone,
                        lessonCompleted = lp.lessonCompleted,
                        quizCompleted = lp.quizCompleted,
                        isCompleted = lp.isCompleted,
                        completedAt = lp.completedAt
                    )
                },
                quizAttempts = quizRecords.map { rec ->
                    RemoteQuizAttemptDto(
                        id = rec.id,
                        userId = userId,
                        subjectId = rec.subjectId,
                        chapterId = rec.chapterId,
                        score = rec.score,
                        totalQuestions = rec.totalQuestions,
                        completedAt = rec.completedAt
                    )
                },
                userNotes = notesList.map { n ->
                    RemoteNoteDto(
                        id = n.id,
                        userId = userId,
                        subjectId = n.subjectId,
                        chapterId = n.chapterId,
                        title = n.title,
                        content = n.content,
                        createdAt = n.createdAt
                    )
                },
                streak = streak,
                studyGoal = goal,
                studyMinutes = minutes,
                overallPercentage = overallPct
            )
            RetrofitClient.progressApi.pushProgress(request)
        } catch (_: Throwable) {}
    }

    /**
     * Fire-and-forget background push triggered when lessons/quizzes/notes complete.
     */
    fun pushInBackground(userId: Int, email: String? = null) {
        if (userId <= 0) return
        syncScope.launch {
            pushFullProgress(userId, email)
        }
    }
}
