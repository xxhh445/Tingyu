package com.lin.xmly.ui

/** One instance per viewport and typography. Ranges use absolute UTF-16 offsets. */
internal class ReadingPagination {
    private var previous = ""
    private var pages = emptyList<IntRange>()

    fun layout(text: String, stops: List<Int>, fit: (String) -> Int): List<IntRange> {
        val next = ArrayList<IntRange>()
        var start = 0
        // Full reading has a single stop. Keep only pages whose entire measurement
        // window is unchanged, since a line break can depend on the following word.
        if (stops.size == 1 && pages.isNotEmpty()) {
            val limit = minOf(previous.length, text.length)
            var prefix = 0
            while (prefix < limit && previous[prefix] == text[prefix]) prefix++
            for (page in pages) {
                if (page.first + MAX_SAMPLE > prefix) break
                next.add(page)
                start = page.last + 1
            }
        }
        for (stop in stops) {
            while (start < stop) {
                if (text[start] == '\n') {
                    start++
                    continue
                }
                // Measure a phone-sized sample first. Expand for small fonts or tablets.
                val limit = minOf(stop - start, MAX_SAMPLE)
                var length = minOf(limit, 256)
                var used: Int
                while (true) {
                    val cut = start + length
                    if (cut < stop && text[cut - 1].isHighSurrogate() && length < limit) length++
                    used = fit(text.substring(start, start + length)).coerceIn(1, length)
                    if (length == limit || used < length) break
                    length = minOf(limit, length * 2)
                }
                next.add(start until start + used)
                start += used
            }
        }
        previous = text
        pages = if (stops.size == 1) next else emptyList()
        return next
    }

    private companion object {
        const val MAX_SAMPLE = 1200
    }
}
