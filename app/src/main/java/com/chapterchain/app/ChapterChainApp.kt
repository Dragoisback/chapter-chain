package com.chapterchain.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ChapterChainApp : Application() {
    lateinit var container: AppContainer
        private set

    /** For work that must outlive any one screen. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifications.createChannels()
        scope.launch {
            // Before anything loads a WebView profile, so deleted accounts' data can still be removed.
            container.profiles.purgePending()
            container.coordinator.reschedule()
        }
    }
}
