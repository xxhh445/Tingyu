package com.lin.xmly.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingPaginationTest {
    @Test fun appendingOnlyMeasuresTailAndPreservesEarlierResults() {
        val layout = ReadingPagination()
        val original = "第一章".repeat(2000)
        val before = layout.layout(original, listOf(original.length)) { 100 }
        val extended = original + "后记"
        var calls = 0
        val after = layout.layout(extended, listOf(extended.length)) { calls++; 100 }
        assertEquals(60, before.size)
        assertEquals(61, after.size)
        assertEquals(before, after.dropLast(1))
        assertTrue(calls < 15)
        assertEquals(6000..6001, after.last())
    }

    @Test fun insertingAnEarlierFragmentMatchesFreshPagination() {
        val cache = ReadingPagination()
        val text = "小岛".repeat(1900)
        val changed = text.take(1600) + "。\n\n接着说" + text.drop(1600)
        fun render(layout: ReadingPagination, body: String) =
            layout.layout(body, listOf(body.length)) { sample ->
                sample.indexOf('。').takeIf { it >= 0 }?.plus(1) ?: 55
            }
        render(cache, text)
        assertEquals(render(ReadingPagination(), changed), render(cache, changed))
        assertEquals(render(ReadingPagination(), text), render(cache, text))
        assertEquals(listOf(0..9), render(cache, text.take(10)))
    }

    @Test fun shortFocusGroupsNeverShareAPage() {
        val cache = ReadingPagination()
        assertEquals(listOf(0..2, 3..6, 9..9), cache.layout("一二三四五六七\n\n八", listOf(3, 7, 10)) { it.length })
        assertTrue(cache.layout("", listOf(0)) { it.length }.isEmpty())
    }

    @Test fun expandsSamplesForLargerDisplays() {
        val pages = ReadingPagination().layout("书".repeat(1600), listOf(1600)) { minOf(600, it.length) }
        assertEquals(listOf(0..599, 600..1199, 1200..1599), pages)
    }
}
