package com.chapterchain.app.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.chapterchain.app.domain.DelayRange
import com.chapterchain.app.domain.RunSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

data class AppSettings(
    val run: RunSettings = RunSettings(),
    val fullAutoRun: Boolean = false,
    val reminderEnabled: Boolean = true,
    /** Set when a run stops on error; cleared by Resume. */
    val autoSchedulePaused: Boolean = false,
    val lastFullCycleCompletedAt: Long? = null,
    val setupPromptSeen: Boolean = false,
    /** WebView profiles of deleted accounts that could not be removed while loaded. */
    val pendingProfileDeletions: Set<String> = emptySet(),
)

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.settingsStore

    private object Keys {
        val intraMin = intPreferencesKey("intra_min_s")
        val intraMax = intPreferencesKey("intra_max_s")
        val interMin = intPreferencesKey("inter_min_s")
        val interMax = intPreferencesKey("inter_max_s")
        val checkIn = intPreferencesKey("checkin_pause_s")
        val timeout = intPreferencesKey("hydration_timeout_s")
        val settle = intPreferencesKey("settle_s")
        val minWords = intPreferencesKey("min_chapter_words")
        val relogin = intPreferencesKey("relogin_days")
        val fullAutoRun = booleanPreferencesKey("full_auto_run")
        val reminder = booleanPreferencesKey("reminder_enabled")
        val paused = booleanPreferencesKey("auto_paused")
        val lastCycle = longPreferencesKey("last_full_cycle_at")
        val setupSeen = booleanPreferencesKey("setup_prompt_seen")
        val pendingProfiles = stringSetPreferencesKey("pending_profile_deletions")
    }

    val settings: Flow<AppSettings> = store.data
        .catch { e -> if (e is IOException) emit(emptyPreferences()) else throw e }
        .map { it.toSettings() }

    suspend fun current(): AppSettings = settings.first()

    private fun Preferences.toSettings(): AppSettings {
        val d = RunSettings()
        val run = RunSettings(
            intraDelay = DelayRange(
                this[Keys.intraMin] ?: d.intraDelay.minSeconds,
                this[Keys.intraMax] ?: d.intraDelay.maxSeconds,
            ),
            interDelay = DelayRange(
                this[Keys.interMin] ?: d.interDelay.minSeconds,
                this[Keys.interMax] ?: d.interDelay.maxSeconds,
            ),
            checkInPauseSeconds = this[Keys.checkIn] ?: d.checkInPauseSeconds,
            hydrationTimeoutSeconds = this[Keys.timeout] ?: d.hydrationTimeoutSeconds,
            settleDelaySeconds = this[Keys.settle] ?: d.settleDelaySeconds,
            minChapterWords = this[Keys.minWords] ?: d.minChapterWords,
            reloginIntervalDays = this[Keys.relogin] ?: d.reloginIntervalDays,
        ).sanitized()
        return AppSettings(
            run = run,
            fullAutoRun = this[Keys.fullAutoRun] ?: false,
            reminderEnabled = this[Keys.reminder] ?: true,
            autoSchedulePaused = this[Keys.paused] ?: false,
            lastFullCycleCompletedAt = this[Keys.lastCycle],
            setupPromptSeen = this[Keys.setupSeen] ?: false,
            pendingProfileDeletions = this[Keys.pendingProfiles] ?: emptySet(),
        )
    }

    private fun MutablePreferences.putRun(value: RunSettings) {
        val run = value.sanitized()
        this[Keys.intraMin] = run.intraDelay.minSeconds
        this[Keys.intraMax] = run.intraDelay.maxSeconds
        this[Keys.interMin] = run.interDelay.minSeconds
        this[Keys.interMax] = run.interDelay.maxSeconds
        this[Keys.checkIn] = run.checkInPauseSeconds
        this[Keys.timeout] = run.hydrationTimeoutSeconds
        this[Keys.settle] = run.settleDelaySeconds
        this[Keys.minWords] = run.minChapterWords
        this[Keys.relogin] = run.reloginIntervalDays
    }

    suspend fun setRunSettings(value: RunSettings) {
        store.edit { it.putRun(value) }
    }

    suspend fun setFullAutoRun(value: Boolean) {
        store.edit { it[Keys.fullAutoRun] = value }
    }

    suspend fun setReminderEnabled(value: Boolean) {
        store.edit { it[Keys.reminder] = value }
    }

    suspend fun setAutoSchedulePaused(value: Boolean) {
        store.edit { it[Keys.paused] = value }
    }

    suspend fun setLastFullCycleCompletedAt(value: Long) {
        store.edit { it[Keys.lastCycle] = value }
    }

    suspend fun setSetupPromptSeen() {
        store.edit { it[Keys.setupSeen] = true }
    }

    suspend fun addPendingProfileDeletion(profileName: String) {
        store.edit { it[Keys.pendingProfiles] = (it[Keys.pendingProfiles] ?: emptySet()) + profileName }
    }

    suspend fun removePendingProfileDeletion(profileName: String) {
        store.edit { it[Keys.pendingProfiles] = (it[Keys.pendingProfiles] ?: emptySet()) - profileName }
    }
}
