package io.github.wxmyyds.coldfront.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowseScanControllerTest {
    private val calls = mutableListOf<String>()
    private val controller = BrowseScanController(
        startScan = { calls += "start" },
        stopScan = { calls += "stop" },
    )

    @Test
    fun `refresh re-enables browsing with one start even if the scanner never becomes active`() {
        // Browsing was disarmed by a connection request. An immediate scan failure
        // leaves no active platform scan to suppress a duplicate call.
        controller.reconcile(null)
        controller.reconcile(1L)
        controller.reconcile(1L) // The same request after the readiness update reaches Compose.

        assertEquals(listOf("start"), calls)
    }

    @Test
    fun `refresh while browsing stops and starts exactly once for the new request`() {
        controller.reconcile(0L)
        controller.reconcile(1L)
        controller.reconcile(1L)

        assertEquals(listOf("start", "stop", "start"), calls)
    }

    @Test
    fun `a preempted browse request starts again even if connecting was not observed`() {
        controller.reconcile(0L, preemption = 0L)
        controller.reconcile(0L, preemption = 1L)
        controller.reconcile(0L, preemption = 1L)

        assertEquals(listOf("start", "stop", "start"), calls)
    }

    @Test
    fun `blocked browsing stops once and the same request starts once when eligible again`() {
        controller.reconcile(0L)
        controller.reconcile(null)
        controller.reconcile(null)
        controller.reconcile(0L)
        controller.reconcile(0L)

        assertEquals(listOf("start", "stop", "start"), calls)
    }
}
