package com.chapterchain.app.ui.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chapterchain.app.AppContainer
import com.chapterchain.app.data.db.ErrorLogEntity
import com.chapterchain.app.data.db.RunQueueItemEntity
import com.chapterchain.app.data.settings.AppSettings
import com.chapterchain.app.domain.Account
import com.chapterchain.app.domain.BatchStatus
import com.chapterchain.app.domain.Novel
import com.chapterchain.app.domain.QueueStatus
import com.chapterchain.app.runner.LiveRun
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AccountSection(val account: Account, val novels: List<Novel>)

/** A run that stopped before finishing. */
data class PausedRun(
    val status: BatchStatus,
    val finished: Int,
    val total: Int,
    val accountId: Long?,
    val novelId: Long?,
    val error: ErrorLogEntity?,
)

data class DashboardState(
    val loading: Boolean = true,
    val sections: List<AccountSection> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val live: LiveRun? = null,
    val paused: PausedRun? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModel(private val container: AppContainer) : ViewModel() {
    private val database = container.database

    val multiProfileSupported: Boolean = container.profiles.isSupported

    private val unfinished: Flow<PausedRun?> = database.batchDao().observeUnfinished().flatMapLatest { batch ->
        if (batch == null) {
            flowOf(null)
        } else {
            val error = batch.errorLogId?.let { database.logDao().observeError(it) } ?: flowOf(null)
            combine(database.batchDao().observeUnfinishedItems(), error) { items, log ->
                summarize(batch.status, items.filter { it.batchId == batch.id }, log)
            }
        }
    }

    val state: StateFlow<DashboardState> = combine(
        container.accounts.observe(),
        container.novels.observe(),
        container.settings.settings,
        container.coordinator.live,
        unfinished,
    ) { accounts, novels, settings, live, paused ->
        val byAccount = novels.groupBy { it.accountId }
        DashboardState(
            loading = false,
            sections = accounts.map { AccountSection(it, byAccount[it.id].orEmpty()) },
            settings = settings,
            live = live,
            paused = paused,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardState())

    private fun summarize(status: BatchStatus, items: List<RunQueueItemEntity>, error: ErrorLogEntity?): PausedRun {
        val current = items.firstOrNull { it.status == QueueStatus.FAILED }
            ?: items.firstOrNull { !it.status.isFinished }
        return PausedRun(
            status = status,
            finished = items.count { it.status.isFinished },
            total = items.size,
            accountId = current?.accountId,
            novelId = current?.novelId,
            error = error,
        )
    }

    fun pause() = container.coordinator.requestPause()

    fun discard(thenStart: () -> Unit) {
        viewModelScope.launch {
            if (container.coordinator.discard()) thenStart()
        }
    }

    fun setNovelEnabled(id: Long, enabled: Boolean) {
        viewModelScope.launch { container.novels.setEnabled(id, enabled) }
    }

    fun deleteNovel(id: Long) {
        viewModelScope.launch { container.novels.delete(id) }
    }
}
