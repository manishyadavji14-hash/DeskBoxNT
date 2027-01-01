package io.deskboxnt.phase3

import android.content.Context

internal object Phase3RunFence {
    internal enum class Termination {
        NONE,
        TIMEOUT,
        INTERRUPTED,
    }

    internal class Lease(
        val id: Long,
        val runner: NtCoreRunner,
    ) {
        internal var invalidated = false
        internal var termination = Termination.NONE
        internal var completionClaimed = false
        internal var publisherStarted = false
        internal var reaperStarted = false
        internal val publicationLock = Any()
    }

    private data class CompletionState(
        val publishable: Boolean,
        val termination: Termination,
    )

    private val lock = Any()
    private var nextId = System.currentTimeMillis().coerceAtLeast(1L)
    private var active: Lease? = null

    private const val REAPER_RETRY_MILLIS = 1_000L
    private const val PUBLICATION_RETRY_MILLIS = 500L

    /** A Phase 3 run, or its cleanup, still owns the Windows generation. */
    fun isBusy(): Boolean = synchronized(lock) { active != null }

    fun tryAcquire(context: Context): Lease? = synchronized(lock) {
        if (active != null) return@synchronized null
        Lease(++nextId, NtCoreRunner(context.applicationContext)).also { active = it }
    }

    fun <T> publishIfCurrent(lease: Lease, action: () -> T): T? =
        synchronized(lease.publicationLock) {
            val publishable = synchronized(lock) {
                active === lease && !lease.invalidated
            }
            if (!publishable) return@synchronized null
            action()
        }

    fun <T> updateWhileOwned(lease: Lease, action: () -> T): T? =
        synchronized(lease.publicationLock) {
            val owned = synchronized(lock) { active === lease }
            if (!owned) return@synchronized null
            action()
        }

    fun complete(
        lease: Lease,
        action: (publishable: Boolean, termination: Termination) -> Unit,
    ): Boolean = synchronized(lease.publicationLock) completion@{
        val state = synchronized(lock) {
            if (active !== lease || lease.completionClaimed) return@completion false
            lease.completionClaimed = true
            CompletionState(!lease.invalidated, lease.termination)
        }
        try {
            action(state.publishable, state.termination)
        } catch (_: Exception) {
            val startPublisher = synchronized(lock) {
                if (active !== lease) {
                    false
                } else {
                    lease.completionClaimed = false
                    if (lease.publisherStarted) false else {
                        lease.publisherStarted = true
                        true
                    }
                }
            }
            if (startPublisher) startPublicationRetry(lease, action)
            return@completion false
        }
        synchronized(lock) {
            if (active === lease) active = null
        }
        true
    }

    private fun startPublicationRetry(
        lease: Lease,
        action: (publishable: Boolean, termination: Termination) -> Unit,
    ) {
        Thread({
            while (synchronized(lock) { active === lease }) {
                var published = false
                synchronized(lease.publicationLock) {
                    var state: CompletionState? = null
                    synchronized(lock) {
                        if (active === lease && !lease.completionClaimed) {
                            lease.completionClaimed = true
                            state = CompletionState(!lease.invalidated, lease.termination)
                        }
                    }
                    if (state != null) {
                        try {
                            action(state!!.publishable, state!!.termination)
                            synchronized(lock) {
                                if (active === lease) active = null
                            }
                            published = true
                        } catch (_: Exception) {
                            synchronized(lock) {
                                if (active === lease) lease.completionClaimed = false
                            }
                        }
                    }
                }
                if (published || synchronized(lock) { active !== lease }) return@Thread
                try {
                    Thread.sleep(PUBLICATION_RETRY_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@Thread
                }
            }
        }, "DeskBoxNT-phase3-publisher").apply {
            isDaemon = true
            start()
        }
    }

    fun deferReleaseUntilQuiescent(
        lease: Lease,
        onQuiescent: (Termination) -> Unit,
    ) {
        val startReaper = synchronized(lock) {
            if (active !== lease || lease.reaperStarted) return@synchronized false
            lease.invalidated = true
            lease.reaperStarted = true
            true
        }
        if (!startReaper) return
        Thread({
            while (synchronized(lock) { active === lease }) {
                if (lease.runner.retryCleanup()) {
                    var released = false
                    synchronized(lease.publicationLock) {
                        var termination: Termination? = null
                        synchronized(lock) {
                            if (active === lease && !lease.completionClaimed) {
                                lease.completionClaimed = true
                                termination = lease.termination
                            }
                        }
                        if (termination != null) {
                            try {
                                onQuiescent(termination!!)
                                synchronized(lock) {
                                    if (active === lease) active = null
                                }
                                released = true
                            } catch (_: Exception) {
                                synchronized(lock) {
                                    if (active === lease) lease.completionClaimed = false
                                }
                            }
                        }
                    }
                    if (released || synchronized(lock) { active !== lease }) return@Thread
                }
                try {
                    Thread.sleep(REAPER_RETRY_MILLIS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@Thread
                }
            }
        }, "DeskBoxNT-phase3-reaper").apply {
            isDaemon = true
            start()
        }
    }

    fun invalidate(lease: Lease, termination: Termination): Boolean {
        val shouldCancel = synchronized(lock) {
            if (active !== lease || lease.completionClaimed) return@synchronized false
            lease.invalidated = true
            if (termination == Termination.TIMEOUT || lease.termination == Termination.NONE) {
                lease.termination = termination
            }
            true
        }
        if (shouldCancel) lease.runner.cancel()
        return shouldCancel
    }
}
