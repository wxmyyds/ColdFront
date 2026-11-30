package io.github.wxmyyds.coldfront.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionInitializationTest {
    @Test
    fun `subscription callback after former deadline still owns lane and completes setup`() = runTest {
        val owner = Any()
        val target = Any()
        val next = Any()
        val starts = mutableListOf<Any>()
        var current = true
        val queue = GattOperationQueue(onTimeout = { current = false })
        val setup = async {
            initializeConnection(
                subscriptions = listOf(target, next), configuration = emptyList(),
                isCurrent = { current },
                subscribe = {
                    queue.execute(owner, it, GattOperationQueue.Kind.DESCRIPTOR, SUBSCRIPTION_TIMEOUT_MS, { current }) {
                        starts += it
                        true
                    }.success
                },
                read = { error("No configuration reads") },
                onSubscriptionUnavailable = { error("Unexpected rejection") },
                onConfigurationUnavailable = { error("No configuration reads") },
            )
        }
        runCurrent()
        advanceTimeBy(3000)
        runCurrent()
        assertTrue(current)
        assertFalse(setup.isCompleted)
        assertEquals(listOf(target), starts)
        assertTrue(queue.complete(owner, target, GattOperationQueue.Kind.DESCRIPTOR, GattOperationQueue.Result(true)))
        runCurrent()
        assertEquals(listOf(target, next), starts)
        assertTrue(queue.complete(owner, next, GattOperationQueue.Kind.DESCRIPTOR, GattOperationQueue.Result(true)))
        assertTrue(setup.await())
    }

    @Test
    fun `finite initialization exceeding thirty seconds completes within individual budgets`() = runTest {
        val owner = Any()
        val subscriptions = List(10) { Any() }
        val configuration = List(6) { Any() }
        val completed = mutableListOf<Any>()
        val queue = GattOperationQueue(onTimeout = { error("Unexpected timeout") })
        suspend fun operate(target: Any, kind: GattOperationQueue.Kind, latency: Long, timeout: Long): Boolean {
            backgroundScope.launch {
                delay(latency)
                queue.complete(owner, target, kind, GattOperationQueue.Result(true))
            }
            val result = queue.execute(owner, target, kind, timeout, { true }) { true }
            if (result.success) completed += target
            return result.success
        }
        val setup = async {
            initializeConnection(
                subscriptions, configuration, isCurrent = { true },
                subscribe = { operate(it, GattOperationQueue.Kind.DESCRIPTOR, 3100, SUBSCRIPTION_TIMEOUT_MS) },
                read = { operate(it, GattOperationQueue.Kind.READ, 500, 2500) },
                onSubscriptionUnavailable = { error("Unexpected rejection") },
                onConfigurationUnavailable = { error("Unexpected read failure") },
            )
        }
        advanceTimeBy(34001)
        runCurrent()
        assertTrue(setup.await())
        assertEquals(subscriptions + configuration, completed)
    }

    @Test
    fun `missing subscription callback closes session without starting another operation`() = runTest {
        val owner = Any()
        val target = Any()
        var current = true
        var starts = 0
        val queue = GattOperationQueue(onTimeout = { current = false })
        val setup = async {
            initializeConnection(
                subscriptions = listOf(target, Any()), configuration = listOf(Any()),
                isCurrent = { current },
                subscribe = {
                    queue.execute(owner, it, GattOperationQueue.Kind.DESCRIPTOR, SUBSCRIPTION_TIMEOUT_MS, { current }) {
                        starts++
                        true
                    }.success
                },
                read = { error("Timed out session must not read") },
                onSubscriptionUnavailable = { error("Timeout must invalidate session") },
                onConfigurationUnavailable = { error("No read should start") },
            )
        }
        advanceUntilIdle()
        assertFalse(setup.await())
        assertFalse(current)
        assertEquals(1, starts)
        assertFalse(queue.complete(owner, target, GattOperationQueue.Kind.DESCRIPTOR, GattOperationQueue.Result(true)))
    }

    @Test
    fun `explicit subscription rejection keeps configuration reads in the same sequence`() = runTest {
        val steps = mutableListOf<String>()
        val initialized = initializeConnection(
            subscriptions = listOf("temperature"), configuration = listOf("fan"),
            isCurrent = { true },
            subscribe = { steps += "subscribe:$it"; false },
            read = { steps += "read:$it"; true },
            onSubscriptionUnavailable = { steps += "rejected:$it" },
            onConfigurationUnavailable = { error("Unexpected read failure") },
        )
        assertTrue(initialized)
        assertEquals(listOf("subscribe:temperature", "rejected:temperature", "read:fan"), steps)
    }
}
