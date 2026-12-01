package com.siamts.synapse.data.remote

import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

data class SyncProgressRequest(
    @SerializedName("user_id") val userId: Int = 1,
    @SerializedName("track_id") val trackId: String,
    @SerializedName("lesson_id") val lessonId: String,
    @SerializedName("chapter_index") val chapterIndex: Int = 1,
    @SerializedName("concept_done") val conceptDone: Boolean = true,
    @SerializedName("quiz_done") val quizDone: Boolean = false,
    @SerializedName("lesson_completed") val lessonCompleted: Boolean = conceptDone,
    @SerializedName("quiz_completed") val quizCompleted: Boolean = quizDone,
    @SerializedName("is_completed") val isCompleted: Boolean = (conceptDone || quizDone),
    @SerializedName("reset") val reset: Boolean = false
)

data class SyncProgressResponse(
    @SerializedName("status") val status: String? = null,
    @SerializedName("synced_count") val syncedCount: Int = 0,
    @SerializedName("message") val message: String? = null
)

data class RemoteLessonProgressDto(
    @SerializedName("lessonId") val lessonId: String = "",
    @SerializedName("trackId") val trackId: String = "",
    @SerializedName("userId") val userId: String = "",
    @SerializedName("chapterIndex") val chapterIndex: Int = 1,
    @SerializedName("conceptDone") val conceptDone: Boolean = false,
    @SerializedName("quizDone") val quizDone: Boolean = false,
    @SerializedName("lessonCompleted") val lessonCompleted: Boolean = false,
    @SerializedName("quizCompleted") val quizCompleted: Boolean = false,
    @SerializedName("isCompleted") val isCompleted: Boolean = false,
    @SerializedName("completedAt") val completedAt: Long = 0L
)

data class RemoteQuizAttemptDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("userId") val userId: Int = 0,
    @SerializedName("subjectId") val subjectId: String = "",
    @SerializedName("chapterId") val chapterId: String = "1",
    @SerializedName("score") val score: Int = 0,
    @SerializedName("totalQuestions") val totalQuestions: Int = 5,
    @SerializedName("completedAt") val completedAt: Long = 0L
)

data class RemoteNoteDto(
    @SerializedName("id") val id: Long = 0L,
    @SerializedName("userId") val userId: Int = 0,
    @SerializedName("subjectId") val subjectId: String? = null,
    @SerializedName("chapterId") val chapterId: Int? = null,
    @SerializedName("title") val title: String = "",
    @SerializedName("content") val content: String = "",
    @SerializedName("createdAt") val createdAt: Long = 0L
)

data class FullProgressPullResponse(
    @SerializedName("status") val status: String? = null,
    @SerializedName("userId") val userId: Int = 0,
    @SerializedName("lesson_progress") val lessonProgress: List<RemoteLessonProgressDto> = emptyList(),
    @SerializedName("quiz_attempts") val quizAttempts: List<RemoteQuizAttemptDto> = emptyList(),
    @SerializedName("user_notes") val userNotes: List<RemoteNoteDto> = emptyList(),
    @SerializedName("streak") val streak: Int = 0,
    @SerializedName("last_active_date") val lastActiveDate: String? = null,
    @SerializedName("study_goal") val studyGoal: String? = null,
    @SerializedName("study_minutes") val studyMinutes: Int = 0,
    @SerializedName("overall_percentage") val overallPercentage: Int = 0
)

data class FullProgressPushRequest(
    @SerializedName("action") val action: String = "push",
    @SerializedName("user_id") val userId: Int,
    @SerializedName("email") val email: String? = null,
    @SerializedName("lesson_progress") val lessonProgress: List<RemoteLessonProgressDto> = emptyList(),
    @SerializedName("quiz_attempts") val quizAttempts: List<RemoteQuizAttemptDto> = emptyList(),
    @SerializedName("user_notes") val userNotes: List<RemoteNoteDto> = emptyList(),
    @SerializedName("streak") val streak: Int = 0,
    @SerializedName("last_active_date") val lastActiveDate: String? = null,
    @SerializedName("study_goal") val studyGoal: String = "25 min / day",
    @SerializedName("study_minutes") val studyMinutes: Int = 0,
    @SerializedName("overall_percentage") val overallPercentage: Int = 0
)

interface ProgressApi {
    @POST("sync_progress.php")
    suspend fun syncProgress(@Body request: SyncProgressRequest): Response<SyncProgressResponse>

    @POST("auth/sync_progress.php")
    suspend fun syncProgressAuth(@Body request: SyncProgressRequest): Response<SyncProgressResponse>

    @POST("auth/sync_progress.php")
    suspend fun pushProgress(@Body request: FullProgressPushRequest): Response<SyncProgressResponse>

    @GET("sync_progress.php")
    suspend fun getProgress(@Query("user_id") userId: Int = 1): Response<Map<String, Any>>

    @GET("auth/sync_progress.php")
    suspend fun getProgressAuth(@Query("user_id") userId: Int = 1): Response<Map<String, Any>>

    @GET("auth/sync_progress.php")
    suspend fun pullProgress(
        @Query("action") action: String = "pull",
        @Query("user_id") userId: Int,
        @Query("email") email: String? = null
    ): Response<FullProgressPullResponse>
}
