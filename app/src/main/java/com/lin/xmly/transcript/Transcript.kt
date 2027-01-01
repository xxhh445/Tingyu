package com.lin.xmly.transcript

data class WordCue(val from: Long, val to: Long, val offset: Int, val limit: Int)

/** Both inputs are ordered. Seeking can fill a gap ahead of already saved speech. */
internal fun List<Paragraph>.withPreview(live: List<Paragraph>): List<Paragraph> = when {
    live.isEmpty() -> this
    isEmpty() -> live
    last().start <= live.first().start -> this + live
    live.last().start < first().start -> live + this
    else -> buildList(size + live.size) {
        var i = 0
        for (row in live) {
            while (i < this@withPreview.size && this@withPreview[i].start <= row.start) {
                add(this@withPreview[i++])
            }
            add(row)
        }
        while (i < this@withPreview.size) add(this@withPreview[i++])
    }
}

data class Paragraph(val start: Long, val end: Long, val text: String, val cues: List<WordCue> = emptyList()) {
    fun highlighted(ms: Long): Int {
        if (ms < start) return 0
        if (ms >= end) return text.length
        val cue = cues.firstOrNull { ms < it.to }
        val offset = cue?.offset ?: 0
        val limit = cue?.limit ?: text.length
        val from = cue?.from ?: start
        val to = cue?.to ?: end
        if (ms < from) return offset
        return (offset + 1 + (ms - from) * (limit - offset) / (to - from).coerceAtLeast(1))
            .toInt().coerceIn(0, text.length)
    }

    // Wake at the next visible change, even for legacy text without word timings.
    internal fun nextHighlight(ms: Long): Long {
        if (ms < start) return start
        if (ms >= end) return Long.MAX_VALUE
        val cue = cues.firstOrNull { ms < it.to }
        val from = cue?.from ?: start
        val to = cue?.to ?: end
        if (ms < from) return from
        val width = ((cue?.limit ?: text.length) - (cue?.offset ?: 0)).coerceAtLeast(1)
        val duration = (to - from).coerceAtLeast(1)
        val next = 1 + (ms - from) * width / duration
        return from + (next * duration + width - 1) / width
    }

    // Punctuation and spaces belong to the preceding spoken word.
    fun timeAt(offset: Int): Long = cues.lastOrNull { it.offset <= offset }?.from ?: start

    fun encode() = "$start\t$end\t$text\t" + cues.joinToString(";") {
        "${it.from},${it.to},${it.offset},${it.limit}"
    }

    companion object {
        fun decode(line: String): Paragraph {
            val fields = line.split('\t', limit = 4)
            val cues = fields.getOrNull(3).orEmpty().split(';').filter { it.isNotEmpty() }.map {
                val (a, b, c, d) = it.split(',')
                WordCue(a.toLong(), b.toLong(), c.toInt(), d.toInt())
            }
            return Paragraph(fields[0].toLong(), fields[1].toLong(), fields[2], cues)
        }
    }
}

fun List<Paragraph>.atPosition(ms: Long): Int {
    val match = binarySearchBy(ms) { it.start }
    val index = if (match >= 0) match else -match - 2
    return if (index >= 0 && ms < this[index].end) index else -1
}

internal fun List<Paragraph>.highlightDelay(position: Long, speed: Float): Long {
    val match = binarySearchBy(position) { it.start }
    val index = if (match >= 0) match else (-match - 2).coerceAtLeast(0)
    val next = minOf(getOrNull(index)?.nextHighlight(position) ?: Long.MAX_VALUE,
        getOrNull(index + 1)?.start ?: Long.MAX_VALUE)
    if (next == Long.MAX_VALUE) return 1000L
    return ((next - position) / speed.coerceAtLeast(0.1f)).toLong().coerceIn(50L, 1000L)
}

internal fun List<Paragraph>.hasNearbySpeech(position: Long): Boolean {
    val found = binarySearchBy(position) { it.start }
    if (found >= 0) return true
    val next = -found - 1
    return next > 0 && position - this[next - 1].end <= 1800 ||
        next < size && this[next].start - position <= 1200
}

private const val CONTINUATIONS = "的地得在和把被从跟给就让向但又也还没不才有很"

// Group timestamped words by pauses and limit line length even in continuous speech.
class Paragraphs(private val emit: (Paragraph) -> Unit) {
    private var start = 0L
    private var end = 0L
    private val text = StringBuilder()
    private val cues = mutableListOf<WordCue>()

    fun word(value: String, from: Long, to: Long) {
        if (value.isBlank() || to <= from) return
        val pause = from - end
        if (text.isNotEmpty()) {
            val question = text.last() in "吗呢"
            val continuation = text.last() in CONTINUATIONS
            val softBreak = pause >= 280 && !continuation
            if (pause >= 850 || question && pause >= 180 ||
                (text.length >= 4 && pause >= 620 && !continuation) ||
                (text.length >= 14 && softBreak) ||
                (text.length >= 6 && pause >= 180 && text.last() in "吧呀啊") ||
                (text.length >= 20 && pause >= 130 && !continuation)) flush()
            else if ((text.length >= 26 && (!continuation || text.length >= 32)) ||
                from - start >= 8500) flush(sentenceEnd = false)
        }
        if (text.isEmpty()) start = from
        else if (pause >= 280 && text.last() !in CONTINUATIONS && text.last() !in "，。？！")
            text.append('，')
        else if (text.last().isLatin() && value.first().isLatin()) text.append(' ')
        cues.add(WordCue(from, to, text.length, text.length + value.length))
        text.append(value)
        end = to
    }

    private fun Char.isLatin() = this in 'a'..'z' || this in 'A'..'Z'

    // An endpoint from the engine may be mid-sentence. Preview it without
    // committing punctuation until we know the pause before the next word.
    fun preview(): Paragraph? = if (text.isEmpty()) null else Paragraph(start, end, text.toString(), cues.toList())

    fun flush(sentenceEnd: Boolean = true) {
        if (text.isEmpty()) return
        val mark = if (!sentenceEnd) "" else when (text.last()) {
            '吗', '呢' -> "？"
            '！', '？', '。', '!', '?' -> ""
            else -> "。"
        }
        emit(Paragraph(start, end, text.toString() + mark, cues.toList()))
        cues.clear()
        text.clear()
    }
}

// Preserve recognition timestamps when joining a sentence split at a decoder boundary.
internal fun List<Paragraph>.joinFragments(): List<Paragraph> {
    if (size < 2) return this
    val rows = ArrayList<Paragraph>(size)
    for (row in this) {
        val last = rows.lastOrNull()
        if (last != null && row.start - last.end in 0L..360L &&
            last.text.length > 1 && last.text.endsWith('。') && last.text.length + row.text.length <= 34 &&
            (last.text.length <= 4 || row.text.length <= 4 ||
                last.text[last.text.lastIndex - 1] in CONTINUATIONS) &&
            last.cues.isNotEmpty() && row.cues.isNotEmpty()) {
            val prefix = last.text.dropLast(1)
            val shift = prefix.length
            rows[rows.lastIndex] = Paragraph(last.start, row.end, prefix + row.text,
                last.cues + row.cues.map { it.copy(offset = it.offset + shift, limit = it.limit + shift) })
        } else rows.add(row)
    }
    return rows
}

// Integrate each input sample over its share of a 16 kHz output frame.
// Keep fractional frames between codec buffers to avoid timestamp drift.
class Mono16k(private val rate: Int, private val channels: Int) {
    init { require(rate > 0 && channels > 0) }
    private var remaining = rate
    private var sum = 0L
    private val divisor = rate.toLong() * channels
    private var inputBlock = ShortArray(0)
    internal var output = ShortArray(0)
        private set

    fun convert(input: java.nio.ShortBuffer): ShortArray {
        val size = convertBlock(input)
        return output.copyOf(size)
    }

    /** The recognizer consumes output[0 until size] synchronously before the next block. */
    internal fun convertBlock(input: java.nio.ShortBuffer): Int {
        val frames = input.remaining() / channels
        if (frames == 0) return 0
        val capacity = ((frames * 16000L + rate - 1) / rate).toInt()
        if (output.size < capacity) output = ShortArray(capacity)
        if (rate == 16000 && channels == 1) {
            input.get(output, 0, frames)
            return frames
        }
        val count = frames * channels
        if (inputBlock.size < count) inputBlock = ShortArray(count)
        input.get(inputBlock, 0, count)
        val pcm = inputBlock
        val dest = output
        var i = 0
        var size = 0
        var left = remaining
        var total = sum
        while (i < count) {
            val sample = when (channels) {
                1 -> pcm[i++].toInt()
                2 -> pcm[i++].toInt() + pcm[i++]
                else -> {
                    var mixed = 0
                    repeat(channels) { mixed += pcm[i++].toInt() }
                    mixed
                }
            }
            var weight = 16000
            while (weight >= left) {
                total += sample.toLong() * left
                dest[size++] = (total / divisor).toShort()
                weight -= left
                left = rate
                total = 0L
            }
            left -= weight
            total += sample.toLong() * weight
        }
        remaining = left
        sum = total
        return size
    }
}
