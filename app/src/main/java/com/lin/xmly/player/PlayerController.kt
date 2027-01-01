package com.lin.xmly.player

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import com.lin.xmly.feedback.DiagnosticsLog
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.lin.xmly.api.Track
import com.lin.xmly.data.PlaybackPrefs
import com.lin.xmly.data.SettingsStore
import com.lin.xmly.data.QueueKind
import com.lin.xmly.data.QueueSnapshot
import com.lin.xmly.data.QueueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** UI 侧播放状态：连 PlaybackService 的 MediaController，状态镜像成 Compose state。 */
class PlayerController(context: Context, connectService: Boolean = true) {
    var currentTrack by mutableStateOf<Track?>(null); private set
    var currentAlbumTitle by mutableStateOf(""); private set
    var currentCoverUrl by mutableStateOf<String?>(null); private set
    var isPlaying by mutableStateOf(false); private set
    /** 用户意图：缓冲中 isPlaying=false 但 playWhenReady=true，点按应暂停而不是再 play。 */
    var playWhenReady by mutableStateOf(false); private set
    var isLoading by mutableStateOf(false); private set
    var errorMessage by mutableStateOf<String?>(null); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    var speed by mutableFloatStateOf(1.0f); private set
    var sleepEpisodes by mutableIntStateOf(0); private set
    var sleepTimerMinutes by mutableIntStateOf(0); private set
    /** 睡眠定时剩余毫秒；播放页据此显示倒计时，而不是只显示设定档位。 */
    var sleepRemainingMs by mutableLongStateOf(0L); private set
    /** 正在解析播放地址/等待服务连接；此时点播放只翻转意图，不重启解析。 */
    var isResolving by mutableStateOf(false); private set
    var recoveryMessage by mutableStateOf<String?>(null); private set
    var artworkRetry by mutableIntStateOf(0); private set

    private var controller: MediaController? = null
    private var connecting = false
    private var queue: List<Track> = emptyList()
    var queueIndex by mutableIntStateOf(-1); private set
    var queueSize by mutableIntStateOf(0); private set
    /** 从历史/喜欢/缓存单集进入时，正在后台补齐同专辑队列。 */
    var queueContextLoading by mutableStateOf(false); private set
    /** 队列后面还有未加载的专辑分页，点下一集/播完可继续接上。 */
    var queueHasMore by mutableStateOf(false); private set
    val hasPrev: Boolean get() = queueIndex > 0
    val hasNext: Boolean get() = queueIndex >= 0 && queueIndex + 1 < queueSize
    val nextForReading: Track? get() = if (hasNext && queue.getOrNull(queueIndex)?.id == currentTrack?.id)
        queue.getOrNull(queueIndex + 1) else null
    var onReadingSeek: ((Long, Long) -> Unit)? = null
    private var pendingSkip: Int = 0
    /**
     * 待执行切集携带的自动跳集额度：自动连播在队列末尾撞上付费集、
     * 下一页还没回来时，pendingSkip 只记了「往后一集」，页面回来
     * 后若首集又是付费集必须能继续跳（最多 5 集），不能停在那。
     */
    private var pendingAutoSkipRemaining: Int = 0
    private var pendingAutoSkip: Boolean = false
    /** 当前集起播时携带的自动跳集额度，流错误重试/跳集时沿用。 */
    private var currentAutoSkipRemaining: Int = 0
    /** 队列所属专辑与下一页（播放列表为 0）；随快照落盘供服务接续。 */
    private var queueAlbumId: Long = 0
    private var queueNextPage: Int = 2
    /** 队列来源：播放列表恢复后不能触发补专辑队列。 */
    var queueKind by mutableStateOf(QueueKind.SINGLE); private set
    var queuePlaylistId: Long = 0; private set
    /** 冷启动/会话恢复时快照里的队列来源，供上层决定补不补队列。 */
    var restoredQueueKind by mutableStateOf<QueueKind?>(null); private set
    var restoredPlaylistId: Long = 0; private set
    /** tracks[0] 在专辑中的绝对下标，窗口截断算分页用。 */
    private var queueStartAbsIndex: Int = 0
    /** 已重解析重试过的集（流地址过期只重试一次，避免死循环）。 */
    private var streamRetryTrackId: Long? = null
    /** 等真起播才回调 onTrackStarted 的集，快速切集不污染历史。 */
    private var pendingStartedTrack: Track? = null
    private val queueStore by lazy { QueueStore(appContext) }
    /** 冷启动从快照恢复的当前集，等上层接好回调后补齐队列。 */
    private var restoredTrack: Track? = null
    private var albumCoverUrl: String? = null
    private var pendingSeekMs: Long? = null
    private var lastResolvedUrl: String? = null
    private var localErrorRetryTrackId: Long? = null
    private var sleepEndsAtMs: Long = 0L
    private var ticker: Job? = null
    private var playJob: Job? = null
    private var sleepJob: Job? = null
    private var playToken: Int = 0
    private var released = false
    private var reconnectJob: Job? = null
    private var reconnectDelayMs = 1_000L
    /** 界面在前台才需要每秒刷新进度状态；后台断点由 PlaybackService 存。 */
    private val uiActive = MutableStateFlow(true)
    internal val uiVisible = uiActive.asStateFlow()
    private val appContext = context.applicationContext
    private val connectServiceEnabled = connectService
    private val scope = CoroutineScope(Dispatchers.Main)

    /** 由 UI 注入：点播/切集时现解析播放地址（地址会过期）。 */
    var resolveUrl: (suspend (Track) -> String)? = null
    var onError: ((String) -> Unit)? = null
    var onTrackStarted: ((Track, String, String?) -> Unit)? = null
    /** 暂停、跳转、切集和释放时立即落断点。 */
    var onPositionFlush: ((Track, Long) -> Unit)? = null
    /** 本地缓存文件播坏时通知上层删除缓存，随后自动改走在线地址重试一次。 */
    var onCachedFileError: ((Track) -> Unit)? = null
    /** Activity 重建后从仍在运行的 MediaSession 恢复出当前集时回调上层补队列。 */
    var onSessionRestored: ((Track) -> Unit)? = null
    var resumePositionFor: ((Track) -> Long)? = null
    /** 当前集接近已加载队列末尾时，由 UI 层加载专辑下一页并 appendQueue。 */
    var onQueueNearEnd: (() -> Unit)? = null

    init {
        // 倍速冷启动恢复：旧版每次重开回到 1.0，用户每集都要重设。
        restoreSnapshot()
        speed = PlaybackPrefs.loadSpeed(appContext, currentTrack?.albumId ?: 0)
        // 睡眠定时截止时间持久化恢复：UI 重建后倒计时接着走，
        // 到点暂停另有 PlaybackService 兜底（UI 销毁也生效）。
        restoreSleepTimer()
        // 通知/超级岛的上一集下一集经桥回调到队列（服务里只有单集 MediaItem，
        // 不接的话系统按钮点了没反应）。
        PlayerQueueBridge.onNext = { playNext() }
        PlayerQueueBridge.uiVisible = { uiActive.value }
        PlayerQueueBridge.onAutoAdvance = { id ->
            if (currentTrack?.id == id && !isResolving) playNext(autoAdvance = true)
        }
        PlayerQueueBridge.onEpisodeCount = { sleepEpisodes = it }
        PlayerQueueBridge.onTimerStopped = { stopForSleep() }
        PlayerQueueBridge.onPrev = { playPrev() }
        PlayerQueueBridge.canNext = {
            hasNext || queueContextLoading || queueHasMore
        }
        PlayerQueueBridge.canPrev = { hasPrev || queueContextLoading }
        // A queue snapshot alone doesn't need an ExoPlayer. Reattach immediately
        // to a running service, otherwise connect in parallel with URL resolution.
        if (PlayerQueueBridge.onNextFallback != null) connect()
        ticker = scope.launch {
            // No polling while stopped. The service owns periodic local and cloud saves.
            uiVisible.collectLatest { visible ->
                if (visible) snapshotFlow { isPlaying || sleepTimerMinutes > 0 }.collectLatest { active ->
                    while (active) {
                        if (sleepEndsAtMs > 0) {
                            sleepRemainingMs = (sleepEndsAtMs - System.currentTimeMillis()).coerceAtLeast(0)
                        }
                        val c = controller
                        if (c != null && c.isPlaying && !isResolving &&
                            c.currentMediaItem?.mediaId == currentTrack?.id?.toString()) {
                            positionMs = c.currentPosition.coerceAtLeast(0)
                            if (c.duration > 0) durationMs = c.duration
                        }
                        delay(1000)
                    }
                }
            }
        }
    }
    private fun connect() {
        if (released || !connectServiceEnabled || connecting || controller != null) return
        connecting = true
        val token = SessionToken(
            appContext,
            ComponentName(appContext, PlaybackService::class.java),
        )
        val future = MediaController.Builder(appContext, token)
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    if (this@PlayerController.controller === controller) {
                        this@PlayerController.controller = null
                    }
                    isPlaying = false
                    playWhenReady = false
                    isLoading = false
                    if (!released && reconnectJob?.isActive != true) {
                        reconnectJob = scope.launch {
                            // 服务连不上时指数退避，别每秒重试耗电刷日志。
                            delay(reconnectDelayMs)
                            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000)
                            connect()
                        }
                    }
                }
            })
            .buildAsync()
        future.addListener({
            connecting = false
            if (released) {
                runCatching { future.get().release() }
                return@addListener
            }
            val connected = runCatching { future.get() }.getOrNull()
            if (connected == null) {
                if (reconnectJob?.isActive != true) {
                    reconnectJob = scope.launch {
                        delay(reconnectDelayMs)
                        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000)
                        connect()
                    }
                }
                return@addListener
            }
            reconnectDelayMs = 1_000L
            controller = connected.also { c ->
                c.addListener(object : Player.Listener {
                    private fun isCurrentMedia(): Boolean {
                        val mediaId = c.currentMediaItem?.mediaId?.toLongOrNull()
                        return mediaId != null && mediaId == currentTrack?.id
                    }

                    override fun onIsPlayingChanged(playing: Boolean) {
                        if (isCurrentMedia()) {
                            if (!playing && !isResolving) positionMs = c.currentPosition.coerceAtLeast(0)
                            isPlaying = playing
                            // 真起播才记历史：快速连点切集时中间集
                            // 还没出声就被切走，不能刷历史 updatedAt。
                            if (playing) firePendingTrackStarted()
                        }
                    }

                    override fun onPlayWhenReadyChanged(
                        playWhenReady: Boolean,
                        reason: Int,
                    ) {
                        // 解析窗口内用户意图优先，旧集的回调不能把它盖回去。
                        if (!isResolving && isCurrentMedia()) {
                            this@PlayerController.playWhenReady = playWhenReady
                        }
                    }

                    override fun onPlaybackParametersChanged(
                        playbackParameters: androidx.media3.common.PlaybackParameters,
                    ) {
                        if (isCurrentMedia() && !isResolving)
                            speed = PlaybackPrefs.normalizeSpeed(playbackParameters.speed)
                    }

                    override fun onPlaybackStateChanged(state: Int) {
                        if (!isCurrentMedia()) return
                        if (c.duration > 0) durationMs = c.duration
                        if (!isResolving) isLoading = state == Player.STATE_BUFFERING
                        if (state == Player.STATE_READY) {
                            errorMessage = null
                            localErrorRetryTrackId = null
                            streamRetryTrackId = null
                            // 选了集又暂停（已就绪未出声）也算选定，
                            // 记历史；缓冲中被切走的则不记。
                            if (!c.playWhenReady) firePendingTrackStarted()
                        }
                        if (state == Player.STATE_ENDED) {
                            isPlaying = false
                            flushPosition()
                            // PlaybackService handles both natural ends and skipped outros.
                            playWhenReady = false
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (!isCurrentMedia()) return
                        val track = currentTrack
                        // 缓存文件损坏/截断时删掉它并改走在线地址重试一次，
                        // 不要每次点播都撞同一个坏文件。
                        if (track != null && lastResolvedUrl?.startsWith("file:") == true &&
                            localErrorRetryTrackId != track.id
                        ) {
                            localErrorRetryTrackId = track.id
                            onCachedFileError?.invoke(track)
                            errorMessage = "本地缓存已损坏，正在改走在线播放…"
                            if (queueIndex in queue.indices) {
                                playAt(
                                    queueIndex, preserveDesired = true,
                                    autoSkipRemaining = currentAutoSkipRemaining,
                                )
                            }
                            return
                        }
                        // 在线流 403/404/地址过期：地址是起播时现解析的，
                        // 长时间暂停/后台后可能失效。重解析一次再播，
                        // 不要直接报错让用户手动点。
                        if (track != null && isStreamExpiredError(error) &&
                            streamRetryTrackId != track.id &&
                            queueIndex in queue.indices
                        ) {
                            streamRetryTrackId = track.id
                            errorMessage = "播放地址已失效，正在重新获取…"
                            playAt(
                                queueIndex, preserveDesired = true,
                                autoSkipRemaining = currentAutoSkipRemaining,
                            )
                            return
                        }
                        // 自动连播仍失败且是单集问题（下架/格式/地址
                        // 失效）：跳过这一集继续后面的，别整夜停住；
                        // 网络类错误不跳，停下报错不丢集。
                        if (currentAutoSkipRemaining > 0 &&
                            isPerTrackPlaybackError(error) &&
                            skipBlockedTrack(currentAutoSkipRemaining)
                        ) return
                        isPlaying = false
                        playWhenReady = false
                        isLoading = false
                        isResolving = false
                        fail(humanPlaybackError(error))
                    }
                })
                syncFromController(c)
            }
        }, MoreExecutors.directExecutor())
    }

    /**
     * 断点落盘。位置优先读播放器真实值：界面 ticker 后台降频后
     * positionMs 是旧值，旧版切集/释放时拿旧值 flush 会把服务每
     * 5 秒存的新断点盖回去（「有时候没法延续上次播放」）。
     * seek 等已明确目标位置的场景传 explicitMs，不读异步未落的播放器。
     */
    private fun flushPosition(explicitMs: Long? = null) {
        val track = currentTrack ?: return
        val c = controller
        val pos = when {
            explicitMs != null -> explicitMs
            !isResolving && c != null &&
                c.currentMediaItem?.mediaId?.toLongOrNull() == track.id ->
                c.currentPosition.coerceAtLeast(0)
            else -> positionMs
        }.coerceAtLeast(0)
        positionMs = pos
        onPositionFlush?.invoke(track, pos)
    }

    /**
     * 快照落盘。切集/队列结构变化一律 commit 同步写：apply 的异步
     * 写在覆盖更新/划任务杀进程时会丢，恢复出来还是上一集。
     */
    private fun persistQueue() {
        if (queue.isEmpty() || queueIndex !in queue.indices) return
        queueStore.save(
            QueueSnapshot(
                tracks = queue, index = queueIndex,
                albumId = queueAlbumId, albumTitle = currentAlbumTitle,
                coverUrl = albumCoverUrl, hasMore = queueHasMore,
                nextPage = queueNextPage,
                queueKind = queueKind, playlistId = queuePlaylistId,
                queueStartAbsIndex = queueStartAbsIndex,
            ),
            durable = true,
        )
    }

    /** 真起播（或就绪后暂停选定）才通知上层记历史，只发一次。 */
    private fun firePendingTrackStarted() {
        val track = pendingStartedTrack ?: return
        if (track.id != currentTrack?.id) return
        pendingStartedTrack = null
        onTrackStarted?.invoke(track, currentAlbumTitle, currentCoverUrl)
    }

    /**
     * 自动连播跳过播不了的集：有下一集直接跳；正好在已加载队列
     * 末尾且还有分页时转待执行切集并触发加载下一页，页面回来
     * 带剩余跳集额度继续跳。无路可走返回 false 由调用方报错。
     */
    private fun skipBlockedTrack(autoSkipRemaining: Int): Boolean {
        if (autoSkipRemaining <= 0) return false
        return when {
            hasNext -> {
                playAt(
                    queueIndex + 1, preserveDesired = true,
                    autoSkipRemaining = autoSkipRemaining - 1,
                )
                true
            }
            queueHasMore || queueContextLoading -> {
                pendingSkip = 1
                pendingAutoSkip = true
                pendingAutoSkipRemaining = autoSkipRemaining - 1
                isLoading = true
                errorMessage = null
                if (queueHasMore) onQueueNearEnd?.invoke()
                true
            }
            else -> false
        }
    }

    /**
     * 冷启动恢复上次队列（暂停态）：进程被杀/覆盖更新后迷你播放器
     * 不再空白，点播放走 retry 按历史断点续播。服务若还在播同一集，
     * syncFromController 会把真实播放状态同步回来覆盖暂停态。
     */
    private fun restoreSnapshot() {
        val snap = runCatching { queueStore.load() }.getOrNull() ?: return
        val track = snap.current ?: return
        queue = snap.tracks
        queueIndex = snap.index
        queueSize = snap.tracks.size
        queueAlbumId = snap.albumId
        queueNextPage = snap.nextPage
        queueHasMore = snap.hasMore
        queueKind = snap.queueKind
        queuePlaylistId = snap.playlistId
        restoredQueueKind = snap.queueKind
        restoredPlaylistId = snap.playlistId
        queueStartAbsIndex = snap.queueStartAbsIndex
        // 只有专辑队列才需要后台补齐；播放列表快照是整表，
        // 按专辑补队列会把跨专辑连播冲掉。
        queueContextLoading = snap.truncatedBefore &&
            snap.queueKind == QueueKind.ALBUM && snap.albumId > 0
        albumCoverUrl = snap.coverUrl
        currentTrack = track
        currentAlbumTitle = snap.albumTitle.ifBlank { track.albumTitle.orEmpty() }
        currentCoverUrl = track.coverUrl?.takeIf { it.isNotBlank() } ?: snap.coverUrl
        durationMs = if (track.durationSec > 0) track.durationSec * 1000L else 0L
        positionMs = 0L
        restoredTrack = track
    }

    /** 上层接好 resumePositionFor 后调用：把恢复态位置对齐历史断点。 */
    fun applyRestoredBreakpoint() {
        val track = currentTrack ?: return
        if (restoredTrack?.id != track.id || isPlaying || playWhenReady) return
        positionMs = breakpointFor(track)
    }

    /**
     * 取走冷启动恢复的当前集（只取一次）：上层据此后台补齐同专辑
     * 队列（快照窗口外/下一页状态），不打断暂停态。
     */
    fun consumeRestoredTrack(): Track? {
        val track = restoredTrack
        restoredTrack = null
        // 播放列表/单集恢复不补专辑队列：列表快照整表已恢复，
        // 补专辑会把跨专辑队列换成单专辑。上层也可先看
        // restoredQueueKind/restoredPlaylistId 再决定。
        return track?.takeIf {
            queueKind == QueueKind.ALBUM && it.albumId > 0 &&
                it.id == currentTrack?.id
        }
    }

    /** 清空本机历史时同步清掉恢复态，避免迷你播放器还挂着旧集。 */
    fun clearRestoredQueue() {
        if (playWhenReady || isPlaying) return
        queueStore.clear()
        restoredTrack = null
        restoredQueueKind = null
        restoredPlaylistId = 0
        queue = emptyList()
        queueIndex = -1
        queueSize = 0
        queueHasMore = false
        queueContextLoading = false
        queueKind = QueueKind.SINGLE
        queuePlaylistId = 0
        queueStartAbsIndex = 0
        currentTrack = null
        positionMs = 0
        durationMs = 0
    }

    fun clearPendingSkip() {
        pendingSkip = 0
        pendingAutoSkip = false
        pendingAutoSkipRemaining = 0
    }

    /**
     * 显式标记队列来源（播放列表入口调用）：albumId=0 且多集的
     * 启发式推断在单集列表/同专辑列表时会错，显式标记随快照
     * 落盘，恢复后不误补专辑队列、能按 playlistId 重建。
     */
    fun setQueueKind(kind: QueueKind, playlistId: Long = 0) {
        queueKind = kind
        queuePlaylistId = if (kind == QueueKind.PLAYLIST) playlistId else 0
        if (kind != QueueKind.ALBUM) queueContextLoading = false
        persistQueue()
    }

    /**
     * 连接/重连后把服务里的真实状态同步回来。划掉任务再打开时服务可能
     * 还在播，旧版 UI 当前集为空、迷你播放器消失、系统切集也无队列；
     * 这里从 MediaItem 元数据恢复当前集，再通知上层补齐同专辑队列。
     */
    private fun syncFromController(c: MediaController) {
        // 服务里有在播的集才以服务倍速为准；空服务是默认 1.0，
        // 不能把持久化恢复的倍速盖回去。
        if (!isResolving && c.currentMediaItem != null) {
            speed = PlaybackPrefs.normalizeSpeed(c.playbackParameters.speed)
        }
        val item = c.currentMediaItem ?: return
        val mediaId = item.mediaId.toLongOrNull() ?: return
        if (currentTrack?.id == mediaId) {
            isPlaying = c.isPlaying
            if (!isResolving) playWhenReady = c.playWhenReady
            positionMs = c.currentPosition.coerceAtLeast(0)
            if (c.duration > 0) durationMs = c.duration
            seekToBreakpointIfAtStart(c, currentTrack)
            return
        }
        if (isResolving) return
        // UI 不在期间服务已自动下一集：当前集与服务不一致时以服务为准，
        // 优先按落盘快照恢复完整队列，退回单集恢复+上层补队列。
        val snap = runCatching { queueStore.load() }.getOrNull()
        if (snap != null && snap.current?.id == mediaId) {
            queue = snap.tracks
            queueIndex = snap.index
            queueSize = snap.tracks.size
            queueAlbumId = snap.albumId
            queueNextPage = snap.nextPage
            queueHasMore = snap.hasMore
            queueKind = snap.queueKind
            queuePlaylistId = snap.playlistId
            restoredQueueKind = snap.queueKind
            restoredPlaylistId = snap.playlistId
            queueStartAbsIndex = snap.queueStartAbsIndex
            queueContextLoading = snap.truncatedBefore &&
                snap.queueKind == QueueKind.ALBUM && snap.albumId > 0
            albumCoverUrl = snap.coverUrl
            currentTrack = snap.current
            currentAlbumTitle = snap.albumTitle.ifBlank {
                snap.current?.albumTitle.orEmpty()
            }
            currentCoverUrl = snap.current?.coverUrl ?: snap.coverUrl
            positionMs = c.currentPosition.coerceAtLeast(0)
            durationMs = if (c.duration > 0) c.duration
                else (snap.current?.durationSec ?: 0) * 1000L
            isPlaying = c.isPlaying
            playWhenReady = c.playWhenReady
            seekToBreakpointIfAtStart(c, currentTrack)
            isLoading = c.playbackState == Player.STATE_BUFFERING
            if (snap.queueKind == QueueKind.ALBUM && snap.albumId > 0 &&
                onSessionRestored != null
            ) {
                onSessionRestored?.invoke(snap.current!!)
                restoredTrack = null
            } else {
                // 播放列表整表已在快照里，不通知上层补专辑队列。
                restoredTrack = snap.current
                if (snap.queueKind != QueueKind.ALBUM) {
                    queueContextLoading = false
                }
            }
            return
        }
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        val restored = Track(
            id = mediaId,
            albumId = extras?.getLong("albumId", 0L) ?: 0L,
            title = metadata.title?.toString().orEmpty().ifBlank { "正在播放" },
            durationSec = extras?.getInt("durationSec", 0)
                ?: if (c.duration > 0) (c.duration / 1000).toInt() else 0,
            playCount = 0,
            coverUrl = metadata.artworkUri?.toString(),
            albumTitle = metadata.albumTitle?.toString(),
            anchorName = metadata.artist?.toString(),
        )
        queue = listOf(restored)
        queueIndex = 0
        queueSize = 1
        queueKind = if (restored.albumId > 0) QueueKind.ALBUM else QueueKind.SINGLE
        queuePlaylistId = 0
        queueStartAbsIndex = 0
        queueContextLoading = restored.albumId > 0
        queueHasMore = false
        currentTrack = restored
        currentAlbumTitle = restored.albumTitle.orEmpty()
        albumCoverUrl = restored.coverUrl
        currentCoverUrl = restored.coverUrl
        positionMs = c.currentPosition.coerceAtLeast(0)
        durationMs = if (c.duration > 0) c.duration
            else restored.durationSec * 1000L
        isPlaying = c.isPlaying
        playWhenReady = c.playWhenReady
        // 更新/重开后服务里这一集停在 0，但历史断点还在：
        // 先把暂停位置对齐断点，点播放才不会从头开始。
        seekToBreakpointIfAtStart(c, restored)
        isLoading = c.playbackState == Player.STATE_BUFFERING
        if (restored.albumId > 0) onSessionRestored?.invoke(restored)
        else queueContextLoading = false
    }

    /** 历史断点归一化：贴近结尾视为听完；5 秒内不值得续播。 */
    private fun breakpointFor(track: Track): Long {
        val raw = resumePositionFor?.invoke(track) ?: 0L
        return normalizeResume(raw, track.durationSec * 1000L, explicit = false)
    }

    /**
     * 播放器停在开头、历史却有断点时对齐到断点。显式拖回 0 会先
     * flush 把历史写成 0，所以这里不会把用户重听意图顶回去。
     */
    private fun seekToBreakpointIfAtStart(c: MediaController, track: Track?) {
        if (track == null || isResolving || c.playWhenReady) return
        val target = toggleResumeTarget(
            c.currentPosition.coerceAtLeast(0), breakpointFor(track),
            if (c.duration > 0) c.duration else track.durationSec * 1000L,
        ) ?: return
        c.seekTo(target)
        positionMs = target
    }

    fun playQueue(
        tracks: List<Track>,
        index: Int,
        albumTitle: String,
        coverUrl: String?,
        contextLoading: Boolean = false,
        hasMore: Boolean = false,
        startPositionMs: Long? = null,
        albumId: Long = 0,
        nextPage: Int = 2,
        queueKind: QueueKind? = null,
        playlistId: Long = 0,
        queueStartAbsIndex: Int = 0,
    ) {
        val distinct = tracks.distinctBy { it.id }
        val selectedId = tracks.getOrNull(index)?.id
        val selectedIndex = distinct.indexOfFirst { it.id == selectedId }
            .takeIf { it >= 0 } ?: index.coerceIn(0, (distinct.size - 1).coerceAtLeast(0))
        queue = distinct
        queueSize = distinct.size
        queueContextLoading = contextLoading
        queueHasMore = hasMore
        queueAlbumId = albumId
        queueNextPage = nextPage
        // 未显式标记时启发式推断：有专辑 id 是专辑队列，无专辑
        // id 且多集是播放列表，单集是单集入口。播放列表入口应
        // 显式传 queueKind/playlistId（或起播后 setQueueKind）。
        this.queueKind = queueKind ?: QueueKind.infer(albumId, distinct.size)
        queuePlaylistId = if (this.queueKind == QueueKind.PLAYLIST) playlistId else 0
        this.queueStartAbsIndex = queueStartAbsIndex.coerceAtLeast(0)
        restoredQueueKind = null
        restoredPlaylistId = 0
        clearPendingSkip()
        pendingSeekMs = null
        albumCoverUrl = coverUrl
        currentAlbumTitle = albumTitle
        currentCoverUrl = distinct.getOrNull(selectedIndex)?.coverUrl ?: coverUrl
        playAt(selectedIndex, startPositionMs = startPositionMs)
    }

    /**
     * 单集先播、专辑曲目后到时，把完整队列接回当前集，不打断播放。
     * 历史/继续收听曾只传 listOf(track)，队列长度为 1，上一/下一集
     * 必然无反应（2026-12-26 lin 真机反馈）。
     */
    fun attachQueue(tracks: List<Track>, expectedTrackId: Long, hasMore: Boolean, nextPage: Int = queueNextPage): Boolean {
        if (currentTrack?.id != expectedTrackId) return false
        val distinct = tracks.distinctBy { it.id }
        val index = distinct.indexOfFirst { it.id == expectedTrackId }
        if (index < 0) return false
        // 接回的是同专辑完整队列（从第 1 页收集），来源定为专辑；
        // 绝对下标按当前集位置差修正，窗口截断算分页才不跳集。
        queueStartAbsIndex = (queueStartAbsIndex + queueIndex - index)
            .coerceAtLeast(0)
        queue = distinct
        queueIndex = index
        queueSize = distinct.size
        queueKind = QueueKind.ALBUM
        queuePlaylistId = 0
        queueContextLoading = false
        queueHasMore = hasMore
        queueNextPage = nextPage
        if (queueAlbumId <= 0) queueAlbumId = expectedTrackId.let {
            distinct[index].albumId
        }
        currentCoverUrl = distinct[index].coverUrl?.takeIf { it.isNotBlank() }
            ?: albumCoverUrl
        persistQueue()
        applyPendingSkip()
        maybeLoadMoreQueue()
        return true
    }

    /** 专辑下一页回来后接在现有队列后面，同样不打断当前播放。 */
    fun appendQueue(more: List<Track>, hasMore: Boolean, nextPage: Int = queueNextPage) {
        val currentId = currentTrack?.id ?: return
        val merged = (queue + more).distinctBy { it.id }
        val index = merged.indexOfFirst { it.id == currentId }
        if (index < 0) return
        // more 可能是下一页、也可能是从第 1 页的完整列表（专辑页
        // 手动加载更多时传 merged）：按当前集位置差修正绝对下标。
        queueStartAbsIndex = (queueStartAbsIndex + queueIndex - index)
            .coerceAtLeast(0)
        queue = merged
        queueIndex = index
        queueSize = merged.size
        if (queueAlbumId > 0 && queueKind == QueueKind.SINGLE) {
            queueKind = QueueKind.ALBUM
        }
        queueContextLoading = false
        queueHasMore = hasMore
        queueNextPage = nextPage
        persistQueue()
        applyPendingSkip()
    }

    fun setQueueAvailability(contextLoading: Boolean? = null, hasMore: Boolean? = null) {
        contextLoading?.let { queueContextLoading = it }
        hasMore?.let { queueHasMore = it }
        if (!queueContextLoading && !queueHasMore) {
            // 队列确认没有更多了：待执行的自动跳集无路可走，
            // 要停下报错，不能一直转圈等永远不来的下一页。
            val wasAutoSkip = pendingAutoSkip
            clearPendingSkip()
            if (wasAutoSkip) failAutoSkipExhausted()
        }
    }

    /** 自动跳集走到队列尽头：停播并说明，而不是卡在付费集转圈。 */
    private fun failAutoSkipExhausted() {
        isLoading = false
        isResolving = false
        isPlaying = false
        playWhenReady = false
        fail("后面的节目暂时都播不了，已停止连播")
    }

    private fun applyPendingSkip() {
        if (pendingSkip == 0 || queue.isEmpty()) return
        val target = queueIndex + pendingSkip
        when {
            target in queue.indices -> {
                // 页面回来带上自动跳集额度：首集又是付费集时
                // playAt 失败路径还能继续往后跳（最多 5 集）。
                val autoSkip = if (pendingAutoSkip) pendingAutoSkipRemaining else 0
                clearPendingSkip()
                if (target != queueIndex) {
                    playAt(target, preserveDesired = true, autoSkipRemaining = autoSkip)
                }
            }
            // 还没加载到目标集：保留意图并继续补页，不能钳到末尾播错集
            //（专辑正好 100 集时下一页为空，旧逻辑会把末集重播一遍）。
            target >= queue.size && (queueHasMore || queueContextLoading) -> {
                if (queueHasMore) onQueueNearEnd?.invoke()
            }
            target < 0 && queueContextLoading -> Unit
            else -> {
                val wasAutoSkip = pendingAutoSkip
                clearPendingSkip()
                if (wasAutoSkip) failAutoSkipExhausted()
            }
        }
    }

    private fun maybeLoadMoreQueue() {
        if (queueHasMore && queueIndex >= queueSize - 2) onQueueNearEnd?.invoke()
    }

    fun retry() {
        if (queueIndex in queue.indices) playAt(queueIndex)
    }

    private fun fail(message: String) {
        recoveryMessage = null
        DiagnosticsLog.recordError("播放", message)
        errorMessage = message
        onError?.invoke(message)
    }

    private fun playAt(
        index: Int,
        preserveDesired: Boolean = false,
        startPositionMs: Long? = null,
        autoSkipRemaining: Int = 0,
    ) {
        val track = queue.getOrNull(index) ?: return
        connect()
        currentAutoSkipRemaining = autoSkipRemaining
        // 新集还没真起播前不记历史，快速切走的中间集不污染顺序。
        pendingStartedTrack = null
        val previousTrack = currentTrack
        // A seek queued before the controller had a media item belongs to that episode only.
        if (previousTrack?.id != track.id) pendingSeekMs = null
        if (previousTrack != null && previousTrack.id != track.id) {
            flushPosition()
            // 立即停旧集：解析新地址期间不能让旧集继续播、继续写断点，
            // 它的 ENDED/错误也不能误伤新集（监听器另有 mediaId 校验）。
            controller?.let { c ->
                if (c.currentMediaItem?.mediaId?.toLongOrNull() == previousTrack.id) {
                    c.pause()
                }
            }
        }
        queueIndex = index
        currentTrack = track
        speed = PlaybackPrefs.loadSpeed(appContext, track.albumId)
        // 播放列表跨专辑连播：专辑名/封面跟着曲目切，不能一直挂着
        // 队列入口那张专辑；曲目自带信息缺失时才用队列兜底值。
        track.albumTitle?.takeIf { it.isNotBlank() }?.let { currentAlbumTitle = it }
        currentCoverUrl = track.coverUrl?.takeIf { it.isNotBlank() }
            ?: if (track.albumTitle.isNullOrBlank()) albumCoverUrl else null
        persistQueue()
        errorMessage = null
        isLoading = true
        recoveryMessage = null
        isResolving = true
        isPlaying = false
        if (!preserveDesired) playWhenReady = true
        // 断点必须在异步解析地址之前同步捕获：旧版解析完才回读历史，
        // 解析窗口里位置先归零，服务暂停落盘/ticker 可能把 0 写回
        // 历史，读回来就只剩开头（卡片剩19分钟、点播放重新开始）。
        // 继续收听卡片传来的显式断点优先，其次解析前排队的 seek，
        // 最后历史断点。
        val explicitStart = startPositionMs ?: pendingSeekMs
        val capturedResume = normalizeResume(
            explicitStart ?: resumePositionFor?.invoke(track) ?: 0L,
            track.durationSec * 1000L,
            explicit = explicitStart != null,
        ).let { resume ->
            // 跳过片头：无显式位置且断点还在片头内时跳到片头后；
            // 继续收听卡片的精确位置不覆盖。
            if (explicitStart == null) applySkipIntro(
                resume, track.durationSec * 1000L,
                SettingsStore(appContext).albumSkip(track.albumId).introSec,
            ) else resume
        }
        positionMs = capturedResume
        // 先用曲目自带时长占位，解析/缓冲期间不再显示 --:--
        durationMs = if (track.durationSec > 0) track.durationSec * 1000L else 0L
        maybeLoadMoreQueue()
        val token = ++playToken
        playJob?.cancel()
        playJob = scope.launch {
            try {
                val url = appContext.resolveForPlayback(onRetry = { offline ->
                    if (token == playToken) recoveryMessage =
                        if (offline) "等待网络恢复，联网后继续播放" else "网络不稳定，正在重试…"
                }) {
                    resolveUrl?.invoke(track) ?: throw IllegalStateException("播放地址解析未注入")
                }
                if (token != playToken) return@launch
                if (recoveryMessage != null) artworkRetry++
                recoveryMessage = null
                lastResolvedUrl = url
                // 服务刚启动时 controller 可能还没连上，等它连上再播，
                // 不把第一次点播直接报失败。
                var c = controller
                var waited = 0
                while (c == null && waited < 50) {
                    delay(100); waited++; c = controller
                    if (token != playToken) return@launch
                }
                c ?: throw IllegalStateException("播放服务连接超时，点播放重试")
                // 元数据写全：HyperOS 超级岛/锁屏/通知中心靠它渲染
                // 封面、标题、专辑与主播，缺封面岛上只剩占位图。
                // extras 带 albumId/时长，Activity 重建后能恢复当前集并补队列。
                val coverUrl = track.coverUrl?.takeIf { it.isNotBlank() }
                    ?: if (track.albumTitle.isNullOrBlank()) albumCoverUrl else null
                currentCoverUrl = coverUrl
                val albumTitle = track.albumTitle?.takeIf { it.isNotBlank() }
                    ?: currentAlbumTitle
                val anchorName = track.anchorName?.takeIf { it.isNotBlank() }
                val item = MediaItem.Builder()
                    .setUri(url)
                    .setMediaId(track.id.toString())
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(track.title)
                            .setDisplayTitle(track.title)
                            .setSubtitle(albumTitle.ifBlank { anchorName })
                            .setArtist(anchorName ?: albumTitle.ifBlank { null })
                            .setAlbumTitle(albumTitle.ifBlank { null })
                            .setAlbumArtist(anchorName)
                            .setArtworkUri(coverUrl?.let { Uri.parse(it) })
                            .setExtras(Bundle().apply {
                                putLong("albumId", track.albumId)
                                putInt("durationSec", track.durationSec)
                            })
                            .setIsPlayable(true)
                            .build()
                    )
                    .build()
                // 解析期间用户拖过进度则以拖动目标为准，否则用解析前
                // 捕获的断点。用 setMediaItem 的起始位置原子起播，
                // 不再 prepare 后补 seek（缓冲窗口里 seek 可能被吞，
                // 播起来就是从头，进度保存再把断点覆盖掉）。
                val resume = normalizeResume(
                    pendingSeekMs ?: capturedResume,
                    durationMs,
                    explicit = pendingSeekMs != null,
                )
                pendingSeekMs = null
                c.setMediaItem(item, resume)
                c.setPlaybackSpeed(speed)
                c.prepare()
                positionMs = resume
                isResolving = false
                // 解析期间用户点过暂停就保持暂停，不能解析完又擅自开播。
                if (playWhenReady) c.play() else c.pause()
                // 不立刻记历史：等真起播（onIsPlayingChanged）或
                // 就绪后暂停选定再回调，快速切集的中间集不记。
                pendingStartedTrack = track
                if (!playWhenReady && c.playbackState == Player.STATE_READY) {
                    firePendingTrackStarted()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token != playToken) return@launch
                // 自动下一集撞上付费/试听/下架/地区限制集：跳过继续
                // 播后面的，不要整夜停在一集无权限上（「有些书无法
                // 下一曲」）。只跳明确的单集问题，网络/登录失效停下
                // 报错不丢集；手动点播不跳，用户要看到为什么播不了。
                // 正好在已加载队列末尾时转待执行切集拉下一页，
                // 页面回来带额度继续跳（见 skipBlockedTrack）。
                if (autoSkipRemaining > 0 &&
                    isPerTrackBlock(e.message.orEmpty()) &&
                    skipBlockedTrack(autoSkipRemaining)
                ) return@launch
                isLoading = false
                isResolving = false
                isPlaying = false
                playWhenReady = false
                fail(e.message ?: "播放失败，点播放重试")
            }
        }
    }

    fun toggle() {
        if (recoveryMessage != null && playWhenReady) {
            stopPendingPlayback()
            return
        }
        // 解析地址期间点按只翻转用户意图，不重启解析、不丢暂停操作。
        if (isResolving) {
            playWhenReady = !playWhenReady
            if (!playWhenReady) flushPosition()
            return
        }
        val c = controller
        // 出错/未就绪时点播放 = 重新解析地址重试，而不是对空播放器 play()
        if (c == null || errorMessage != null ||
            c.playbackState == Player.STATE_IDLE || c.currentMediaItem == null ||
            c.currentMediaItem?.mediaId?.toLongOrNull() != currentTrack?.id
        ) {
            retry()
            return
        }
        if (c.playbackState == Player.STATE_ENDED) {
            // 最后一集播完后点播放应从头重播；直接 play() 在 ENDED 态无反应。
            clearPendingSkip()
            c.seekTo(0)
            positionMs = 0
            flushPosition(explicitMs = 0)
            c.play()
            playWhenReady = true
            return
        }
        // 缓冲中 isPlaying=false，但用户意图是播放：此时点按必须能暂停。
        if (c.playWhenReady) {
            positionMs = c.currentPosition.coerceAtLeast(0)
            c.pause()
            playWhenReady = false
            isPlaying = false
            flushPosition()
        } else {
            // 迷你播放器/播放页点播放也要续播：更新后播放器停在 0、
            // 历史断点还在时，先对齐断点再播，不能直接从头开始。
            seekToBreakpointIfAtStart(c, currentTrack)
            c.play()
            playWhenReady = true
        }
    }

    fun playNext(autoAdvance: Boolean = false) {
        when {
            hasNext -> playAt(
                queueIndex + 1,
                autoSkipRemaining = if (autoAdvance) 5 else 0,
            )
            // 队列还在补齐/下一页未到：先记下意图，队列接上后立即执行，
            // 不让用户在加载窗口里点了个寂寞。自动连播记的意图带
            // 跳集额度，下一页首集是付费集时能继续跳；手动点则不带。
            queueContextLoading || queueHasMore -> {
                pendingSkip = (pendingSkip + 1).coerceAtMost(20)
                if (autoAdvance) {
                    pendingAutoSkip = true
                    pendingAutoSkipRemaining = 5
                } else {
                    pendingAutoSkip = false
                    pendingAutoSkipRemaining = 0
                }
                if (queueHasMore) onQueueNearEnd?.invoke()
            }
            else -> {
                // 已是最后一集：手动点下一集不打断正在播的音频；
                // 自然播完触发时才把意图置为停止。
                if (controller?.playbackState == Player.STATE_ENDED) {
                    playWhenReady = false
                    isPlaying = false
                }
            }
        }
    }

    fun playPrev() {
        when {
            hasPrev -> playAt(queueIndex - 1)
            queueContextLoading -> {
                pendingSkip = (pendingSkip - 1).coerceAtLeast(-20)
                pendingAutoSkip = false
                pendingAutoSkipRemaining = 0
            }
            // 第一集点上一集/系统上一集：回到本集开头，而不是毫无反应。
            currentTrack != null -> seekTo(0)
        }
    }

    // Only the visible transcript reads the high-frequency playback clock.
    fun transcriptPosition(): Long {
        val current = controller ?: return positionMs
        return if (current.isPlaying && current.currentMediaItem?.mediaId == currentTrack?.id?.toString())
            current.currentPosition.coerceAtLeast(0L) else positionMs
    }

    fun seekTo(ms: Long) {
        // 手动 seek 取代之前排队的切集意图，避免补队列后突然跳走。
        clearPendingSkip()
        val upper = when {
            durationMs > 1_000 -> durationMs - 500
            durationMs > 0 -> durationMs
            else -> Long.MAX_VALUE
        }
        val target = ms.coerceIn(0, upper)
        currentTrack?.let { onReadingSeek?.invoke(it.id, target) }
        positionMs = target
        if (isResolving || controller == null ||
            controller?.currentMediaItem?.mediaId?.toLongOrNull() != currentTrack?.id
        ) {
            // 解析/出错窗口里的 seek 先记下，地址就绪后落到目标位置。
            pendingSeekMs = target
        } else {
            controller?.seekTo(target)
        }
        flushPosition(explicitMs = target)
    }

    fun seekBy(deltaMs: Long) {
        val c = controller
        val base = if (c?.currentMediaItem?.mediaId?.toLongOrNull() == currentTrack?.id) {
            c!!.currentPosition.takeIf { it > 0 } ?: positionMs
        } else positionMs
        seekTo(base + deltaMs)
    }

    fun cycleSpeed() {
        val speeds = PlaybackPrefs.SPEEDS
        selectSpeed(speeds[(speeds.indexOf(speed) + 1).mod(speeds.size)])
    }

    fun selectSpeed(value: Float) {
        speed = PlaybackPrefs.normalizeSpeed(value)
        PlaybackPrefs.saveSpeed(appContext, speed, currentTrack?.albumId ?: 0)
        if (!isResolving) controller?.setPlaybackSpeed(speed)
    }

    fun cycleSleepTimer() {
        val options = listOf(0, 15, 30, 45, 60)
        sleepAfterMinutes(options[(options.indexOf(sleepTimerMinutes) + 1).mod(options.size)])
    }

    fun sleepAfterMinutes(minutes: Int) {
        sleepAt(if (minutes > 0) System.currentTimeMillis() + minutes * 60_000L else 0L)
    }

    fun sleepAt(deadlineMs: Long) {
        PlaybackPrefs.saveSleepEndsAtMs(appContext, deadlineMs)
        restoreSleepTimer()
        PlayerQueueBridge.rescheduleSleep?.invoke()
    }

    fun sleepAfterEpisodes(count: Int) {
        PlaybackPrefs.saveSleepEpisodes(appContext, count)
        restoreSleepTimer()
        PlayerQueueBridge.rescheduleSleep?.invoke()
    }

    private fun restoreSleepTimer() {
        sleepJob?.cancel()
        sleepTimerMinutes = 0
        sleepRemainingMs = 0L
        sleepEndsAtMs = 0L
        sleepEpisodes = PlaybackPrefs.sleepEpisodes(appContext)
        val endsAt = PlaybackPrefs.loadSleepEndsAtMs(appContext)
        if (endsAt <= 0) return
        val remaining = endsAt - System.currentTimeMillis()
        if (remaining <= 0) {
            PlaybackPrefs.saveSleepEndsAtMs(appContext, 0L)
            return
        }
        sleepEndsAtMs = endsAt
        sleepRemainingMs = remaining
        sleepTimerMinutes = ((remaining + 59_999) / 60_000).toInt()
        sleepJob = scope.launch {
            delay(remaining)
            if (sleepEndsAtMs > System.currentTimeMillis()) {
                restoreSleepTimer()
                return@launch
            }
            PlaybackPrefs.saveSleepEndsAtMs(appContext, 0L)
            stopForSleep()
            PlayerQueueBridge.rescheduleSleep?.invoke()
        }
    }

    private fun stopForSleep() {
        restoreSleepTimer()
        stopPendingPlayback()
    }

    private fun stopPendingPlayback() {
        recoveryMessage = null
        clearPendingSkip()
        flushPosition()
        playToken++
        playJob?.cancel()
        isResolving = false
        isLoading = false
        playWhenReady = false
        isPlaying = false
        controller?.pause()
    }

    private fun humanPlaybackError(error: PlaybackException): String =
        humanPlaybackError(error.errorCode, httpStatusOf(error))

    /** Activity onStart/onStop 调用；回前台立即对齐一次真实位置。 */
    fun setUiActive(active: Boolean) {
        uiActive.value = active
        if (active) controller?.let { c ->
            if (c.currentMediaItem?.mediaId?.toLongOrNull() == currentTrack?.id) {
                positionMs = c.currentPosition.coerceAtLeast(0)
                if (c.duration > 0) durationMs = c.duration
                isPlaying = c.isPlaying
                if (!isResolving) playWhenReady = c.playWhenReady
            }
        }
    }

    fun release() {
        flushPosition()
        released = true
        isResolving = false
        ticker?.cancel()
        playJob?.cancel()
        sleepJob?.cancel()
        reconnectJob?.cancel()
        PlayerQueueBridge.onNext = null
        PlayerQueueBridge.uiVisible = null
        PlayerQueueBridge.onAutoAdvance = null
        PlayerQueueBridge.onEpisodeCount = null
        PlayerQueueBridge.onTimerStopped = null
        PlayerQueueBridge.onPrev = null
        PlayerQueueBridge.canNext = null
        PlayerQueueBridge.canPrev = null
        controller?.release()
        controller = null
    }

    companion object {
        /**
         * 起播位置归一化：贴近结尾（10 秒内）视为已听完从头播；
         * 历史断点 5 秒内不续播，显式指定位置（卡片断点/拖动）照用。
         */
        internal fun normalizeResume(rawMs: Long, durationMs: Long, explicit: Boolean): Long {
            if (rawMs <= 0) return 0L
            // 只留 3 秒容差判听完：暂停在结尾前 5-10 秒也要续上。
            if (durationMs > 0 && rawMs >= durationMs - 3_000) return 0L
            if (!explicit && rawMs <= 5_000) return 0L
            return rawMs
        }

        /**
         * 解析地址阶段的单集阻断（自动连播可跳过）：付费/试听/
         * 下架/地区版权/需登录。登录已失效、网络、接口繁忙是
         * 全局问题，跳集也没用，不在此列。
         */
        internal fun isPerTrackBlock(message: String): Boolean = listOf(
            "付费", "VIP", "试听", "未购买", "下架", "没有可播放地址",
            "地区", "版权", "需要登录", "不存在", "已删除", "无权播放",
        ).any { message.contains(it) }

        /** 流地址过期类错误（403/404/410 等）：重解析一次可恢复。 */
        internal fun isStreamExpiredError(error: PlaybackException): Boolean =
            isStreamExpiredError(error.errorCode, httpStatusOf(error))

        internal fun isStreamExpiredError(errorCode: Int, httpStatus: Int?): Boolean =
            (errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && !ListeningPolicy.temporaryStatus(httpStatus)) ||
                errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                httpStatus in listOf(401, 403, 404, 410)

        /**
         * 播放阶段的单集问题（自动连播跳过）：地址失效重解析后
         * 仍失败、下架、格式不支持。网络类不在此列。
         */
        internal fun isPerTrackPlaybackError(error: PlaybackException): Boolean =
            !ListeningPolicy.temporaryStatus(httpStatusOf(error)) && when (error.errorCode) {
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ->
                    true
                else -> false
            }

        /** 从异常链里挖 HTTP 状态码（InvalidResponseCodeException）。 */
        internal fun httpStatusOf(error: PlaybackException): Int? {
            var cause: Throwable? = error.cause
            while (cause != null) {
                val code = runCatching {
                    cause.javaClass.getField("responseCode").getInt(cause)
                }.getOrNull()
                if (code != null && code in 100..599) return code
                cause = cause.cause
            }
            return null
        }

        internal fun humanPlaybackError(errorCode: Int, httpStatus: Int?): String =
            when {
                httpStatus == 403 || httpStatus == 401 ->
                    "这一集无播放权限或地址已失效，点播放重新获取"
                httpStatus == 404 || httpStatus == 410 ->
                    "这一集的音频不存在或已下架"
                errorCode ==
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    errorCode ==
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                    errorCode == PlaybackException.ERROR_CODE_TIMEOUT ->
                    "网络连接失败，检查网络后点播放重试"
                errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                    "播放地址已失效或无权限，点播放重新获取"
                errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                    "这一集的音频不存在或已下架"
                errorCode ==
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                    errorCode ==
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                    errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ->
                    "这一集的音频格式暂不支持"
                errorCode ==
                    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED ->
                    "播放地址不安全，已被系统拦截"
                else -> "播放失败（$errorCode），点播放重试"
            }

        /** 点播放时是否需要先跳到历史断点；不需要返回 null。 */
        internal fun toggleResumeTarget(
            currentMs: Long,
            breakpointMs: Long,
            durationMs: Long,
        ): Long? {
            // 断点明显在当前位置之后就跳过去：旧版只认停在开头 5 秒内，
            // 恢复后误播了几秒/停在 6 秒处，点播放就再也续不回断点。
            // 用户主动拖动会先 flush 更新断点，不会被顶回去；
            // 已播过断点（current 更大）不回跳。
            val target = normalizeResume(breakpointMs, durationMs, explicit = false)
            return target.takeIf { it > currentMs + 10_000 }
        }
    }
}
