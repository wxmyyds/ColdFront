package io.github.wxmyyds.coldfront.ui

import io.github.wxmyyds.coldfront.data.normalizeMacAddress
import io.github.wxmyyds.coldfront.domain.CoolerLiveState
import io.github.wxmyyds.coldfront.domain.CoolerProfile
import io.github.wxmyyds.coldfront.util.CommandMailbox
import kotlinx.coroutines.CoroutineScope

/**
 * A single mailbox serializes connection bookkeeping and deletion suppression. A DataStore
 * transaction cannot order the in-memory session check against a deletion that is still in progress.
 */
internal class ProfileMutationCoordinator(
    scope: CoroutineScope,
    private val record: suspend (CoolerLiveState) -> Unit,
    private val delete: suspend (String) -> CoolerProfile?,
) {
    data class Deletion(val profile: CoolerProfile?, val state: CoolerLiveState)

    private class PendingRecord(val state: CoolerLiveState)

    private val mailbox = CommandMailbox(scope)
    private val pendingRecords = mutableSetOf<PendingRecord>()
    // Only the mailbox consumer reads or updates suppression.
    private val ignoredSessions = mutableSetOf<Long>()

    suspend fun recordConnection(state: CoolerLiveState) {
        val pending = PendingRecord(state)
        synchronized(pendingRecords) { pendingRecords.add(pending) }
        try {
            mailbox.execute {
                if (state.connectionSessionId !in ignoredSessions) record(state)
            }
        } finally {
            synchronized(pendingRecords) { pendingRecords.remove(pending) }
        }
    }

    suspend fun deleteProfile(id: String, currentState: () -> CoolerLiveState): Deletion = mailbox.execute {
        // Take this snapshot after earlier mailbox commands finish. A replacement session may have
        // appeared while deletion waited in the queue; keep the snapshot across the suspended transaction.
        val stateAtStart = currentState()
        val removed = delete(id)
        val state = currentState()
        val removedAddress = normalizeMacAddress(removed?.macAddress)
        if (removedAddress != null) {
            fun suppress(candidate: CoolerLiveState) {
                if (removedAddress == normalizeMacAddress(candidate.deviceAddress)) {
                    ignoredSessions.add(candidate.connectionSessionId)
                }
            }

            suppress(stateAtStart)
            suppress(state)
            // A record admitted while the transaction was suspended can be the only trace of
            // an intermediate session. Capture those requests before the mailbox advances.
            synchronized(pendingRecords) { pendingRecords.forEach { suppress(it.state) } }
        }
        Deletion(removed, state)
    }

    fun close() = mailbox.close()
}
