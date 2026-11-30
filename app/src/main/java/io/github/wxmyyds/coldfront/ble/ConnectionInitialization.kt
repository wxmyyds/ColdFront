package io.github.wxmyyds.coldfront.ble

/** CCCD setup holds the transport lane until callback or teardown, including slow replies. */
internal const val SUBSCRIPTION_TIMEOUT_MS = 10000L

/**
 * One finite setup sequence. Each operation owns its deadline in GattOperationQueue; elapsed time
 * spent completing earlier operations must not cancel a later accepted operation.
 * A callback timeout may invalidate the session, in which case no subsequent work is started.
 */
internal suspend fun <T> initializeConnection(
    subscriptions: List<T>,
    configuration: List<T>,
    isCurrent: () -> Boolean,
    subscribe: suspend (T) -> Boolean,
    read: suspend (T) -> Boolean,
    onSubscriptionUnavailable: (T) -> Unit,
    onConfigurationUnavailable: (T) -> Unit,
): Boolean {
    for (target in subscriptions) {
        if (!isCurrent()) return false
        val success = subscribe(target)
        if (!isCurrent()) return false
        if (!success) onSubscriptionUnavailable(target)
    }
    for (target in configuration) {
        if (!isCurrent()) return false
        val success = read(target)
        if (!isCurrent()) return false
        if (!success) onConfigurationUnavailable(target)
    }
    return isCurrent()
}
