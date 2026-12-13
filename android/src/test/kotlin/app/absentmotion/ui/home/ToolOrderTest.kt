package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolOrderTest {
    private fun withKept(kept: List<String>): List<String> = kept + DefaultToolOrder.filterNot { it in kept }

    @Test fun emptyOrBlankRestoresDefaultOrder() {
        assertEquals(DefaultToolOrder, toolOrder(emptyList()))
        assertEquals(DefaultToolOrder, toolOrder(listOf("", "   ")))
    }

    @Test fun importerAppendsToAnOldSavedOrder() {
        val old = listOf("downloader", "enhance", "compress", "gif", "trim", "extract")
        assertEquals(withKept(old), toolOrder(old))
        val custom = listOf("importer", "send", "convert") + old
        assertEquals(withKept(custom), toolOrder(custom))
    }

    @Test fun unknownIdsAreDroppedAndMissingIdsAppendInDefaultOrder() {
        assertEquals(
            withKept(listOf("downloader", "enhance")),
            toolOrder(listOf("unknown", "downloader", "future_tool", "enhance", "")),
        )
    }

    @Test fun duplicateIdsKeepFirstOccurrence() {
        assertEquals(
            withKept(listOf("gif", "trim", "compress")),
            toolOrder(listOf("gif", "trim", "gif", "compress", "trim")),
        )
    }

    @Test fun movedToolOrderSwapsWithinBounds() {
        assertEquals(
            DefaultToolOrder.toMutableList().apply { add(1, removeAt(0)) },
            movedToolOrder(DefaultToolOrder, 0, 1),
        )
        assertEquals(
            DefaultToolOrder.toMutableList().apply { add(0, removeAt(5)) },
            movedToolOrder(DefaultToolOrder, 5, 0),
        )
        assertEquals(DefaultToolOrder, movedToolOrder(DefaultToolOrder, 0, -1))
        assertEquals(DefaultToolOrder, movedToolOrder(DefaultToolOrder, DefaultToolOrder.lastIndex, DefaultToolOrder.size))
        assertEquals(DefaultToolOrder, movedToolOrder(DefaultToolOrder, 2, 2))
    }
}
