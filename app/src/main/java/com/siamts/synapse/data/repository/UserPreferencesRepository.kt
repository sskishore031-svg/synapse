package com.siamts.synapse.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.Locale

private val Context.userPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(name = "synapse_user_preferences")

/**
 * Repository persisting offline user preferences including custom scheduled study times.
 */
class UserPreferencesRepository private constructor(context: Context) {

    private val dataStore: DataStore<Preferences> = context.applicationContext.userPreferencesDataStore

    private fun activeUserId(): Int {
        return try {
            val id = com.siamts.synapse.data.local.SessionManager.getInstanceOrNull()?.getUserIdCached() ?: 0
            if (id > 0) id else 1
        } catch (_: Throwable) {
            1
        }
    }

    private fun keyStudyReminderEnabled(uid: Int) = booleanPreferencesKey("study_reminder_enabled_$uid")
    private fun keyStudyReminderHour(uid: Int) = intPreferencesKey("study_reminder_hour_$uid")
    private fun keyStudyReminderMinute(uid: Int) = intPreferencesKey("study_reminder_minute_$uid")
    private fun keyChatPreferredName(uid: Int) = stringPreferencesKey("chat_preferred_name_$uid")
    private fun keyIncludeFormulas(uid: Int) = booleanPreferencesKey("ai_include_formulas_$uid")
    private fun keyIncludeExamples(uid: Int) = booleanPreferencesKey("ai_include_examples_$uid")
    private fun keyUseEmojis(uid: Int) = booleanPreferencesKey("ai_use_emojis_$uid")
    private fun keyProfileImagePath(uid: Int) = stringPreferencesKey("profile_image_path_$uid")

    companion object {
        val KEY_STUDY_REMINDER_ENABLED = booleanPreferencesKey("study_reminder_enabled")
        val KEY_STUDY_REMINDER_HOUR = intPreferencesKey("study_reminder_hour")
        val KEY_STUDY_REMINDER_MINUTE = intPreferencesKey("study_reminder_minute")

        val KEY_PREFERRED_NAME = stringPreferencesKey("ai_preferred_name")
        val KEY_CHAT_PREFERRED_NAME = stringPreferencesKey("chat_preferred_name")
        val KEY_INCLUDE_FORMULAS = booleanPreferencesKey("ai_include_formulas")
        val KEY_INCLUDE_EXAMPLES = booleanPreferencesKey("ai_include_examples")
        val KEY_USE_EMOJIS = booleanPreferencesKey("ai_use_emojis")
        val KEY_PROFILE_IMAGE_PATH = stringPreferencesKey("profile_image_path")

        const val DEFAULT_HOUR = 19 // 7:00 PM
        const val DEFAULT_MINUTE = 0

        @Volatile
        private var instance: UserPreferencesRepository? = null

        fun getInstance(context: Context): UserPreferencesRepository {
            return instance ?: synchronized(this) {
                instance ?: UserPreferencesRepository(context.applicationContext).also { instance = it }
            }
        }

        fun getInstanceOrNull(): UserPreferencesRepository? = instance

        /**
         * Formats 24-hour hour & minute into standard 12-hour format e.g. "07:00 PM".
         */
        fun formatTime(hour: Int, minute: Int): String {
            val period = if (hour >= 12) "PM" else "AM"
            val displayHour = when {
                hour == 0 -> 12
                hour > 12 -> hour - 12
                else -> hour
            }
            return String.format(Locale.US, "%02d:%02d %s", displayHour, minute, period)
        }
    }

    val studyReminderEnabledFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyStudyReminderEnabled(activeUserId())] ?: true }

    val studyReminderHourFlow: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyStudyReminderHour(activeUserId())] ?: DEFAULT_HOUR }

    val studyReminderMinuteFlow: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyStudyReminderMinute(activeUserId())] ?: DEFAULT_MINUTE }

    val studyReminderFormattedTimeFlow: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val uid = activeUserId()
            val h = prefs[keyStudyReminderHour(uid)] ?: DEFAULT_HOUR
            val m = prefs[keyStudyReminderMinute(uid)] ?: DEFAULT_MINUTE
            formatTime(h, m)
        }

    suspend fun setStudyReminderTime(hour: Int, minute: Int) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyStudyReminderHour(uid)] = hour
            prefs[keyStudyReminderMinute(uid)] = minute
        }
    }

    suspend fun setStudyReminderEnabled(enabled: Boolean) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyStudyReminderEnabled(uid)] = enabled
        }
    }

    suspend fun getStudyReminderHour(): Int {
        return try {
            dataStore.data.first()[keyStudyReminderHour(activeUserId())] ?: DEFAULT_HOUR
        } catch (_: Exception) {
            DEFAULT_HOUR
        }
    }

    suspend fun getStudyReminderMinute(): Int {
        return try {
            dataStore.data.first()[keyStudyReminderMinute(activeUserId())] ?: DEFAULT_MINUTE
        } catch (_: Exception) {
            DEFAULT_MINUTE
        }
    }

    suspend fun isStudyReminderEnabled(): Boolean {
        return try {
            dataStore.data.first()[keyStudyReminderEnabled(activeUserId())] ?: true
        } catch (_: Exception) {
            true
        }
    }

    suspend fun getFormattedStudyTime(): String {
        return formatTime(getStudyReminderHour(), getStudyReminderMinute())
    }

    // --- AI Chat Formatting & Nickname Memory Preferences (Scoped per UserId) ---

    val preferredNameFlow: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyChatPreferredName(activeUserId())]?.trim().orEmpty() }

    val chatPreferredNameFlow: Flow<String> = preferredNameFlow

    val includeFormulasFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyIncludeFormulas(activeUserId())] ?: true }

    val includeExamplesFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyIncludeExamples(activeUserId())] ?: true }

    val useEmojisFlow: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyUseEmojis(activeUserId())] ?: false }

    suspend fun setChatPreferredName(name: String) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyChatPreferredName(uid)] = name.trim()
        }
    }

    suspend fun getChatPreferredName(): String {
        return try {
            val prefs = dataStore.data.first()
            prefs[keyChatPreferredName(activeUserId())]?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun setPreferredName(name: String) {
        setChatPreferredName(name)
    }

    suspend fun getPreferredName(): String {
        return getChatPreferredName()
    }

    suspend fun setIncludeFormulas(include: Boolean) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyIncludeFormulas(uid)] = include
        }
    }

    suspend fun getIncludeFormulas(): Boolean {
        return try {
            dataStore.data.first()[keyIncludeFormulas(activeUserId())] ?: true
        } catch (_: Exception) {
            true
        }
    }

    suspend fun setIncludeExamples(include: Boolean) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyIncludeExamples(uid)] = include
        }
    }

    suspend fun getIncludeExamples(): Boolean {
        return try {
            dataStore.data.first()[keyIncludeExamples(activeUserId())] ?: true
        } catch (_: Exception) {
            true
        }
    }

    suspend fun setUseEmojis(use: Boolean) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            prefs[keyUseEmojis(uid)] = use
        }
    }

    suspend fun getUseEmojis(): Boolean {
        return try {
            dataStore.data.first()[keyUseEmojis(activeUserId())] ?: false
        } catch (_: Exception) {
            false
        }
    }

    // --- Profile Picture Persistence (Scoped per UserId) ---

    val profileImagePathFlow: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[keyProfileImagePath(activeUserId())]?.takeIf { it.isNotBlank() } }

    suspend fun setProfileImagePath(path: String?) {
        val uid = activeUserId()
        dataStore.edit { prefs ->
            val key = keyProfileImagePath(uid)
            if (path.isNullOrBlank()) {
                prefs.remove(key)
            } else {
                prefs[key] = path.trim()
            }
        }
    }

    suspend fun getProfileImagePath(): String? {
        return try {
            val prefs = dataStore.data.first()
            prefs[keyProfileImagePath(activeUserId())]?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}

