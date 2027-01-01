package com.lin.xmly.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lin.xmly.api.ApiException
import com.lin.xmly.api.Track
import com.lin.xmly.api.XimalayaApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class CachedTrack(
    val track: Track,
    val albumTitle: String,
    val coverUrl: String?,
    val sizeBytes: Long,
    val cachedAtMs: Long,
    /** 缓存时的音质档；设置改档后播放优先在线新档，离线再兜底旧缓存。 */
    val quality: AudioQuality = AudioQuality.HIGH,
)

/**
 * 离线缓存：可单集缓存，也可批量缓存专辑页已加载的集。
 * 音频文件存 filesDir/downloads/<trackId>.audio，元数据存 prefs；
 * 播放时 PlayerController 先问这里，命中走本地文件，断网可播。
 * 只缓存服务端按账号权限下发的地址（resolvePlayUrl 已做授权判断），
 * 试听片段/无权限集会在解析阶段被拒，不会落盘。
 */
/** 批量缓存结果分类：无权限集跳过，不当网络失败刷屏。 */
object BatchCachePolicy {
    fun isUnauthorized(error: Throwable?): Boolean {
        if (error is ApiException && error.ret == XimalayaApi.RET_PREVIEW_ONLY) return true
        val msg = error?.message.orEmpty()
        return listOf("付费", "VIP", "试听", "未购买", "需要登录", "登录后播放")
            .any { msg.contains(it, ignoreCase = true) }
    }
}

class DownloadStore(
    context: Context,
    private val qualityProvider: () -> AudioQuality = { AudioQuality.HIGH },
) {
    private val prefs = context.getSharedPreferences("xmly_downloads", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "downloads").apply { mkdirs() }
    private val scope = CoroutineScope(Dispatchers.Main)
    private val appContext = context.applicationContext
    val transcripts by lazy { com.lin.xmly.transcript.TranscriptStore.get(appContext) }
    private val jobs = mutableMapOf<Long, Job>()
    /** 同时下载上限 2：多集连点不能无限并发抢带宽/连接。 */
    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    /** 元数据 JSON 解析失败：原串已隔离备份，禁止回写空表覆盖。 */
    private var metadataCorrupt = false
    private var droppedMissingFiles = false
    /** 每次下载一个代次：取消后立刻重下，旧协程不能删新文件/清新进度。 */
    private val generations = mutableMapOf<Long, Long>()
    private var nextGeneration = 0L
    private val budget = AudioBudget()
    var limitMb by mutableStateOf(prefs.getInt("limit_mb", 0).takeIf { it in audioLimitsMb } ?: 0)
        private set
    var cleanFinished by mutableStateOf(prefs.getBoolean("clean_finished", false))
        private set
    val retryAttempts = mutableStateMapOf<Long, Int>()
    private var playingId: Long? = null

    fun changeLimit(mb: Int) {
        require(mb in audioLimitsMb)
        limitMb = mb
        budget.configure(mb * MIB, totalBytes())
        prefs.edit().putInt("limit_mb", mb).apply()
    }

    fun changeCleanFinished(enabled: Boolean) {
        cleanFinished = enabled
        prefs.edit().putBoolean("clean_finished", enabled).apply()
    }

    fun playbackChanged(id: Long?) { playingId = id }

    // A completed cache entry may still be feeding local recognition. Never
    // delete a later replacement or clear the user's model or transcript here.
    fun listenedToEnd(id: Long) {
        if (!cleanFinished) return
        val entry = items.firstOrNull { it.track.id == id } ?: return
        scope.launch {
            snapshotFlow {
                !cleanFinished || !transcripts.running ||
                    (transcripts.preparingId ?: transcripts.trackId) != id
            }.first { it }
            if (!cleanFinished || items.none { it === entry }) return@launch
            if (playingId == id) return@launch
            val file = fileFor(id)
            if (file.exists() && !file.delete()) return@launch
            items = items.filterNot { it === entry }
            save()
        }
    }

    var items by mutableStateOf<List<CachedTrack>>(emptyList()); private set
    /** trackId -> 0f..1f，未知总长时为 -1f。 */
    val progress = mutableStateMapOf<Long, Float>()
    var lastError by mutableStateOf<String?>(null); private set

    init {
        items = load()
        budget.configure(limitMb * MIB, totalBytes())
        // 对账只在进程内第一个实例执行：PlaybackService 等后续实例
        // 构造时若再对账，会把正在下载的 .part 当孤儿删掉、下载必失败。
        // 后续实例只读元数据，不删文件、不回写。
        if (claimReconcile()) reconcileFiles()
    }

    /**
     * 启动对账：删孤儿 .part/.audio，元数据只保留文件真实存在的集。
     * 元数据损坏时 keep 集不可信：不删任何文件、不回写，等隔离备份
     * 里的原串人工/后续版本恢复，不能把用户缓存一并清掉。
     */
    private fun reconcileFiles() {
        if (metadataCorrupt) return
        val keep = items.map { it.track.id }.toSet()
        dir.listFiles()?.forEach { file ->
            val id = file.name.substringBefore('.').toLongOrNull()
            when {
                file.name.endsWith(".part") -> file.delete()
                file.name.endsWith(".audio") && id !in keep -> file.delete()
            }
        }
        if (droppedMissingFiles) save()
    }

    fun fileFor(trackId: Long): File = File(dir, "$trackId.audio")

    fun isCached(trackId: Long): Boolean =
        items.any { it.track.id == trackId } && fileFor(trackId).let { it.exists() && it.length() > 0 }

    fun isDownloading(trackId: Long): Boolean = progress.containsKey(trackId)

    /** 本地播放地址（file://），未缓存返回 null。 */
    fun localUri(trackId: Long): String? =
        if (isCached(trackId)) fileFor(trackId).toURI().toString() else null

    fun cachedQuality(trackId: Long): AudioQuality? =
        items.firstOrNull { it.track.id == trackId }?.quality

    fun totalBytes(): Long = items.sumOf { it.sizeBytes }

    internal suspend fun storageUsage() = withContext(Dispatchers.IO) {
        val audio = dir.listFiles().orEmpty().sumOf { if (it.isFile) it.length() else 0L }
        val model = transcripts.currentModelBytes()
        StorageUsage(audio, model, transcripts.documentBytes())
    }

    fun download(
        track: Track,
        albumTitle: String,
        coverUrl: String?,
        reportError: Boolean = true,
        onFinished: ((Boolean, Throwable?) -> Unit)? = null,
        resolveUrl: suspend (Track) -> String,
    ) {
        if (isCached(track.id) || isDownloading(track.id)) return
        if (reportError) lastError = null
        // 音质档在下载开始时捕获：解析地址用的就是这一档；下载途中
        // 用户改设置，完成时再取会把旧档文件标成新档、播放误判命中。
        val capturedQuality = runCatching { qualityProvider() }
            .getOrDefault(AudioQuality.HIGH)
        val generation = ++nextGeneration
        generations[track.id] = generation
        progress[track.id] = -1f
        lateinit var job: Job
        job = scope.launch {
            try {
                val part = File(dir, "${track.id}.$generation.part")
                val size = retryCacheDownload(
                    retryable = { error ->
                        when {
                            BatchCachePolicy.isUnauthorized(error) -> false
                            error is ApiException -> error.ret?.let(::retryableHttp)
                                ?: listOf("网络超时", "网络连接失败", "网络请求失败", "连不上喜马拉雅")
                                    .any { error.message.orEmpty().startsWith(it) }
                            else -> isTemporaryFailure(error)
                        }
                    },
                    onRetry = { attempt ->
                        budget.release(generation)
                        retryAttempts[track.id] = attempt
                        progress[track.id] = -1f
                    },
                ) {
                    // Release the slot while waiting, then request a fresh authorized URL.
                    downloadSemaphore.withPermit {
                        budget.reserve(generation, 1)
                        val url = resolveUrl(track)
                        currentCoroutineContext().ensureActive()
                        withContext(Dispatchers.IO) { fetchToFile(url, track.id, generation) }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (generations[track.id] != generation) throw CancellationException("download superseded")
                // Commit on the main thread with the generation check. Only a verified
                // file in the same directory is ever renamed to the playable path.
                budget.commit(generation, size) {
                    check(part.renameTo(fileFor(track.id))) { "无法保存音频，请检查存储空间" }
                }
                val item = CachedTrack(
                    track = track,
                    albumTitle = albumTitle.ifBlank { track.albumTitle.orEmpty() },
                    coverUrl = coverUrl ?: track.coverUrl,
                    sizeBytes = size,
                    cachedAtMs = System.currentTimeMillis(),
                    quality = capturedQuality,
                )
                items = listOf(item) + items.filterNot { it.track.id == track.id }
                // 新条目落盘即新权威表（损坏原串已在隔离备份里）。
                metadataCorrupt = false
                save()
                onFinished?.invoke(true, null)
            } catch (e: CancellationException) {
                // 用户取消/清空不是失败，不报错误；part 文件由 fetch 清理。
                onFinished?.invoke(false, e)
                throw e
            } catch (e: Exception) {
                if (reportError && generations[track.id] == generation) {
                    lastError = e.message ?: "缓存失败，检查网络后重试"
                }
                onFinished?.invoke(false, e)
            } finally {
                budget.release(generation)
                File(dir, "${track.id}.$generation.part").delete()
                // 只清自己这一代的进度/job，取消后重下的新任务不受影响。
                if (generations[track.id] == generation) {
                    generations.remove(track.id)
                    retryAttempts.remove(track.id)
                    progress.remove(track.id)
                }
                if (jobs[track.id] === job) jobs.remove(track.id)
            }
        }
        jobs[track.id] = job
    }

    fun cancel(trackId: Long) {
        // 先作废代次再发取消信号：阻塞读循环会 ensureActive 停下并删
        // 自己那份 part；即使取消后立刻重下，旧协程也不能落盘复活。
        generations.remove(trackId)?.let(budget::release)
        retryAttempts.remove(trackId)
        progress.remove(trackId)
        jobs[trackId]?.cancel()
    }

    fun delete(trackId: Long) {
        if (!transcripts.options.keepText) transcripts.delete(trackId)
        cancel(trackId)
        fileFor(trackId).delete()
        deletePartFiles(trackId)
        items = items.filterNot { it.track.id == trackId }
        save()
    }

    fun clearAll() {
        if (!transcripts.options.keepText) transcripts.clear()
        // 正在下载的也要取消（旧版只清已缓存，下载完又冒出来）。
        val ids = (items.map { it.track.id } + jobs.keys + progress.keys).distinct()
        ids.forEach { cancel(it); fileFor(it).delete() }
        // .part 一并清：排队/失败残留的半成品不能在清空后还占空间。
        dir.listFiles()?.forEach { if (it.name.endsWith(".part")) it.delete() }
        items = emptyList()
        // 用户显式清空是权威操作，元数据损坏状态随之解除。
        metadataCorrupt = false
        save()
    }

    private fun deletePartFiles(trackId: Long) {
        dir.listFiles()?.forEach {
            if (it.name.startsWith("$trackId.") && it.name.endsWith(".part")) it.delete()
        }
    }

    /** 已缓存 + 正在下载的集数，设置页计数用。 */
    fun activeCount(): Int =
        (items.map { it.track.id } + progress.keys).distinct().size

    private suspend fun fetchToFile(url: String, trackId: Long, generation: Long): Long {
        val part = File(dir, "$trackId.$generation.part")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty(
            "User-Agent",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0 Mobile Safari/537.36",
        )
        conn.setRequestProperty("Referer", "https://www.ximalaya.com/")
        try {
            if (conn.responseCode !in 200..299) {
                throw CacheHttpError(conn.responseCode)
            }
            val contentType = conn.contentType?.lowercase().orEmpty()
            if (contentType.startsWith("text/") || contentType.contains("json")) {
                throw IllegalStateException("缓存失败：服务器返回的不是音频，稍后再试")
            }
            val total = conn.contentLengthLong
            if (total > 0) budget.reserve(generation, total)
            var done = 0L
            var lastProgressAt = 0L
            var lastProgressFraction = -1f
            conn.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n <= 0) break
                        currentCoroutineContext().ensureActive()
                        if (done + n > total) budget.reserve(generation, done + n)
                        output.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val f = (done.toFloat() / total).coerceIn(0f, 1f)
                            // 每 64KB 一块就切主线程刷进度会让界面高频重组；
                            // 节流到 250ms / 变化 1% 才报，完成必报。
                            val now = System.currentTimeMillis()
                            if (f >= 1f || now - lastProgressAt >= 250 ||
                                f - lastProgressFraction >= 0.01f
                            ) {
                                lastProgressAt = now
                                lastProgressFraction = f
                                withContext(Dispatchers.Main) {
                                    if (generations[trackId] == generation) {
                                        progress[trackId] = f
                                    }
                                }
                            }
                        }
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            if (done == 0L || total > 0 && done < total)
                throw java.io.EOFException("音频下载中断，请检查网络后重试")
            if (!looksLikeAudio(part))
                throw IllegalStateException("服务器返回的不是音频，稍后再试")
            return done
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun looksLikeAudio(file: File): Boolean {
        val head = ByteArray(16)
        val read = file.inputStream().use { it.read(head) }
        if (read <= 0) return false
        return isAudioHeader(head.copyOf(read))
    }

    companion object {
        @Volatile private var instance: DownloadStore? = null

        fun get(context: Context): DownloadStore = instance ?: synchronized(this) {
            instance ?: run {
                val app = context.applicationContext
                val settings = SettingsStore(app)
                DownloadStore(app) { settings.quality }.also { instance = it }
            }
        }

        private const val KEY = "downloads_json"
        private const val KEY_CORRUPT_BACKUP = "downloads_json_corrupt_backup"
        internal const val MAX_CONCURRENT_DOWNLOADS = 2

        /** 进程内对账闸门：只有第一个实例能对账删文件。 */
        @Volatile
        private var reconciledOnce = false

        private fun claimReconcile(): Boolean = synchronized(this) {
            if (reconciledOnce) false else {
                reconciledOnce = true
                true
            }
        }

        /** 单测重置对账闸门（模拟新进程首次构造）。 */
        internal fun resetReconcileGateForTest() = synchronized(this) {
            reconciledOnce = false
        }

        /** 常见音频文件头；HTML/JSON 错误页即使 Content-Type 伪装也会被拦。 */
        internal fun isAudioHeader(head: ByteArray): Boolean {
            if (head.size < 4) return false
            val text = String(head, Charsets.US_ASCII)
            return when {
                text.startsWith("ID3") -> true // MP3
                head[0] == 0xFF.toByte() && (head[1].toInt() and 0xE0) == 0xE0 -> true // MP3/AAC frame
                text.startsWith("OggS") -> true
                text.startsWith("fLaC") -> true
                text.startsWith("RIFF") -> true // WAV
                head.size >= 8 && String(head.copyOfRange(4, 8), Charsets.US_ASCII) == "ftyp" -> true // M4A/MP4
                else -> false
            }
        }
    }

    private fun load(): List<CachedTrack> {
        val raw = runCatching { prefs.getString(KEY, null) }.getOrNull()
            ?: return emptyList()
        val parsed = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optLong("trackId")
                    val size = if (id > 0) fileFor(id).length() else 0L
                    if (size <= 0) {
                        droppedMissingFiles = true
                        continue
                    }
                    add(
                        CachedTrack(
                            track = Track(
                                id = id,
                                albumId = o.optLong("albumId"),
                                title = o.optString("title"),
                                durationSec = o.optInt("durationSec"),
                                playCount = 0,
                                coverUrl = o.optString("coverUrl").ifBlank { null },
                                albumTitle = o.optString("albumTitle").ifBlank { null },
                                anchorName = o.optString("anchorName").ifBlank { null },
                            ),
                            albumTitle = o.optString("albumTitle"),
                            coverUrl = o.optString("coverUrl").ifBlank { null },
                            sizeBytes = size,
                            cachedAtMs = o.optLong("cachedAtMs"),
                            quality = runCatching {
                                AudioQuality.valueOf(o.optString("quality", AudioQuality.HIGH.name))
                            }.getOrDefault(AudioQuality.HIGH),
                        )
                    )
                }
            }
        }
        return parsed.getOrElse {
            // 解析失败：隔离备份原串（已有备份不覆盖，先到的最接近原始），
            // 标记损坏阻止对账删文件与回写空表——旧版直接回空表再 save，
            // 元数据和缓存文件会被对账一并清掉且不可恢复。
            metadataCorrupt = true
            runCatching {
                if (prefs.getString(KEY_CORRUPT_BACKUP, null).isNullOrEmpty()) {
                    prefs.edit().putString(KEY_CORRUPT_BACKUP, raw).commit()
                }
            }
            emptyList()
        }
    }

    private fun save() {
        budget.configure(limitMb * MIB, totalBytes())
        // 元数据损坏且无新条目时不回写：空表会覆盖掉可恢复的原串。
        if (metadataCorrupt && items.isEmpty()) return
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(
                JSONObject()
                    .put("trackId", item.track.id)
                    .put("albumId", item.track.albumId)
                    .put("title", item.track.title)
                    .put("durationSec", item.track.durationSec)
                    .put("albumTitle", item.albumTitle)
                    .put("coverUrl", item.coverUrl ?: "")
                    .put("anchorName", item.track.anchorName ?: "")
                    .put("cachedAtMs", item.cachedAtMs)
                    .put("quality", item.quality.name)
            )
        }
        // commit 同步落盘：下载完成立刻被杀进程也不能丢元数据，
        // 否则文件在、表里没有，下次对账当孤儿删掉。
        prefs.edit().putString(KEY, arr.toString()).commit()
    }

}

fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / 1024.0 / 1024 / 1024)
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / 1024.0 / 1024)
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}
