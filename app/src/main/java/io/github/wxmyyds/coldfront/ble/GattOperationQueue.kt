package io.github.wxmyyds.coldfront.ble

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Main-confined GATT queue. Owners and targets are matched by identity, not UUID or equality.
 * An accepted operation owns its lane until its callback or session teardown. By default, a
 * timeout poisons the session because retrying could consume the old callback. Telemetry can opt
 * out of poisoning; each timed-out owner/target/kind tuple then keeps a tombstone. The tombstone
 * remains permanent until teardown by default. With `quarantineOnTimeout = false`, only consuming
 * the old callback clears it, without applying that callback's value. [onOwnerTimeoutChanged]
 * reports when an owner gains its first tombstone or loses its last one.
 */
internal class GattOperationQueue(
    private val onTimeout: (owner: Any) -> Unit,
    // Retry once after an explicit platform rejection or failed callback. Acceptance still requires its callback.
    private val retryDelayMs: Long = 120,
    private val onOwnerTimeoutChanged: (owner: Any, hasTimedOut: Boolean) -> Unit = { _, _ -> },
    private val onDiagnostic: (owner: Any, target: Any, kind: Kind, message: String) -> Unit = { _, _, _, _ -> },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    enum class Kind { READ, WRITE, DESCRIPTOR, RSSI }

    data class Result(
        val success: Boolean,
        val value: ByteArray = byteArrayOf(),
        val rssi: Int? = null,
        val status: Int? = null,
    )

    private class Pending(val owner: Any, val target: Any, val kind: Kind) {
        val completion = CompletableDeferred<Result>()
    }

    private enum class TimeoutDisposition { DRAINABLE, PERMANENT }

    // Android allows one callback-bearing GATT operation at a time. This mutex is the transport
    // lane; cancellation cannot release work already accepted by the platform. Command mailboxes
    // serialize higher-level transactions.
    private val mutex = Mutex()
    private var pending: Pending? = null
    private val timedOut =
        java.util.IdentityHashMap<Any, java.util.IdentityHashMap<Any, MutableMap<Kind, TimeoutDisposition>>>()
    private val _availabilityChanges = MutableStateFlow(0L)
    val availabilityChanges = _availabilityChanges.asStateFlow()

    /** Check eligibility; the mutex still serializes platform dispatch. */
    fun isAvailable(owner: Any, target: Any, kind: Kind): Boolean =
        timeoutDisposition(owner, target, kind) == null

    fun hasTimedOut(owner: Any): Boolean = timedOut[owner]?.isNotEmpty() == true

    private fun timeoutDisposition(owner: Any, target: Any, kind: Kind): TimeoutDisposition? =
        timedOut[owner]?.get(target)?.get(kind)

    private fun markTimedOut(owner: Any, target: Any, kind: Kind, disposition: TimeoutDisposition) {
        val firstTimeout = !hasTimedOut(owner)
        val targets = timedOut.getOrPut(owner) { java.util.IdentityHashMap() }
        targets.getOrPut(target) { mutableMapOf() }[kind] = disposition
        if (firstTimeout) onOwnerTimeoutChanged(owner, true)
        _availabilityChanges.value++
    }

    private fun removeTimedOut(owner: Any, target: Any, kind: Kind) {
        val targets = timedOut[owner] ?: return
        val kinds = targets[target] ?: return
        kinds.remove(kind)
        if (kinds.isEmpty()) targets.remove(target)
        if (targets.isEmpty()) {
            timedOut.remove(owner)
            onOwnerTimeoutChanged(owner, false)
        }
        _availabilityChanges.value++
    }

    /**
     * Returns false for unsolicited, stale-owner, wrong-kind/target, or timed-out callbacks.
     * A drainable timeout consumes its old callback but still returns false: its value is stale.
     */
    fun complete(
        owner: Any, target: Any, kind: Kind, result: Result,
        beforeResume: () -> Unit = {},
    ): Boolean {
        val disposition = timeoutDisposition(owner, target, kind)
        if (disposition != null) {
            if (disposition == TimeoutDisposition.DRAINABLE) removeTimedOut(owner, target, kind)
            return false
        }
        val operation = pending ?: return false
        if (operation.owner !== owner || operation.target !== target || operation.kind != kind) return false
        clear(operation)
        try {
            beforeResume()
        } finally {
            operation.completion.complete(result)
        }
        return true
    }

    /** Call only after invalidating the owner, before closing its transport. */
    fun abort(owner: Any) {
        if (timedOut.remove(owner) != null) {
            onOwnerTimeoutChanged(owner, false)
            _availabilityChanges.value++
        }
        val operation = pending ?: return
        if (operation.owner !== owner) return
        clear(operation)
        operation.completion.complete(Result(false))
    }

    private fun clear(operation: Pending) {
        if (pending === operation) pending = null
    }

    suspend fun execute(
        owner: Any,
        target: Any,
        kind: Kind,
        timeoutMs: Long,
        isCurrent: () -> Boolean,
        poisonOnTimeout: Boolean = true,
        quarantineOnTimeout: Boolean = true,
        canStart: () -> Boolean = { true },
        start: () -> Boolean,
    ): Result {
        var attempt = 1
        while (true) {
            val result = mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (!isCurrent() || !canStart()) return Result(false)
                val disposition = timeoutDisposition(owner, target, kind)
                if (disposition != null) {
                    if (disposition == TimeoutDisposition.DRAINABLE) {
                        // A stricter caller cannot reuse a lane while its old callback is pending.
                        if (poisonOnTimeout) onTimeout(owner)
                        else if (quarantineOnTimeout) markTimedOut(owner, target, kind, TimeoutDisposition.PERMANENT)
                    }
                    return Result(false)
                }
                val operation = Pending(owner, target, kind)
                check(pending == null)
                pending = operation
                val startedAt = nowMs()
                val accepted = try {
                    start()
                } catch (e: Exception) {
                    onDiagnostic(owner, target, kind, "attempt=$attempt exception=$e")
                    false
                }
                onDiagnostic(owner, target, kind, "attempt=$attempt accepted=$accepted timeoutMs=$timeoutMs")
                if (!accepted) {
                    clear(operation)
                    return@withLock Result(false)
                }
                // Hold the lane even if the caller cancels while Android owes a callback.
                val callback = withContext(NonCancellable) {
                    withTimeoutOrNull(timeoutMs) { operation.completion.await() }
                }
                clear(operation)
                onDiagnostic(owner, target, kind,
                    "attempt=$attempt elapsedMs=${nowMs() - startedAt} " +
                        "success=${callback?.success} status=${callback?.status} timeout=${callback == null}")
                if (callback == null) {
                    // Android callbacks carry no generation. Keep the old callback isolated.
                    if (poisonOnTimeout) onTimeout(owner)
                    else markTimedOut(
                        owner, target, kind,
                        if (quarantineOnTimeout) TimeoutDisposition.PERMANENT else TimeoutDisposition.DRAINABLE,
                    )
                    return Result(false)
                }
                callback
            }
            if (!isCurrent()) return Result(false)
            if (result.success || attempt == 2) return result
            // After an explicit failure, other operations can dispatch during the retry delay.
            delay(retryDelayMs)
            attempt++
        }
    }
}
