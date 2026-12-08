package io.github.wxmyyds.coldfront.ui

/** Keep the source in place and swap the destination into the adjacent slot. */
internal data class TabSlide(val from: Int, val to: Int) {
    val destinationSlot = from + (to - from).coerceIn(-1, 1)

    fun order(pageCount: Int): List<Int> = List(pageCount) { slot ->
        when (slot) {
            destinationSlot -> to
            to -> destinationSlot
            else -> slot
        }
    }
}
