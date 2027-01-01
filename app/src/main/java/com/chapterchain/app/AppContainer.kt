package com.chapterchain.app

import android.content.Context
import android.os.Build
import androidx.webkit.WebViewCompat
import com.chapterchain.app.data.AccountRepository
import com.chapterchain.app.data.NovelRepository
import com.chapterchain.app.data.backup.BackupManager
import com.chapterchain.app.data.db.AppDatabase
import com.chapterchain.app.data.settings.SettingsRepository
import com.chapterchain.app.domain.DeviceDetails
import com.chapterchain.app.runner.RoomRunStore
import com.chapterchain.app.runner.RunCoordinator
import com.chapterchain.app.scheduler.AutoRunScheduler
import com.chapterchain.app.security.CredentialCipher
import com.chapterchain.app.service.Notifications
import com.chapterchain.app.webview.HiddenWebViewHost
import com.chapterchain.app.webview.ProfileManager
import com.chapterchain.app.webview.WuxiaSessionFactory

/** Hand-wired dependencies: one instance of each for the life of the process. */
class AppContainer(private val context: Context) {
    val database by lazy { AppDatabase.create(context) }
    val settings by lazy { SettingsRepository(context) }
    private val cipher by lazy { CredentialCipher() }
    val profiles by lazy { ProfileManager(settings) }
    val accounts by lazy { AccountRepository(database, cipher, profiles) }
    val novels by lazy { NovelRepository(database) }
    val backups by lazy { BackupManager(database, settings, profiles) }
    val notifications by lazy { Notifications(context) }
    val scheduler by lazy { AutoRunScheduler(context) }

    val probeSource: String by lazy {
        context.assets.open("js/probe.js").bufferedReader().use { it.readText() }
    }

    val coordinator by lazy {
        RunCoordinator(
            database = database,
            store = RoomRunStore(database, cipher, ::deviceDetails),
            sessions = WuxiaSessionFactory(HiddenWebViewHost(context), profiles) { probeSource },
            settings = settings,
            profiles = profiles,
            scheduler = scheduler,
        )
    }

    private fun deviceDetails() = DeviceDetails(
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        device = "${Build.MANUFACTURER} ${Build.MODEL}",
        androidVersion = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        webViewVersion = WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "unknown",
    )
}
