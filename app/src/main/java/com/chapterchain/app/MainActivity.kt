package com.chapterchain.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.chapterchain.app.runner.RunCommand
import com.chapterchain.app.ui.AppRoot
import com.chapterchain.app.ui.ChapterChainTheme
import com.chapterchain.app.ui.startRun
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** Set when a notification asks for a particular screen. */
    private val requestedError = MutableStateFlow<Long?>(null)

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ChapterChainApp).container
        if (savedInstanceState == null) {
            handle(intent)
            askForNotifications()
        }
        setContent {
            ChapterChainTheme {
                AppRoot(container, requestedError)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        val logId = intent.getLongExtra(EXTRA_ERROR_LOG_ID, -1L)
        if (logId >= 0) requestedError.value = logId
        if (intent.getBooleanExtra(EXTRA_RUN_DUE, false)) startRun(RunCommand.Auto)
        intent.removeExtra(EXTRA_ERROR_LOG_ID)
        intent.removeExtra(EXTRA_RUN_DUE)
    }

    private fun askForNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        const val EXTRA_ERROR_LOG_ID = "errorLogId"
        const val EXTRA_RUN_DUE = "runDue"
    }
}
