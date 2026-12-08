package io.github.wxmyyds.coldfront.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TabSlideTest {
    @Test
    fun `first to last and back move by a single slot with no intervening tab`() {
        val forward = TabSlide(from = 0, to = 3)
        assertEquals(1, forward.destinationSlot)
        assertEquals(listOf(0, 3, 2, 1), forward.order(4))

        val backward = TabSlide(from = 3, to = 0)
        assertEquals(2, backward.destinationSlot)
        assertEquals(listOf(2, 1, 0, 3), backward.order(4))
    }

    @Test
    fun `all source and target pairs keep stable unique keys and the correct direction`() {
        val tabs = (0..3).toList()
        for (from in tabs) {
            for (to in tabs) {
                val slide = TabSlide(from, to)
                val order = slide.order(tabs.size)
                assertEquals(tabs, order.sorted())
                assertEquals(from, order[from])
                assertEquals(to, order[slide.destinationSlot])
                assertEquals(to.compareTo(from), slide.destinationSlot - from)
                if (slide.destinationSlot == to) assertEquals(tabs, order)
            }
        }
    }
}
