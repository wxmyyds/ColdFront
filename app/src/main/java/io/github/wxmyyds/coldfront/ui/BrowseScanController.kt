package io.github.wxmyyds.coldfront.ui

/** Applies each eligible browse request once, even if the platform scan fails immediately. */
internal class BrowseScanController(
    private val startScan: () -> Unit,
    private val stopScan: () -> Unit,
) {
    private var appliedRequest: Long? = null

    fun reconcile(request: Long?) {
        val previous = appliedRequest
        if (previous == request) return
        appliedRequest = request
        if (previous != null) stopScan()
        if (request != null) startScan()
    }
}
