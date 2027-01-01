package com.lin.xmly.transcript

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.*
import com.lin.xmly.api.Track
import kotlinx.coroutines.*
import java.io.File

private class WifiRequired : Exception()

class TranscriptStore private constructor(context: Context) {
    companion object {
        // Activity and playback service can own different DownloadStores.
        @Volatile private var instance: TranscriptStore? = null
        internal fun followingPlayback() = instance?.let { it.running && it.preparingId == null } == true

        // Playback may continue after the reader leaves composition. Never start
        // recognition or load a model solely because the service is playing.
        internal fun playbackProgress(id: Long, ms: Long, seek: Boolean = false) {
            val store = instance ?: return
            if (!store.running || store.preparingId != null || store.trackId != id) return
            if (seek) store.prioritize(id, ms) else store.follow(id, ms)
        }

        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: TranscriptStore(context.applicationContext).also { instance = it }
        }
    }

    private val root = context.noBackupFilesDir
    private val assets = context.assets
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val files = TranscriptFiles(File(root, "transcripts"))
    private val disk = Dispatchers.IO.limitedParallelism(1)
    val options = ReadingOptions(context)
    val bundled by lazy { assets.list("")?.contains(MODEL_ARCHIVE) == true }
    private var job: Job? = null
    @Volatile private var visibleReader: Long? = null
    private var pauseJob: Job? = null
    private var powerPausedId: Long? = null
    @Volatile private var generation = 0L
    @Volatile private var priorityMs = 0L
    @Volatile private var seekGeneration = 0L
    private var savedRows = emptyList<Paragraph>()
    var trackId by mutableStateOf<Long?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var running by mutableStateOf(false)
        private set
    var complete by mutableStateOf(false)
        private set
    var preparingId by mutableStateOf<Long?>(null)
        private set
    var rows by mutableStateOf<List<Paragraph>>(emptyList())
        private set
    var covered by mutableStateOf<Set<Long>>(emptySet())
        private set
    internal var library by mutableStateOf<List<SavedTranscript>>(emptyList())
        private set
    var installed by mutableStateOf(modelInstalled(root))
        private set
    var modelSize by mutableLongStateOf(0)
        private set
    var modelStatus by mutableStateOf("")
        private set
    var modelBusy by mutableStateOf(false)
        private set
    private var modelJob: Job? = null

    private fun checkNetwork() {
        if (!options.wifiOnly) return
        val caps = network?.getNetworkCapabilities(network.activeNetwork)
        if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) throw WifiRequired()
    }

    internal suspend fun readSaved(id: Long) = withContext(disk) {
        synchronized(files) { files.completed(id) ?: files.restore(id).ordered() }
    }

    internal fun currentModelBytes() = modelBytes(root)
    internal fun documentBytes(): Long = File(root, "transcripts").walkTopDown()
        .filter { it.isFile }.sumOf { it.length() }

    fun refresh() {
        scope.launch {
            val snapshot = withContext(disk) {
                val entries = synchronized(files) { files.list() }
                entries to modelBytes(root)
            }
            library = snapshot.first
            modelSize = snapshot.second
            installed = modelInstalled(root)
        }
    }

    fun changeModel(remove: Boolean) {
        if (modelBusy || running) return
        modelBusy = true
        modelStatus = if (remove) "正在删除模型" else "准备下载"
        modelJob = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (remove) removeModel(root)
                    else prepareModel(root, if (bundled) assets else null, { text ->
                        scope.launch { if (modelBusy) modelStatus = text }
                    }, ::checkNetwork)
                }
                modelStatus = if (remove) "已删除模型，已有文稿仍可阅读" else "模型已就绪"
            } catch (e: CancellationException) {
                modelStatus = "下载已暂停"
                throw e
            } catch (_: WifiRequired) {
                modelStatus = "请连接 Wi-Fi 后下载"
            } catch (_: Exception) {
                modelStatus = if (remove) "模型删除失败" else "下载未完成，请检查网络或存储空间后重试"
            } finally {
                installed = modelInstalled(root)
                modelBusy = false
                refresh()
            }
        }
    }

    fun stopModelDownload() { modelJob?.cancel() }

    internal fun setSavePower(enabled: Boolean) {
        options.savePower = enabled
        if (enabled && preparingId != null) cancel()
        schedulePowerPause()
    }

    internal fun readerShown(id: Long) {
        visibleReader = id
        pauseJob?.cancel()
    }

    internal fun readerHidden(id: Long) {
        if (visibleReader != id) return
        visibleReader = null
        schedulePowerPause()
    }

    internal fun needsResume(id: Long) = powerPausedId == id

    private fun schedulePowerPause() {
        pauseJob?.cancel()
        if (!options.savePower || !running || visibleReader != null) return
        val token = generation
        pauseJob = scope.launch {
            // A quick cover peek or configuration change should not reload Vosk.
            delay(2000)
            if (options.savePower && visibleReader == null && running && generation == token) {
                val resume = if (preparingId == null) trackId else null
                this@TranscriptStore.cancel()
                powerPausedId = resume
                status = "省电识别已暂停，返回文稿页继续"
            }
        }
    }

    fun follow(id: Long, ms: Long) {
        if (trackId == id && preparingId == null) priorityMs = (ms - options.offsetMs).coerceAtLeast(0)
    }

    fun prioritize(id: Long, ms: Long) {
        if (trackId == id && preparingId == null) {
            follow(id, ms)
            seekGeneration++
        }
    }

    fun open(track: Track, audio: File?, position: Long, generate: Boolean, resolveUrl: suspend () -> String) {
        if (trackId == track.id && !generate && (complete || running)) {
            prioritize(track.id, position)
            return
        }
        val resume = needsResume(track.id)
        cancel()
        trackId = track.id
        follow(track.id, position)
        complete = false
        rows = emptyList()
        savedRows = emptyList()
        covered = emptySet()
        launchRecognition(track, audio, generate || resume, false, resolveUrl)
    }

    fun preload(track: Track, audio: File?, resolveUrl: suspend () -> String) {
        if (!complete || running || options.savePower || !options.prepareNext || !installed || track.id == trackId) return
        preparingId = track.id
        launchRecognition(track, audio, false, true, resolveUrl)
    }

    private fun launchRecognition(
        track: Track, audio: File?, generate: Boolean, background: Boolean, resolveUrl: suspend () -> String,
    ) {
        val token = ++generation
        val id = track.id
        val prefix = if (background) "下一集 · " else ""
        running = true
        status = prefix + "正在读取文稿"
        fun update(block: () -> Unit) {
            scope.launch { if (token == generation && running) block() }
        }
        fun report(value: String) = update { status = prefix + value }
        job = scope.launch {
            try {
                val saved = withContext(disk) {
                    synchronized(files) {
                        if (token != generation) throw CancellationException()
                        val list = files.completed(id)
                        if (list != null) files.name(id, track.title)
                        list
                    }
                }
                if (saved != null) {
                    if (!background) {
                        rows = saved
                        savedRows = saved
                        complete = true
                    }
                    status = if (background) "下一集文稿已就绪" else "本机文稿"
                    return@launch
                }
                val (draft, restored) = withContext(disk) {
                    val draft = synchronized(files) { files.restore(id) }
                    draft to if (background) emptyList() else draft.ordered()
                }
                if (!background) {
                    savedRows = restored
                    rows = savedRows
                    covered = draft.blocks.keys.toSet()
                }
                if (!generate && !background && (!options.automatic || !installed)) {
                    status = when {
                        !installed -> "首次使用需准备约 42 MB 的中文模型"
                        else -> "自动识别已关闭"
                    }
                    return@launch
                }
                if (modelBusy) {
                    status = "正在管理识别模型，完成后请重试"
                    return@launch
                }
                val result = withContext(Dispatchers.IO) {
                    var committed = restored
                    if (audio == null) checkNetwork()
                    prepareModel(root, if (bundled) assets else null, ::report, ::checkNetwork)
                    update { installed = true }
                    val finished = transcribe(root, audio, resolveUrl, track.durationSec * 1000L, draft,
                        { if (background) 0L else priorityMs }, { seekGeneration }, ::checkNetwork, ::report,
                        previewEnabled = { !background && visibleReader == id },
                        live = { partial ->
                            if (!background) {
                                val preview = committed.withPreview(partial)
                                update { rows = preview }
                            }
                        },
                        save = { state, start, part ->
                            synchronized(files) {
                                if (token != generation) throw CancellationException()
                                files.name(id, track.title)
                                files.save(id, state.duration, start, part)
                            }
                            if (!background) {
                                val snapshot = state.ordered()
                                committed = snapshot
                                val done = state.blocks.keys.toSet()
                                update {
                                    savedRows = snapshot
                                    covered = done
                                    rows = snapshot
                                }
                            }
                        })
                    synchronized(files) {
                        if (token != generation) throw CancellationException()
                        files.finish(id, finished)
                    }
                }
                if (!background) {
                    savedRows = result
                    rows = result
                    complete = result.isNotEmpty()
                }
                status = when {
                    result.isEmpty() -> prefix + "未识别到中文语音"
                    background -> "下一集文稿已就绪"
                    else -> "本机文稿 · AI 识别可能有误"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                if (token == generation) status = "此设备无法加载识别引擎"
            } catch (e: Exception) {
                if (token != generation) return@launch
                // Never log stream URLs, exception messages, or recognized words.
                val detail = if (e is AudioWindowException) "${e.start}..${e.stop} got ${e.first}..${e.last}"
                    else e.javaClass.simpleName
                android.util.Log.w("TingyuTranscript", detail)
                status = prefix + when {
                    e is WifiRequired -> "仅限 Wi-Fi，连接后可继续"
                    e is com.lin.xmly.api.ApiException -> e.message ?: "无法获取本集音频"
                    !modelInstalled(root) -> "模型未就绪，请检查网络和存储空间"
                    else -> "识别中断，可从已保存的分段继续"
                }
            } finally {
                if (token == generation) {
                    if (!background && !complete) rows = savedRows
                    running = false
                    preparingId = null
                    refresh()
                }
            }
        }
    }

    fun cancel() {
        powerPausedId = null
        val interrupted = running
        generation++
        job?.cancel()
        running = false
        preparingId = null
        rows = savedRows
        status = "已暂停识别"
        if (interrupted) refresh()
    }

    fun delete(id: Long) = remove(id)
    fun clear() = remove(null)

    private fun remove(id: Long?) {
        if (id == null || trackId == id || preparingId == id) cancel()
        if (id == null || trackId == id) {
            trackId = null
            complete = false
            covered = emptySet()
            savedRows = emptyList()
            rows = emptyList()
        }
        scope.launch {
            withContext(disk) {
                synchronized(files) {
                    if (id == null) files.clear() else files.delete(id)
                }
            }
            refresh()
        }
    }
}
