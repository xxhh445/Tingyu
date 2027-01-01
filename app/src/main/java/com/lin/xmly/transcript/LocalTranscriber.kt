package com.lin.xmly.transcript

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipInputStream

private const val NAME = "vosk-model-small-cn-0.22"
internal const val MODEL_ARCHIVE = "$NAME.zip"
private val engine = Mutex()

internal class AudioWindowException(val start: Long, val stop: Long, val first: Long, val last: Long) :
    java.io.IOException("Invalid decoded interval")

internal fun modelInstalled(root: File) = File(root, NAME).isDirectory

internal suspend fun prepareModel(
    root: File, bundled: android.content.res.AssetManager?, status: (String) -> Unit, checkNetwork: () -> Unit,
) = engine.withLock {
    val context = currentCoroutineContext()
    if (!modelInstalled(root)) {
        if (bundled == null) checkNetwork()
        install(root, bundled, status, { context.ensureActive() }, checkNetwork)
    }
}

internal fun modelBytes(root: File) = listOf(NAME, MODEL_ARCHIVE, "$MODEL_ARCHIVE.parts").sumOf { name ->
    File(root, name).walk().filter { it.isFile }.sumOf { it.length() }
}

internal suspend fun removeModel(root: File) = engine.withLock {
    for (name in listOf(NAME, MODEL_ARCHIVE, "$MODEL_ARCHIVE.parts", "vosk-install")) {
        check(File(root, name).deleteRecursively())
    }
}

internal suspend fun transcribe(
    root: File, audio: File?, resolveUrl: suspend () -> String,
    hintMs: Long, previous: Draft, requested: () -> Long, seekGeneration: () -> Long,
    checkNetwork: () -> Unit, status: (String) -> Unit,
    previewEnabled: () -> Boolean,
    live: (List<Paragraph>) -> Unit,
    save: (Draft, Long, List<Paragraph>) -> Unit,
): Draft = engine.withLock {
    val context = currentCoroutineContext()
    var lastCheck = 0L
    fun checkActive() {
        context.ensureActive()
        if (audio == null && android.os.SystemClock.elapsedRealtime() - lastCheck >= 1000) {
            lastCheck = android.os.SystemClock.elapsedRealtime()
            checkNetwork()
        }
    }
    checkActive()
    status(if (audio == null) "正在连接音频流" else "正在读取本地音频")
    val source = MediaExtractor()
    try {
        if (audio != null) source.setDataSource(audio.path) else {
            checkNetwork()
            val path = resolveUrl().replaceFirst(Regex("^http://"), "https://")
            checkActive()
            require(path.startsWith("https://", ignoreCase = true))
            source.setDataSource(path, mapOf(
                "Referer" to "https://www.ximalaya.com/",
                "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0 Mobile Safari/537.36",
            ))
        }
        val index = (0 until source.trackCount).first {
            source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        }
        source.selectTrack(index)
        val format = source.getTrackFormat(index)
        val declared = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L
        val duration = declared.takeIf { it > 0 } ?: hintMs
        val unknown = duration <= 0
        // A saved provisional duration is never proof of EOF on an unindexed stream.
        val limit = if (unknown) maxOf(BLOCK_MS, (previous.blocks.keys.maxOrNull() ?: -BLOCK_MS) + BLOCK_MS * 2)
            else duration
        var draft = Draft(limit, previous.blocks.filterKeys { it < limit }.toMutableMap())
        status("正在加载中文模型")
        Model(File(root, NAME).path).use { native ->
            var moved = false
            while (true) {
                checkActive()
                val seek = seekGeneration()
                val target = if (unknown) 0L else requested()
                val start = nextBlock(target, draft.duration, draft.blocks.keys) ?: break
                val stop = minOf(start + BLOCK_MS, draft.duration)
                val result = mutableListOf<Paragraph>()
                var interrupted = false
                var lastMs = -1L
                var origin = -1L
                // Without a visible reader decode sequentially within each block.
                val windows = if (previewEnabled()) decodeOrder(start, stop, target) else listOf(start until stop)
                for (window in windows) {
                    val from = (window.first - 450).coerceAtLeast(0L)
                    val until = if (unknown) stop + 450 else minOf(window.last + 451, draft.duration)
                    if (moved || from > 0) source.seekTo(from * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    moved = true
                    status("识别中  %02d:%02d · 已完成 %d 段".format(
                        window.first / 60000, window.first / 1000 % 60, draft.blocks.size))
                    val paragraphs = Paragraphs { result.add(it) }
                    origin = -1L
                    var decodedUntil = -1L
                    var lastPreview = from
                    val preview = previewEnabled() && !unknown && target in window
                    fun readResult(json: String, key: String, into: Paragraphs) {
                        val words = JSONObject(json).optJSONArray(key) ?: return
                        for (i in 0 until words.length()) {
                            val word = words.getJSONObject(i)
                            val a = origin + (word.getDouble("start") * 1000).toLong()
                            val b = origin + (word.getDouble("end") * 1000).toLong()
                            // The windows overlap for context. Assign a word to exactly one by its midpoint.
                            if ((a + b) / 2 in window)
                                into.word(word.getString("word"), maxOf(a, window.first), minOf(b, window.last + 1))
                        }
                    }
                    fun publish(partial: String? = null) {
                        if (!previewEnabled()) return
                        val snapshot = result.toMutableList()
                        paragraphs.preview()?.let(snapshot::add)
                        if (partial != null) {
                            val tentative = Paragraphs { snapshot.add(it) }
                            readResult(partial, "partial_result", tentative)
                            tentative.preview()?.let(snapshot::add)
                        }
                        if (snapshot.isNotEmpty()) live(snapshot.sortedBy { it.start })
                    }
                    Recognizer(native, 16000f).use { recognizer ->
                        recognizer.setWords(true)
                        if (preview) recognizer.setPartialWords(true)
                        decodeWindow(source, format, from, until, ::checkActive) { time, samples, count ->
                            if (!unknown && seekGeneration() != seek && requested() != target &&
                                (nextBlock(requested(), draft.duration, draft.blocks.keys) != start ||
                                    requested() in start until stop && kotlin.math.abs(requested() - target) >= 5000)) {
                                interrupted = true
                                return@decodeWindow false
                            }
                            if (origin < 0) origin = time
                            decodedUntil = time + count / 16
                            if (recognizer.acceptWaveForm(samples, count)) {
                                readResult(recognizer.result, "result", paragraphs)
                                publish()
                                lastPreview = time
                            } else if (preview && time - lastPreview >= 900 && time <= target + 6000 && previewEnabled()) {
                                // Only publish timestamped hypotheses. They never reach the draft files.
                                publish(recognizer.partialResult)
                                lastPreview = time
                            }
                            true
                        }
                        if (!interrupted && origin >= 0) {
                            readResult(recognizer.finalResult, "result", paragraphs)
                            paragraphs.flush()
                        }
                    }
                    if (interrupted) break
                    if (!unknown) {
                        val tolerance = if (window.last + 1 == duration) 1500 else 120
                        if (origin < 0 || origin > window.first + 1000 || decodedUntil + tolerance < window.last + 1)
                            throw AudioWindowException(window.first, window.last + 1, origin, decodedUntil)
                    }
                    lastMs = maxOf(lastMs, decodedUntil)
                    if (window.first > start) publish()
                }
                if (interrupted) {
                    live(emptyList())
                    continue
                }
                checkActive()
                if (unknown && start > 0 && origin < 0) {
                    draft = draft.copy(duration = start)
                    break
                }
                if (unknown) check(origin >= 0 && origin <= start + 1000) { "音频定位失败" }
                if (unknown) {
                    draft = draft.copy(duration = if (lastMs <= stop) lastMs.coerceAtLeast(start + 1)
                        else stop + BLOCK_MS)
                }
                result.sortBy { it.start }
                val ordered = result.joinFragments()
                draft.blocks[start] = ordered
                save(draft, start, ordered)
            }
        }
        draft
    } finally {
        source.release()
    }
}

private suspend fun install(
    root: File,
    bundled: android.content.res.AssetManager?,
    status: (String) -> Unit,
    checkActive: () -> Unit,
    checkNetwork: () -> Unit,
) {
    status(if (bundled != null) "正在准备内置中文模型" else "正在下载中文模型（约 42 MB）")
    val staging = File(root, "vosk-install")
    staging.deleteRecursively()
    val archive = File(root, MODEL_ARCHIVE)
    if (bundled == null) {
        if (archive.length() > MODEL_BYTES) archive.delete()
        if (archive.length() < MODEL_BYTES) fetchModel(archive, status, checkNetwork = checkNetwork)
    }
    fun openArchive() = bundled?.open(MODEL_ARCHIVE) ?: archive.inputStream()
    var keepArchive = true
    try {
        val checksum = MessageDigest.getInstance("MD5")
        openArchive().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                checkActive()
                val n = input.read(buffer)
                if (n < 0) break
                checksum.update(buffer, 0, n)
            }
        }
        // Match the checksum published in Vosk's model-list.json before extracting.
        if (checksum.digest().joinToString("") { "%02x".format(it) } != "d1a8e82933dcc7632667c036b0bb3dbb") {
            keepArchive = false
            error("模型校验失败")
        }
        status("正在安装中文模型")
        ZipInputStream(openArchive().buffered()).use { zip ->
            val folder = File(staging, NAME)
            var bytes = 0L
            val buffer = ByteArray(65536)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val file = File(staging, entry.name)
                check(file.canonicalPath.startsWith(folder.canonicalPath + File.separator))
                file.parentFile!!.mkdirs()
                file.outputStream().use { output ->
                    while (true) {
                        checkActive()
                        val n = zip.read(buffer)
                        if (n < 0) break
                        bytes += n
                        check(bytes <= 200_000_000)
                        output.write(buffer, 0, n)
                    }
                }
            }
            check(File(folder, "am/final.mdl").isFile)
            checkActive()
            check(folder.renameTo(File(root, NAME)))
            keepArchive = false
        }
    } finally {
        staging.deleteRecursively()
        if (!keepArchive) archive.delete()
    }
}

private fun decodeWindow(
    source: MediaExtractor, format: MediaFormat, from: Long, until: Long,
    checkActive: () -> Unit, accept: (Long, ShortArray, Int) -> Boolean,
) {
    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
    try {
        codec.configure(format, null, null, 0)
        codec.start()
        var eos = false
        var converter: Mono16k? = null
        val info = MediaCodec.BufferInfo()
        while (true) {
            checkActive()
            if (!eos) {
                val input = codec.dequeueInputBuffer(10000)
                if (input >= 0) {
                    val pts = source.sampleTime
                    // AAC priming frames may have negative timestamps. Only a missing
                    // sample track means EOF. Drop preroll from the decoded PCM below.
                    val n = if (source.sampleTrackIndex < 0 || pts >= until * 1000) -1
                        else source.readSampleData(codec.getInputBuffer(input)!!, 0)
                    eos = n < 0
                    if (eos) codec.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    else {
                        codec.queueInputBuffer(input, 0, n, pts, 0)
                        source.advance()
                    }
                }
            }
            val out = codec.dequeueOutputBuffer(info, 10000)
            if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) converter = null
            if (out < 0) continue
            try {
                if (info.size > 0) {
                    if (converter == null) {
                        val pcm = codec.outputFormat
                        check(pcm.getInteger(MediaFormat.KEY_PCM_ENCODING, 2) == AudioFormat.ENCODING_PCM_16BIT)
                        converter = Mono16k(pcm.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            pcm.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    }
                    val data = codec.getOutputBuffer(out)!!.order(ByteOrder.nativeOrder())
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    val count = converter.convertBlock(data.asShortBuffer())
                    val time = info.presentationTimeUs / 1000
                    val offset = ((from - time) * 16).coerceIn(0L, count.toLong()).toInt()
                    if (offset < count) {
                        val pcm = converter.output
                        if (offset > 0) pcm.copyInto(pcm, 0, offset, count)
                        if (!accept(maxOf(time, from), pcm, count - offset)) return
                    }
                }
            } finally {
                codec.releaseOutputBuffer(out, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    } finally {
        codec.release()
    }
}
