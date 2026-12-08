package io.github.wxmyyds.coldfront.ui

/** Applies each eligible browse request once, even if the platform scan fails immediately. */
internal class BrowseScanController(
    private val startScan: () -> Unit,
    private val stopScan: () -> Unit,
) {
    private data class Request(val revision: Long, val preemption: Long)

    private var appliedRequest: Request? = null

    fun reconcile(revision: Long?, preemption: Long = 0) {
        val request = revision?.let { Request(it, preemption) }
        val previous = appliedRequest
        if (previous == request) return
        appliedRequest = request
        if (previous != null) stopScan()
        if (request != null) startScan()
    }
}
