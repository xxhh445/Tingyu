package com.lin.xmly.player

import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Calendar
import java.util.GregorianCalendar
import org.junit.Assert.*
import org.junit.Test

class ListeningPolicyTest {
    @Test fun longerBackgroundIntervalOnlyWhileNotFollowingAudio() {
        fun delay(visible: Boolean, following: Boolean) =
            ListeningPolicy.checkpointDelay(visible, following, 20_000, 180_000, 0, 1f)
        assertEquals(10_000L, delay(false, false))
        assertEquals(5_000L, delay(true, false))
        assertEquals(5_000L, delay(false, true))
    }

    @Test fun fastPlaybackStillChecksBeforeOutro() {
        fun delay(position: Long, duration: Long = 120_000) =
            ListeningPolicy.checkpointDelay(false, false, position, duration, 15, 2f)
        assertEquals(2_500L, delay(100_000))
        assertEquals(250L, delay(105_000))
        assertEquals(10_000L, delay(5_000))
        assertEquals(5_000L, delay(5_000, 0))
    }

    @Test fun rewindOnlyForLongPauses() {
        assertNull(ListeningPolicy.rewindTarget(90_000, 59_999, 0))
        assertEquals(85_000L, ListeningPolicy.rewindTarget(90_000, 60_000, 0))
        assertEquals(80_000L, ListeningPolicy.rewindTarget(90_000, 600_000, 0))
        assertEquals(75_000L, ListeningPolicy.rewindTarget(90_000, 3_600_000, 0))
    }

    @Test fun rewindRespectsIntroWithoutMovingForward() {
        assertNull(ListeningPolicy.rewindTarget(8_000, 600_000, 12_000))
        assertEquals(12_000L, ListeningPolicy.rewindTarget(13_000, 600_000, 12_000))
        assertEquals(0L, ListeningPolicy.rewindTarget(3_000, 60_000, 0))
    }

    @Test fun clockAdvancesAcrossYearAndPreservesInput() {
        val now = GregorianCalendar(2026, Calendar.DECEMBER, 31, 23, 59, 52)
        val then = GregorianCalendar(2027, Calendar.JANUARY, 1, 0, 15, 0)
        assertEquals(then.timeInMillis, ListeningPolicy.nextClockTime(now, 0, 15))
        assertEquals(31, now.get(Calendar.DAY_OF_MONTH))
    }

    @Test fun clockUsesTodayWhenPossible() {
        val now = GregorianCalendar(2026, Calendar.MAY, 8, 9, 12, 35)
        assertEquals(now.timeInMillis + 25_000, ListeningPolicy.nextClockTime(now, 9, 13))
        assertEquals(now.timeInMillis + 86_365_000, ListeningPolicy.nextClockTime(now, 9, 12))
    }

    @Test fun fallbackSpeedDoesNotMixAlbums() {
        assertEquals("speed", ListeningPolicy.speedKey(0))
        assertEquals("speed", ListeningPolicy.speedKey(-1))
        assertNotEquals(ListeningPolicy.speedKey(10), ListeningPolicy.speedKey(11))
        assertNotEquals(ListeningPolicy.speedKey(10), ListeningPolicy.speedKey(0))
    }

    @Test fun distinguishTemporaryAndPermanentErrors() {
        assertTrue(ListeningPolicy.isNetworkFailure(Exception("network", UnknownHostException())))
        assertTrue(ListeningPolicy.isNetworkFailure(SocketTimeoutException()))
        assertFalse(ListeningPolicy.isNetworkFailure(IllegalStateException("需要登录")))
        assertTrue(ListeningPolicy.temporaryStatus(503))
        for (code in listOf(null, 401, 403, 404, 410, 429)) assertFalse(ListeningPolicy.temporaryStatus(code))
    }

    @Test fun backoffAndOfflineRetriesAreBounded() {
        assertEquals(listOf(2000L, 5000L, 10000L, null), (0..3).map(ListeningPolicy::retryDelay))
        assertNull(ListeningPolicy.streamDelay(3, false))
        assertEquals(10_000L, ListeningPolicy.streamDelay(3, true))
        assertNull(ListeningPolicy.streamDelay(13, true))
    }
}
