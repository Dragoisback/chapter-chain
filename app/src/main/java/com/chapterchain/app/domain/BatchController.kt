package com.chapterchain.app.domain

sealed interface RunScope {
    data object All : RunScope
    data class SingleAccount(val accountId: Long) : RunScope
    data class SingleNovel(val novelId: Long) : RunScope
}

object RunPlanner {
    /** Builds the queue: accounts in display order, each account's novels together. */
    fun plan(scope: RunScope, accounts: List<Account>, novels: List<Novel>): List<PlannedItem> {
        val ordered = accounts.sortedWith(compareBy({ it.sortOrder }, { it.id }))
        val byAccount = novels.sortedBy { it.id }.groupBy { it.accountId }

        fun items(account: Account, list: List<Novel>) =
            list.map { PlannedItem(account.id, it.id, it.chaptersToUnlockPerRun.coerceAtLeast(1)) }

        return when (scope) {
            RunScope.All -> ordered.filter { it.isEnabled }.flatMap { account ->
                items(account, byAccount[account.id].orEmpty().filter { it.isEnabled })
            }
            is RunScope.SingleAccount -> ordered.filter { it.id == scope.accountId }.flatMap { account ->
                items(account, byAccount[account.id].orEmpty().filter { it.isEnabled })
            }
            // Asking for one novel by name runs it even if it is switched off.
            is RunScope.SingleNovel -> novels.filter { it.id == scope.novelId }.flatMap { novel ->
                ordered.filter { it.id == novel.accountId }.flatMap { items(it, listOf(novel)) }
            }
        }
    }
}

sealed interface StartResult {
    data class Ready(val batchId: Long) : StartResult
    /** An earlier run is unfinished. It must be resumed or discarded first. */
    data class Blocked(val batchId: Long, val status: BatchStatus) : StartResult
    data object NothingToRun : StartResult
}

/** Creates, resumes and discards runs, so that a finished novel is never queued twice by accident. */
class BatchController(private val store: RunStore, private val clock: RunClock) {

    suspend fun start(scope: RunScope, trigger: RunTrigger): StartResult {
        store.unfinishedBatch()?.let { return StartResult.Blocked(it.id, it.status) }
        val items = RunPlanner.plan(scope, store.accounts(), store.novels())
        if (items.isEmpty()) return StartResult.NothingToRun
        return StartResult.Ready(store.createBatch(trigger, clock.now(), items))
    }

    /** Re-opens the unfinished run. Finished items stay finished; counts already made are kept. */
    suspend fun resume(): Long? {
        val batch = store.unfinishedBatch() ?: return null
        store.items(batch.id)
            .filter { it.status == QueueStatus.FAILED || it.status == QueueStatus.IN_PROGRESS }
            .forEach { store.setItemStatus(it.id, QueueStatus.PENDING) }
        store.setBatchStatus(batch.id, BatchStatus.RUNNING)
        return batch.id
    }

    suspend fun discard(): Boolean {
        val batch = store.unfinishedBatch() ?: return false
        store.setBatchStatus(batch.id, BatchStatus.DISCARDED, finishedAt = clock.now())
        return true
    }
}
