package com.siamts.synapse.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.siamts.synapse.data.model.UserDto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

val Context.sessionDataStore: DataStore<Preferences> by preferencesDataStore(name = "synapse_user_session")

typealias UserSessionManager = SessionManager

/**
 * Singleton managing persistent authentication sessions via Android DataStore Preferences.
 */
class SessionManager private constructor(context: Context) {

    private val dataStore = context.applicationContext.sessionDataStore

    @Volatile
    private var cachedIsLoggedIn: Boolean = false

    @Volatile
    private var cachedAuthToken: String? = null

    @Volatile
    private var cachedUserId: Int = 0

    @Volatile
    private var cachedUserEmail: String? = null

    companion object {
        private val KEY_IS_LOGGED_IN = booleanPreferencesKey("is_logged_in")
        private val KEY_USER_ID = intPreferencesKey("user_id")
        private val KEY_USER_NAME = stringPreferencesKey("user_name")
        private val KEY_USER_EMAIL = stringPreferencesKey("user_email")
        private val KEY_USER_PHONE = stringPreferencesKey("user_phone")
        private val KEY_USER_BIO = stringPreferencesKey("user_bio")
        private val KEY_USER_COURSE = stringPreferencesKey("user_course")
        private val KEY_USER_PREFERRED_LANG = stringPreferencesKey("user_preferred_language")
        private val KEY_USER_STUDY_GOAL = stringPreferencesKey("user_study_goal")
        private val KEY_USER_PHOTO_URL = stringPreferencesKey("user_photo_url")
        private val KEY_USER_INTERESTS = stringPreferencesKey("user_interests")
        private val KEY_AUTH_TOKEN = stringPreferencesKey("auth_token")
        private val KEY_LAST_LOGIN_TIMESTAMP = longPreferencesKey("last_login_timestamp")
        private val KEY_STUDY_REMINDERS_ENABLED = booleanPreferencesKey("study_reminders_enabled")
        private val KEY_NOTIFICATIONS_ENABLED = booleanPreferencesKey("notifications_enabled")
        private val KEY_STUDY_REMINDER_HOUR = intPreferencesKey("study_reminder_hour")
        private val KEY_STUDY_REMINDER_MINUTE = intPreferencesKey("study_reminder_minute")
        private val KEY_STUDY_STREAK = intPreferencesKey("study_streak_days")
        private val KEY_LAST_ACTIVE_DATE = stringPreferencesKey("last_active_date")

        // Scoped per-user preference key factories
        private fun streakKey(userId: Int) = intPreferencesKey("streak_$userId")
        private fun lastActiveDateKey(userId: Int) = stringPreferencesKey("last_active_date_$userId")
        private fun studyGoalKey(userId: Int) = stringPreferencesKey("goal_$userId")
        private fun studyMinutesKey(userId: Int) = intPreferencesKey("study_minutes_$userId")
        private fun remindersEnabledKey(userId: Int) = booleanPreferencesKey("study_reminders_enabled_$userId")
        private fun notificationsEnabledKey(userId: Int) = booleanPreferencesKey("notifications_enabled_$userId")
        private fun reminderHourKey(userId: Int) = intPreferencesKey("study_reminder_hour_$userId")
        private fun reminderMinuteKey(userId: Int) = intPreferencesKey("study_reminder_minute_$userId")
        private fun photoUrlKey(userId: Int) = stringPreferencesKey("photo_url_$userId")

        @Volatile
        private var instance: SessionManager? = null

        fun init(context: Context): SessionManager {
            return instance ?: synchronized(this) {
                instance ?: SessionManager(context.applicationContext).also { instance = it }
            }
        }

        fun getInstance(): SessionManager {
            return checkNotNull(instance) {
                "SessionManager must be initialized before use. Call SessionManager.init(context) in Application or Activity."
            }
        }

        fun getInstanceOrNull(): SessionManager? = instance
    }

    /**
     * Flow emitting the current [AuthSessionState] based on persistent DataStore.
     */
    val sessionStateFlow: Flow<AuthSessionState> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            val isLoggedIn = preferences[KEY_IS_LOGGED_IN] ?: false
            val userId = preferences[KEY_USER_ID] ?: 0
            val email = preferences[KEY_USER_EMAIL].orEmpty()
            val name = preferences[KEY_USER_NAME].orEmpty()
            val token = preferences[KEY_AUTH_TOKEN]
            if (!token.isNullOrBlank()) {
                cachedAuthToken = token
            }
            val authenticated = isLoggedIn && (userId > 0 || email.isNotBlank() || name.isNotBlank())
            cachedIsLoggedIn = authenticated

            if (authenticated) {
                val resolvedId = if (userId > 0) userId else 1
                cachedUserId = resolvedId
                cachedUserEmail = email.takeIf { it.isNotBlank() }
                val interestsRaw = preferences[KEY_USER_INTERESTS].orEmpty()
                val parsedInterests = if (interestsRaw.isNotBlank()) {
                    interestsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                } else {
                    listOf("Computer Science", "Artificial Intelligence", "Mathematics")
                }

                val scopedGoal = preferences[studyGoalKey(resolvedId)]
                    ?: (if (resolvedId == 1) preferences[KEY_USER_STUDY_GOAL] else null)
                    ?: "25 min / day"

                val user = UserDto(
                    id = resolvedId,
                    name = name,
                    email = email,
                    phone = preferences[KEY_USER_PHONE],
                    bio = preferences[KEY_USER_BIO],
                    course = preferences[KEY_USER_COURSE] ?: "B.Tech Computer Science · Year 3",
                    preferredLanguage = preferences[KEY_USER_PREFERRED_LANG] ?: "English",
                    interests = parsedInterests,
                    selectedInterests = parsedInterests,
                    studyGoal = scopedGoal,
                    photoUrl = preferences[KEY_USER_PHOTO_URL],
                    avatarUrl = preferences[KEY_USER_PHOTO_URL],
                    profilePhoto = preferences[KEY_USER_PHOTO_URL]
                )
                AuthSessionState.Authenticated(user)
            } else {
                cachedUserId = 0
                cachedUserEmail = null
                AuthSessionState.Unauthenticated
            }
        }

    /**
     * Saves user login session upon successful authentication.
     * Note: Never saves user password.
     */
    suspend fun saveSession(user: UserDto?, token: String? = null) {
        if (user == null) return
        val resolvedId = if (user.id > 0) user.id else 1
        cachedIsLoggedIn = true
        cachedUserId = resolvedId
        cachedUserEmail = user.email.takeIf { it.isNotBlank() }
        if (!token.isNullOrBlank()) {
            cachedAuthToken = token
        }

        dataStore.edit { preferences ->
            val previousUserId = preferences[KEY_USER_ID] ?: 0
            preferences[KEY_IS_LOGGED_IN] = true
            preferences[KEY_USER_ID] = resolvedId
            preferences[KEY_USER_NAME] = user.name
            preferences[KEY_USER_EMAIL] = user.email
            if (!user.phone.isNullOrBlank()) preferences[KEY_USER_PHONE] = user.phone else preferences.remove(KEY_USER_PHONE)
            if (!user.bio.isNullOrBlank()) preferences[KEY_USER_BIO] = user.bio else preferences.remove(KEY_USER_BIO)
            if (!user.course.isNullOrBlank()) preferences[KEY_USER_COURSE] = user.course
            if (!user.preferredLanguage.isNullOrBlank()) preferences[KEY_USER_PREFERRED_LANG] = user.preferredLanguage
            if (!user.studyGoal.isNullOrBlank()) {
                preferences[studyGoalKey(resolvedId)] = user.studyGoal
                preferences[KEY_USER_STUDY_GOAL] = user.studyGoal
            }
            val userInterests = (user.selectedInterests ?: user.interests).orEmpty()
            if (userInterests.isNotEmpty()) {
                preferences[KEY_USER_INTERESTS] = userInterests.joinToString(",")
            } else {
                preferences.remove(KEY_USER_INTERESTS)
            }
            val resolvedPhoto = listOfNotNull(user.photoUrl, user.avatarUrl, user.profilePhoto, user.profileImage).firstOrNull { it.isNotBlank() }
            if (!resolvedPhoto.isNullOrBlank()) {
                preferences[KEY_USER_PHOTO_URL] = resolvedPhoto
                preferences[photoUrlKey(resolvedId)] = resolvedPhoto
            } else {
                val scopedSaved = preferences[photoUrlKey(resolvedId)]
                if (!scopedSaved.isNullOrBlank()) {
                    preferences[KEY_USER_PHOTO_URL] = scopedSaved
                } else if (previousUserId != resolvedId) {
                    preferences.remove(KEY_USER_PHOTO_URL)
                }
            }
            if (!token.isNullOrBlank()) preferences[KEY_AUTH_TOKEN] = token
            preferences[KEY_LAST_LOGIN_TIMESTAMP] = System.currentTimeMillis()
        }

        // Reload per-user catalog & theme caches
        try {
            com.siamts.synapse.data.repository.SubjectCatalogRepository.getInstanceOrNull()?.reloadForUser(resolvedId)
        } catch (_: Throwable) {}
    }

    /**
     * Direct string/id overload for saving session immediately.
     */
    suspend fun saveSession(
        name: String,
        email: String,
        userId: Int = 1,
        phone: String? = null,
        token: String? = null
    ) {
        saveSession(
            UserDto(
                id = if (userId > 0) userId else 1,
                name = name,
                email = email,
                phone = phone
            ),
            token = token
        )
    }

    val userNameFlow: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences -> preferences[KEY_USER_NAME].orEmpty() }

    suspend fun getUserName(): String {
        return try {
            val prefs = dataStore.data.first()
            prefs[KEY_USER_NAME]?.trim()?.takeIf { it.isNotBlank() } ?: "Student"
        } catch (_: Exception) {
            "Student"
        }
    }

    /** Synchronously returns cached active userId (0 if logged out). */
    fun getUserIdCached(): Int = cachedUserId

    /** Synchronously returns cached active user email (null if logged out). */
    fun getUserEmailCached(): String? = cachedUserEmail

    /** Returns the active user's integer ID (from DataStore). Returns 0 if not logged in. */
    suspend fun getUserId(): Int {
        return try {
            val prefs = dataStore.data.first()
            val uid = prefs[KEY_USER_ID] ?: 0
            if (uid > 0) cachedUserId = uid
            uid
        } catch (_: Exception) { cachedUserId }
    }

    suspend fun updateUserName(name: String) {
        if (name.isBlank()) return
        dataStore.edit { preferences ->
            preferences[KEY_USER_NAME] = name
        }
    }

    val studyStreakFlow: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid <= 0) 0 else (preferences[streakKey(uid)] ?: 0)
        }

    suspend fun recordActiveStudyDay(): Int {
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val yesterday = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(
            java.util.Date(System.currentTimeMillis() - 86400000L)
        )
        var streak = 1
        dataStore.edit { preferences ->
            val uid = (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: 1
            val lastDate = preferences[lastActiveDateKey(uid)].orEmpty()
            val currentStreak = preferences[streakKey(uid)] ?: 0
            streak = when (lastDate) {
                today -> if (currentStreak > 0) currentStreak else 1
                yesterday -> currentStreak + 1
                else -> 1
            }
            preferences[lastActiveDateKey(uid)] = today
            preferences[streakKey(uid)] = streak
        }
        return streak
    }

    suspend fun getStudyStreak(userId: Int? = null): Int {
        return try {
            val prefs = dataStore.data.first()
            val uid = userId ?: prefs[KEY_USER_ID] ?: 0
            if (uid <= 0) 0 else (prefs[streakKey(uid)] ?: 0)
        } catch (_: Exception) {
            0
        }
    }

    suspend fun setStudyStreak(streak: Int, lastActiveDate: String? = null, userId: Int? = null) {
        dataStore.edit { preferences ->
            val uid = userId ?: (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: return@edit
            preferences[streakKey(uid)] = streak.coerceAtLeast(0)
            if (!lastActiveDate.isNullOrBlank()) {
                preferences[lastActiveDateKey(uid)] = lastActiveDate
            }
        }
    }

    suspend fun getStudyGoal(userId: Int? = null): String {
        return try {
            val prefs = dataStore.data.first()
            val uid = userId ?: prefs[KEY_USER_ID] ?: 0
            if (uid <= 0) "25 min / day" else (prefs[studyGoalKey(uid)] ?: "25 min / day")
        } catch (_: Exception) {
            "25 min / day"
        }
    }

    suspend fun setStudyGoal(goal: String, userId: Int? = null) {
        if (goal.isBlank()) return
        dataStore.edit { preferences ->
            val uid = userId ?: (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: return@edit
            preferences[studyGoalKey(uid)] = goal.trim()
            preferences[KEY_USER_STUDY_GOAL] = goal.trim()
        }
    }

    suspend fun getStudyMinutes(userId: Int? = null): Int {
        return try {
            val prefs = dataStore.data.first()
            val uid = userId ?: prefs[KEY_USER_ID] ?: 0
            if (uid <= 0) 0 else (prefs[studyMinutesKey(uid)] ?: 0)
        } catch (_: Exception) {
            0
        }
    }

    suspend fun setStudyMinutes(minutes: Int, userId: Int? = null) {
        dataStore.edit { preferences ->
            val uid = userId ?: (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: return@edit
            preferences[studyMinutesKey(uid)] = minutes.coerceAtLeast(0)
        }
    }

    suspend fun addStudyMinutes(minutes: Int, userId: Int? = null) {
        if (minutes <= 0) return
        dataStore.edit { preferences ->
            val uid = userId ?: (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: return@edit
            val current = preferences[studyMinutesKey(uid)] ?: 0
            preferences[studyMinutesKey(uid)] = current + minutes
        }
    }

    suspend fun updateUserPhoto(photoUrl: String?) {
        dataStore.edit { preferences ->
            val uid = (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: 0
            if (photoUrl.isNullOrBlank()) {
                preferences.remove(KEY_USER_PHOTO_URL)
                if (uid > 0) preferences.remove(photoUrlKey(uid))
            } else {
                preferences[KEY_USER_PHOTO_URL] = photoUrl
                if (uid > 0) preferences[photoUrlKey(uid)] = photoUrl
            }
        }
        try {
            com.siamts.synapse.data.repository.UserPreferencesRepository.getInstanceOrNull()?.setProfileImagePath(photoUrl)
        } catch (_: Throwable) {}
    }

    suspend fun updateInterests(interests: List<String>) {
        dataStore.edit { preferences ->
            if (interests.isNotEmpty()) {
                preferences[KEY_USER_INTERESTS] = interests.joinToString(",")
            }
        }
    }

    val studyRemindersEnabledFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[remindersEnabledKey(uid)] ?: true) else true
        }

    val notificationsEnabledFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[notificationsEnabledKey(uid)] ?: true) else true
        }

    suspend fun setStudyRemindersEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            val uid = (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: 1
            preferences[remindersEnabledKey(uid)] = enabled
        }
    }

    suspend fun setNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { preferences ->
            val uid = (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: 1
            preferences[notificationsEnabledKey(uid)] = enabled
        }
    }

    suspend fun isStudyRemindersEnabled(): Boolean {
        return try {
            val preferences = dataStore.data.first()
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[remindersEnabledKey(uid)] ?: true) else true
        } catch (_: Exception) {
            true
        }
    }

    suspend fun isNotificationsEnabled(): Boolean {
        return try {
            val preferences = dataStore.data.first()
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[notificationsEnabledKey(uid)] ?: true) else true
        } catch (_: Exception) {
            true
        }
    }

    val studyReminderHourFlow: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[reminderHourKey(uid)] ?: 19) else 19
        }

    val studyReminderMinuteFlow: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            if (uid > 0) (preferences[reminderMinuteKey(uid)] ?: 0) else 0
        }

    val studyReminderFormattedTimeFlow: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { preferences ->
            val uid = preferences[KEY_USER_ID] ?: 0
            val hour = if (uid > 0) (preferences[reminderHourKey(uid)] ?: 19) else 19
            val minute = if (uid > 0) (preferences[reminderMinuteKey(uid)] ?: 0) else 0
            val period = if (hour >= 12) "PM" else "AM"
            val displayHour = when {
                hour == 0 -> 12
                hour > 12 -> hour - 12
                else -> hour
            }
            String.format(java.util.Locale.US, "%02d:%02d %s", displayHour, minute, period)
        }

    suspend fun setStudyReminderTime(hour: Int, minute: Int) {
        dataStore.edit { preferences ->
            val uid = (preferences[KEY_USER_ID] ?: cachedUserId).takeIf { it > 0 } ?: 1
            preferences[reminderHourKey(uid)] = hour
            preferences[reminderMinuteKey(uid)] = minute
        }
    }

    suspend fun getStudyReminderHour(): Int {
        return try {
            val prefs = dataStore.data.first()
            val uid = prefs[KEY_USER_ID] ?: 0
            if (uid > 0) (prefs[reminderHourKey(uid)] ?: 19) else 19
        } catch (_: Exception) {
            19
        }
    }

    suspend fun getStudyReminderMinute(): Int {
        return try {
            val prefs = dataStore.data.first()
            val uid = prefs[KEY_USER_ID] ?: 0
            if (uid > 0) (prefs[reminderMinuteKey(uid)] ?: 0) else 0
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Clears active session state upon user logout while preserving per-userId scoped preferences.
     * Also wipes in-memory lesson/chat/quiz/task caches so the next user starts fresh.
     */
    suspend fun clearSession() {
        cachedIsLoggedIn = false
        cachedAuthToken = null
        cachedUserId = 0
        cachedUserEmail = null
        dataStore.edit { preferences ->
            preferences[KEY_IS_LOGGED_IN] = false
            preferences.remove(KEY_AUTH_TOKEN)
            preferences.remove(KEY_USER_ID)
            preferences.remove(KEY_USER_NAME)
            preferences.remove(KEY_USER_EMAIL)
            preferences.remove(KEY_USER_PHONE)
            preferences.remove(KEY_USER_BIO)
            preferences.remove(KEY_USER_PHOTO_URL)
            preferences.remove(KEY_USER_INTERESTS)
            preferences.remove(KEY_USER_STUDY_GOAL)
            preferences.remove(KEY_STUDY_STREAK)
            preferences.remove(KEY_LAST_ACTIVE_DATE)
        }
        // Wipe in-memory DB caches and reload per-user repositories so zero leftover data remains
        try {
            QuizLocalDatabase.getInstanceOrNull()?.clearInMemoryProgressCache()
        } catch (_: Throwable) {}
        try {
            com.siamts.synapse.data.repository.SubjectCatalogRepository.getInstanceOrNull()?.reloadForUser(0)
        } catch (_: Throwable) {}
    }

    fun getAuthTokenCached(): String? = cachedAuthToken

    suspend fun getAuthToken(): String? {
        return try {
            val token = dataStore.data.first()[KEY_AUTH_TOKEN]
            if (!token.isNullOrBlank()) {
                cachedAuthToken = token
                token
            } else {
                cachedAuthToken
            }
        } catch (_: Exception) {
            cachedAuthToken
        }
    }

    /**
     * Synchronously returns cached login state.
     */
    fun isLoggedInCached(): Boolean = cachedIsLoggedIn

    /**
     * Returns true if user has a valid active session.
     */
    suspend fun isLoggedIn(): Boolean {
        return try {
            val preferences = dataStore.data.first()
            val isLoggedIn = preferences[KEY_IS_LOGGED_IN] ?: false
            val userId = preferences[KEY_USER_ID] ?: 0
            val email = preferences[KEY_USER_EMAIL].orEmpty()
            val name = preferences[KEY_USER_NAME].orEmpty()
            val token = preferences[KEY_AUTH_TOKEN]
            if (!token.isNullOrBlank()) {
                cachedAuthToken = token
            }
            val authenticated = isLoggedIn && (userId > 0 || email.isNotBlank() || name.isNotBlank())
            cachedIsLoggedIn = authenticated
            if (authenticated) {
                cachedUserId = if (userId > 0) userId else 1
                cachedUserEmail = email.takeIf { it.isNotBlank() }
            }
            authenticated
        } catch (_: Exception) {
            cachedIsLoggedIn
        }
    }

    /**
     * Returns the cached user object if session is active.
     */
    suspend fun getSessionUser(): UserDto? {
        return try {
            val preferences = dataStore.data.first()
            val isLoggedIn = preferences[KEY_IS_LOGGED_IN] ?: false
            val userId = preferences[KEY_USER_ID] ?: 0
            val email = preferences[KEY_USER_EMAIL].orEmpty()
            val name = preferences[KEY_USER_NAME].orEmpty()
            val authenticated = isLoggedIn && (userId > 0 || email.isNotBlank() || name.isNotBlank())
            if (authenticated) {
                val resolvedId = if (userId > 0) userId else 1
                cachedIsLoggedIn = true
                cachedUserId = resolvedId
                cachedUserEmail = email.takeIf { it.isNotBlank() }
                UserDto(
                    id = resolvedId,
                    name = name,
                    email = email,
                    phone = preferences[KEY_USER_PHONE],
                    bio = preferences[KEY_USER_BIO],
                    course = preferences[KEY_USER_COURSE] ?: "B.Tech Computer Science · Year 3",
                    preferredLanguage = preferences[KEY_USER_PREFERRED_LANG] ?: "English",
                    studyGoal = preferences[studyGoalKey(resolvedId)] ?: "25 min / day",
                    photoUrl = preferences[KEY_USER_PHOTO_URL],
                    avatarUrl = preferences[KEY_USER_PHOTO_URL],
                    profilePhoto = preferences[KEY_USER_PHOTO_URL]
                )
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}

