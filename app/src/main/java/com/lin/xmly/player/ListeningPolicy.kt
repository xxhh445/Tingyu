package com.lin.xmly.player

import java.util.Calendar

internal object ListeningPolicy {
    fun checkpointDelay(
        foreground: Boolean, reading: Boolean, position: Long, duration: Long,
        outroSeconds: Int, speed: Float,
    ): Long {
        val interval = if (foreground || reading) 5_000L else 10_000L
        if (outroSeconds <= 0) return interval
        if (duration <= 0) return 5_000L
        val threshold = maxOf(duration - outroSeconds * 1000L, duration / 2 + 1)
        val until = ((threshold - position) / speed.coerceAtLeast(0.25f)).toLong()
        return until.coerceIn(250L, interval)
    }

    fun rewindTarget(position: Long, pausedMs: Long, introMs: Long): Long? {
        val back = when {
            pausedMs >= 3_600_000 -> 15_000L
            pausedMs >= 600_000 -> 10_000L
            pausedMs >= 60_000 -> 5_000L
            else -> return null
        }
        return (position - back).coerceAtLeast(introMs.coerceAtLeast(0)).takeIf { it < position }
    }

    fun nextClockTime(now: Calendar, hour: Int, minute: Int): Long {
        require(hour in 0..23 && minute in 0..59)
        val target = now.clone() as Calendar
        target.set(Calendar.HOUR_OF_DAY, hour)
        target.set(Calendar.MINUTE, minute)
        target.set(Calendar.SECOND, 0)
        target.set(Calendar.MILLISECOND, 0)
        if (!target.after(now)) target.add(Calendar.DAY_OF_MONTH, 1)
        return target.timeInMillis
    }

    fun speedKey(albumId: Long) = if (albumId > 0) "album_speed_$albumId" else "speed"

    fun isNetworkFailure(failure: Throwable): Boolean =
        generateSequence(failure) { it.cause }.take(10).any {
            it is java.net.SocketTimeoutException || it is java.net.UnknownHostException ||
                it is java.net.SocketException || it is java.io.EOFException
        }

    fun temporaryStatus(status: Int?) = status == 408 || status in 500..504

    fun streamDelay(attempt: Int, offline: Boolean): Long? =
        retryDelay(attempt) ?: if (offline && attempt in 3..12) 10_000L else null

    fun retryDelay(attempt: Int): Long? = when (attempt) {
        0 -> 2_000L
        1 -> 5_000L
        2 -> 10_000L
        else -> null
    }
}
