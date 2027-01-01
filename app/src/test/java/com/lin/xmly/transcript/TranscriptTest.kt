package com.lin.xmly.transcript

import java.nio.ShortBuffer
import org.junit.Assert.*
import org.junit.Test

class TranscriptTest {
    @Test fun conversionMatchesWeightedReferenceAcrossVariableCodecBuffers() {
        val random = java.util.Random(315)
        for (rate in listOf(8000, 16000, 22050, 32000, 44100, 48000)) {
            for (channels in listOf(1, 2, 6)) {
                val converter = Mono16k(rate, channels)
                var remaining = rate
                var sum = 0L
                repeat(30) {
                    val samples = ShortArray((1 + random.nextInt(800)) * channels) { random.nextInt().toShort() }
                    val expected = mutableListOf<Short>()
                    for (i in samples.indices step channels) {
                        var mixed = 0
                        repeat(channels) { mixed += samples[i + it] }
                        var weight = 16000
                        while (weight > 0) {
                            val used = minOf(weight, remaining)
                            sum += used.toLong() * mixed
                            weight -= used
                            remaining -= used
                            if (remaining == 0) {
                                expected.add((sum / rate / channels).toShort())
                                remaining = rate
                                sum = 0
                            }
                        }
                    }
                    val count = converter.convertBlock(ShortBuffer.wrap(samples))
                    assertArrayEquals(expected.toShortArray(), converter.output.copyOf(count))
                }
            }
        }
    }

    @Test fun reusesOutputForSmallerFramesAndKeepsOwnedCopiesStable() {
        val converter = Mono16k(16000, 1)
        val original = shortArrayOf(1, 2, 3, 4)
        val saved = converter.convert(ShortBuffer.wrap(original))
        val buffer = converter.output
        assertEquals(2, converter.convertBlock(ShortBuffer.wrap(shortArrayOf(9, 8))))
        assertSame(buffer, converter.output)
        assertArrayEquals(original, saved)
        assertEquals(0, converter.convertBlock(ShortBuffer.allocate(0)))
    }

    @Test fun liveSpeechCanAppendOrFillAnEarlierGapWithoutReorderingTies() {
        val saved = listOf(Paragraph(20, 28, "甲"), Paragraph(50, 60, "乙"))
        assertSame(saved, saved.withPreview(emptyList()))
        for (times in listOf(listOf(0, 10), listOf(60, 70), listOf(20, 32, 40, 50))) {
            val live = times.map { Paragraph(it.toLong(), it + 6L, "新") }
            assertEquals((saved + live).sortedBy { it.start }, saved.withPreview(live))
        }
    }

    @Test fun boundariesAndSilentGaps() {
        val rows = listOf(Paragraph(100, 400, "一"), Paragraph(600, 800, "二"))
        assertEquals(listOf(-1,0,0,-1,-1,1,-1), listOf(0L,100,399,400,599,600,800).map(rows::atPosition))
        assertEquals(-1, emptyList<Paragraph>().atPosition(0))
    }

    @Test fun pausesAndFinalFlush() {
        val rows = mutableListOf<Paragraph>()
        val builder = Paragraphs { rows.add(it) }
        builder.word("听", 0, 150)
        builder.word("屿", 150, 300)
        builder.word("你好", 600, 920)
        builder.word("再见", 1800, 2400)
        builder.flush()
        builder.flush()
        assertEquals(listOf(Paragraph(0, 920, "听屿，你好。"), Paragraph(1800, 2400, "再见。")),
            rows.map { it.copy(cues = emptyList()) })
        assertEquals(1, rows.first().highlighted(0))
        assertEquals(4, rows.first().highlighted(600))
        assertEquals(5, rows.first().highlighted(800))
        assertEquals(rows.first(), Paragraph.decode(rows.first().encode()))
    }

    @Test fun readerSleepsUntilCueAndScalesWallClockDelayAtDoubleSpeed() {
        val rows = listOf(Paragraph(100, 1200, "雨停，天晴。", listOf(
            WordCue(100, 500, 0, 2), WordCue(800, 1200, 3, 5))))
        assertEquals(100L, rows.highlightDelay(0, 1f))
        assertEquals(200L, rows.highlightDelay(100, 1f))
        assertEquals(100L, rows.highlightDelay(100, 2f))
        assertEquals(300L, rows.highlightDelay(500, 1f))
        assertEquals(50L, rows.highlightDelay(795, 1f))
        assertEquals(1000L, rows.highlightDelay(1200, 1f))
    }

    @Test fun readerAvoidsPollingSilenceAndWakesAtNextParagraph() {
        val rows = listOf(Paragraph(0, 800, "听屿"), Paragraph(4200, 5200, "好久不见"))
        assertEquals(400L, rows.highlightDelay(0, 1f))
        assertEquals(1000L, rows.highlightDelay(900, 1f))
        assertEquals(200L, rows.highlightDelay(4000, 1f))
        assertEquals(250L, rows.highlightDelay(4200, 1f))
        assertEquals(1000L, emptyList<Paragraph>().highlightDelay(123, 1f))
    }

    @Test fun unevenCueDurationNeverSchedulesBeforeTheNextCharacter() {
        val row = Paragraph(10, 1010, "一二三")
        assertEquals(344L, row.nextHighlight(10))
        assertEquals(1, row.highlighted(343))
        assertEquals(2, row.highlighted(344))
        assertEquals(677L, row.nextHighlight(344))
        assertEquals(3, row.highlighted(677))
        assertEquals(1010L, row.nextHighlight(677))
    }

    @Test fun previousDraftStillHighlights() {
        val row = Paragraph.decode("100\t500\t听屿文稿")
        assertEquals(listOf(0, 1, 2, 3, 4, 4), listOf(0L, 100, 200, 300, 400, 500).map(row::highlighted))
    }

    @Test fun continuousSpeechProducesShortTimedLines() {
        val rows = mutableListOf<Paragraph>()
        val builder = Paragraphs { rows.add(it) }
        repeat(60) { builder.word("听", it * 200L, (it + 1) * 200L) }
        builder.flush()
        assertEquals(listOf(0L, 5200L, 10400L), rows.map { it.start })
        assertEquals(12000L, rows.last().end)
        assertEquals("听".repeat(60) + "。", rows.joinToString("") { it.text })
        assertEquals(1, rows.atPosition(5200))
        assertEquals(0, rows.atPosition(200))
    }

    @Test fun previewsNeverForceSentenceBreaks() {
        val output = mutableListOf<Paragraph>()
        val builder = Paragraphs { output.add(it) }
        builder.word("他把", 0, 400)
        val partial = builder.preview()
        assertEquals("他把", partial?.text)
        assertTrue(output.isEmpty())
        builder.word("窗户", 820, 1200)
        builder.word("打开", 1250, 1650)
        builder.flush()
        assertEquals("他把窗户打开。", output.single().text)
        assertEquals("他把", partial?.text)
        assertNull(builder.preview())
    }

    @Test fun joinBlockFragmentsKeepsWordSeeksAndHighlights() {
        val first = Paragraph(100, 450, "那天晚。", listOf(WordCue(100, 450, 0, 3)))
        val second = Paragraph(470, 980, "上出门。", listOf(WordCue(470, 560, 0, 1), WordCue(560, 980, 1, 3)))
        val joined = listOf(first, second).joinFragments().single()
        assertEquals("那天晚上出门。", joined.text)
        assertEquals(470L, joined.timeAt(3))
        assertEquals(560L, joined.timeAt(5))
        assertEquals(4, joined.highlighted(470))
        assertEquals(joined, Paragraph.decode(joined.encode()))
        assertEquals(2, listOf(first.copy(text = "几点吗？"), second).joinFragments().size)
        assertEquals(2, listOf(first, second.copy(start = 900)).joinFragments().size)
        assertEquals(100L, first.copy(cues = emptyList()).timeAt(2))
    }

    @Test fun nearbySpeechDoesNotDisplayStaleTextAcrossASeek() {
        val rows = listOf(Paragraph(3000, 3500, "开篇"), Paragraph(25000, 26000, "后来"))
        assertFalse(emptyList<Paragraph>().hasNearbySpeech(100))
        assertTrue(rows.hasNearbySpeech(2300))
        assertTrue(rows.hasNearbySpeech(3100))
        assertTrue(rows.hasNearbySpeech(4100))
        assertFalse(rows.hasNearbySpeech(14000))
        assertTrue(rows.hasNearbySpeech(24500))
        assertFalse(rows.hasNearbySpeech(29000))
    }

    @Test fun stereoAndChunkTiming() {
        val converter = Mono16k(44100, 2)
        val samples = ShortArray(88200) { if (it % 2 == 0) 3000 else -1000 }
        val pcm = samples.asList().chunked(512).flatMap {
            converter.convert(ShortBuffer.wrap(it.toShortArray())).asList()
        }
        assertEquals(16000, pcm.size)
        assertTrue(pcm.all { it.toInt() == 1000 })
    }

    @Test fun lowRateUpsampling() {
        val pcm = Mono16k(8000, 1).convert(ShortBuffer.wrap(shortArrayOf(-20, 10)))
        assertArrayEquals(shortArrayOf(-20, -20, 10, 10), pcm)
    }
}
