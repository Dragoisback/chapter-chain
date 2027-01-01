package com.chapterchain.app.webview

import android.annotation.SuppressLint
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import com.chapterchain.app.data.settings.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * One persistent WebView profile per account, each with its own cookies and storage.
 * Every ProfileStore call has to happen on the main thread.
 */
@SuppressLint("RequiresFeature")
class ProfileManager(private val settings: SettingsRepository) {

    val isSupported: Boolean
        get() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    fun newProfileName(): String = "acct-" + UUID.randomUUID().toString().replace("-", "")

    /** Removes every cookie and all site storage for one account, leaving the others untouched. */
    suspend fun wipe(profileName: String) = withContext(Dispatchers.Main) {
        check(isSupported) { "Multi-profile WebView is not available" }
        wipe(ProfileStore.getInstance().getOrCreateProfile(profileName))
    }

    /** Deletes a removed account's profile. A profile already loaded can only go at the next start. */
    suspend fun delete(profileName: String) {
        if (!isSupported) {
            settings.addPendingProfileDeletion(profileName)
            return
        }
        val deleted = withContext(Dispatchers.Main) {
            val store = ProfileStore.getInstance()
            try {
                store.deleteProfile(profileName)
                true
            } catch (e: IllegalStateException) {
                // In use during this process: empty it now so no session outlives the account.
                store.getProfile(profileName)?.let { wipe(it) }
                false
            }
        }
        if (!deleted) settings.addPendingProfileDeletion(profileName)
    }

    /** Call at app start, before any profile has been loaded. */
    suspend fun purgePending() {
        if (!isSupported) return
        for (name in settings.current().pendingProfileDeletions) {
            val gone = withContext(Dispatchers.Main) {
                try {
                    ProfileStore.getInstance().deleteProfile(name)
                    true
                } catch (e: IllegalStateException) {
                    false
                }
            }
            if (gone) settings.removePendingProfileDeletion(name)
        }
    }

    private suspend fun wipe(profile: Profile) {
        val done = CompletableDeferred<Unit>()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(profile.webStorage, Runnable { done.complete(Unit) })
        } else {
            profile.webStorage.deleteAllData()
            profile.cookieManager.removeAllCookies { done.complete(Unit) }
        }
        withTimeoutOrNull(WIPE_TIMEOUT_MILLIS) { done.await() }
        profile.cookieManager.flush()
    }

    private companion object {
        const val WIPE_TIMEOUT_MILLIS = 15_000L
    }
}
