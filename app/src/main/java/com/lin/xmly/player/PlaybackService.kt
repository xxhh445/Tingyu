package com.lin.xmly.player

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.lin.xmly.MainActivity
import com.lin.xmly.api.Track
import com.lin.xmly.api.XimalayaApi
import com.lin.xmly.data.CookieStore
import com.lin.xmly.data.DownloadStore
import com.lin.xmly.transcript.TranscriptStore
import com.lin.xmly.data.HistoryStore
import com.lin.xmly.data.PlaybackPrefs
import com.lin.xmly.data.ProgressWritebackManager
import com.lin.xmly.data.QueueKind
import com.lin.xmly.data.QueueSnapshot
import com.lin.xmly.data.QueueStore
import com.lin.xmly.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Media3 后台播放服务。
 *
 * HyperOS 适配：标准 MediaSession + 媒体通知即超级岛媒体形态的
 * 接入方式（见 HyperOsMediaNotificationProvider 说明）。要点：
 * - setMediaNotificationProvider 用带岛上拖拽分享 extras 的 provider；
 * - setSessionActivity 让点通知/岛展开卡回到 App；
 * - 元数据（标题/专辑/主播/封面）在 PlayerController 写进 MediaItem，
 *   系统据此渲染岛摘要态与展开态。
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var exoPlayer: ExoPlayer? = null
    private var audioEffects: AudioEffectController? = null
    /** 已跳过片尾的集，防止 5 秒轮询重复触发切集。 */
    private var outroSkippedTrackId: Long? = null
    private val historyStore by lazy { HistoryStore(this) }
    private val downloadStore by lazy { DownloadStore.get(this) }
    private val queueStore by lazy { QueueStore(this) }
    // 进度回写（默认开）：后台播放时界面不在，服务这份保存也要能回写，
    // 否则划掉界面听一晚上官方端还是旧进度。关时管理器直接不入队。
    private val progressWriteback by lazy {
        val settings = SettingsStore(this)
        val cookies = CookieStore(this)
        ProgressWritebackManager(
            context = this,
            apiProvider = {
                XimalayaApi(
                    cookieProvider = { cookies.cookie },
                    qualityProvider = { settings.quality },
                    deviceIdProvider = { settings.progressSyncDeviceId },
                )
            },
            settingsStore = settings,
            cookieStore = cookies,
        )
    }
    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var advancing = false
    private var pausedAt: Long? = null
    private var playbackGeneration = 0L
    /** 切集进行中又收到通知/耳机切集：累积 delta 不丢弃，完成后执行。 */
    private var pendingDelta = 0
    private var pendingAutoAdvance = false
    /** 当前集由自动连播接上时剩余的跳集额度，流错误跳坏集用。 */
    private var serviceAutoSkipRemaining = 0
    /** 已重解析重试过的集（本地坏缓存/流过期各一次）。 */
    private var localRetryTrackId: Long? = null
    private var streamRetryTrackId: Long? = null
    /** 切集前的快照：新集播坏且无路可走时回滚，不推进到坏集。 */
    private var snapshotBeforeAdvance: QueueSnapshot? = null
    /** 等真起播才记历史的集，快速连点切集不污染历史顺序。 */
    private var pendingHistoryRecord: Triple<Track, String, String?>? = null
    private val handler = Handler(Looper.getMainLooper())
    private val playbackSettings by lazy { SettingsStore(this) }

    // 进度保存不能只靠 Activity 的 PlayerController ticker：界面被系统
    // 回收/划掉后后台还在播时没人存断点，覆盖更新杀进程后进度回退到
    // 界面最后一次存的位置（2026-12-26 lin 反馈更新后进度没同步）。
    // 前台或文稿跟随时每 5 秒保存，普通后台播放每 10 秒保存。暂停和销毁仍同步落盘。
    private val saveProgress = object : Runnable {
        override fun run() {
            // 只在真播放时周期存；暂停态反复 record 会把 updatedAt
            // 一直刷成最新，盖掉官方 App 后来同步进来的云端进度。
            // 耗电审计：暂停/待机时不再每 5 秒醒主线程空转，
            // onIsPlayingChanged 负责启停这个轮询。
            if (exoPlayer?.isPlaying == true) {
                persistPosition(durable = false)
                checkSkipOutro()
                if (exoPlayer?.isPlaying == true) startProgressSaver()
            }
        }
    }

    /** 跳过片尾：剩余进入片尾区自动下一集（UI 在走桥，不在走快照）。 */
    private fun checkSkipOutro() {
        val player = exoPlayer ?: return
        val trackId = player.currentMediaItem?.mediaId?.toLongOrNull() ?: return
        if (outroSkippedTrackId == trackId) return
        // 每本专辑独立片尾：按当前集 albumId 取（extras 起播时写入）
        val albumId = player.currentMediaItem?.mediaMetadata?.extras
            ?.getLong("albumId", 0L) ?: 0L
        val skipSec = playbackSettings.albumSkip(albumId).outroSec
        if (shouldSkipOutro(
                player.currentPosition.coerceAtLeast(0),
                if (player.duration > 0) player.duration else 0,
                skipSec,
            )
        ) {
            outroSkippedTrackId = trackId
            persistPosition(durable = true)
            finishEpisode(trackId)
        }
    }

    private fun startProgressSaver() {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem
        val album = item?.mediaMetadata?.extras?.getLong("albumId") ?: 0L
        val outro = if (outroSkippedTrackId != null && item?.mediaId == outroSkippedTrackId.toString()) 0
            else playbackSettings.albumSkip(album).outroSec
        val delayMs = ListeningPolicy.checkpointDelay(
            PlayerQueueBridge.uiVisible?.invoke() == true, TranscriptStore.followingPlayback(),
            player.currentPosition, player.duration, outro, player.playbackParameters.speed,
        )
        handler.removeCallbacks(saveProgress)
        handler.postDelayed(saveProgress, delayMs)
    }

    private fun stopProgressSaver() {
        handler.removeCallbacks(saveProgress)
    }

    // 睡眠定时截止时间持久化在 PlaybackPrefs：UI 销毁/进程重启后
    // 服务到点照样暂停。启动、起播、用户点播放时都检查一遍并
    // 重新排程，避免只靠 UI 的协程（UI 没了就没人暂停）。
    private fun finishEpisode(trackId: Long) {
        val count = PlaybackPrefs.sleepEpisodes(this)
        if (count > 0) {
            PlaybackPrefs.saveSleepEpisodes(this, count - 1)
            PlayerQueueBridge.onEpisodeCount?.invoke(count - 1)
            if (count == 1) {
                pauseForSleep()
                return
            }
        } else if (PlaybackPrefs.sleepExpired(PlaybackPrefs.loadSleepEndsAtMs(this), System.currentTimeMillis())) {
            checkSleepDeadline()
            return
        }
        val advance = PlayerQueueBridge.onAutoAdvance
        if (advance != null) advance(trackId) else advanceFromSnapshot(1, autoAdvance = true)
    }

    private fun pauseForSleep() {
        playbackGeneration++
        pendingDelta = 0
        pendingAutoAdvance = false
        exoPlayer?.pause()
        persistPosition(durable = true)
        PlayerQueueBridge.onTimerStopped?.invoke()
    }

    private val sleepPause = Runnable { checkSleepDeadline() }

    private fun checkSleepDeadline(fromUserPlay: Boolean = false) {
        val endsAt = PlaybackPrefs.loadSleepEndsAtMs(this)
        handler.removeCallbacks(sleepPause)
        if (endsAt <= 0) return
        val now = System.currentTimeMillis()
        if (endsAt > now) {
            handler.postDelayed(sleepPause, endsAt - now)
            return
        }
        PlaybackPrefs.saveSleepEndsAtMs(this, 0L)
        if (!fromUserPlay) pauseForSleep()
    }

    private fun persistPosition(durable: Boolean) {
        val player = exoPlayer ?: return
        val item = player.currentMediaItem ?: return
        val trackId = item.mediaId.toLongOrNull() ?: return
        val position = player.currentPosition.coerceAtLeast(0)
        if (player.isPlaying) TranscriptStore.playbackProgress(trackId, position)
        val metadata = item.mediaMetadata
        val albumTitle = metadata.albumTitle?.toString().orEmpty()
        val cover = metadata.artworkUri?.toString()
        val track = Track(
            id = trackId,
            albumId = metadata.extras?.getLong("albumId", 0L) ?: 0L,
            title = metadata.title?.toString().orEmpty(),
            durationSec = metadata.extras?.getInt("durationSec", 0)
                ?: if (player.duration > 0) (player.duration / 1000).toInt() else 0,
            playCount = 0,
            coverUrl = cover,
            albumTitle = albumTitle.ifBlank { null },
        )
        if (durable) {
            // 暂停/销毁：精确位置同步落盘。显式拖回 0 已由
            // PlayerController.seekTo 先 flush 写成 0；这里位置为 0
            // 而历史还有断点，只可能是 setMediaItem 重置/更新重启，
            // 写回去会把断点清掉（剩19分钟点播放重新开始），跳过，
            // 回写同样不能把这个假 0 写到官方端。
            val existing = historyStore.list().firstOrNull { it.track.id == trackId }
            if (existing != null) {
                if (position > 0 || existing.positionMs <= 5_000) {
                    historyStore.updatePosition(trackId, position, durable = true)
                    progressWriteback.onFlush(track, albumTitle, cover, position)
                }
                return
            }
        }
        if (position <= 0) return
        historyStore.record(track, albumTitle, cover, position)
        if (durable) progressWriteback.onFlush(track, albumTitle, cover, position)
        else progressWriteback.onProgress(track, albumTitle, cover, position)
    }

    // Media3 pauses speech for MAY_DUCK. Music mode permits ducking while
    // retaining focus handling for calls, full loss and headphone removal.
    private fun playbackAttributes(duck: Boolean) = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(if (duck) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_SPEECH)
        .build()

    override fun onCreate() {
        super.onCreate()
        PlayerQueueBridge.rescheduleSleep = { checkSleepDeadline() }
        // 通知/超级岛切集在 UI 不在时走服务兜底（桥优先）。
        PlayerQueueBridge.onNextFallback = { advanceFromSnapshot(1, autoAdvance = false) }
        PlayerQueueBridge.onPrevFallback = { advanceFromSnapshot(-1, autoAdvance = false) }
        PlayerQueueBridge.canNextFallback = {
            val snap = queueStore.load()
            snap != null && (snap.index + 1 < snap.tracks.size ||
                (snap.hasMore && snap.queueKind == QueueKind.ALBUM &&
                    snap.albumId > 0))
        }
        PlayerQueueBridge.canPrevFallback = {
            (queueStore.load()?.index ?: 0) > 0
        }
        setMediaNotificationProvider(HyperOsMediaNotificationProvider(this))
        val exoPlayer = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(this).setLoadErrorHandlingPolicy(PlaybackLoadPolicy(this)))
            .setHandleAudioBecomingNoisy(true)
            .setAudioAttributes(
                playbackAttributes(SettingsStore(this).duckNotifications),
                true, // 抢/让音频焦点：来电、其他 App 播放时自动暂停或压低
            )
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(15_000)
            .setSeekForwardIncrementMs(15_000)
            .build()
        this.exoPlayer = exoPlayer
        PlayerQueueBridge.applyNotificationFocus = { enabled ->
            exoPlayer.setAudioAttributes(playbackAttributes(enabled), true)
        }
        // 音效预设挂 audioSession，设置页切换经桥即时生效。
        audioEffects = AudioEffectController { exoPlayer.audioSessionId }.also {
            it.apply(SettingsStore(this).audioEffect)
        }
        PlayerQueueBridge.applyAudioEffect = {
            audioEffects?.apply(SettingsStore(this).audioEffect)
        }
        // 倍速冷启动恢复，服务先起播时也不是 1.0。
        exoPlayer.setPlaybackSpeed(PlaybackPrefs.loadSpeed(this))
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val now = android.os.SystemClock.elapsedRealtime()
                val since = pausedAt
                pausedAt = null
                if (exoPlayer.playbackState != Player.STATE_READY) return
                if (!playWhenReady) {
                    pausedAt = now
                } else if (since != null && PlaybackPrefs.smartRewind(this@PlaybackService)) {
                    val album = exoPlayer.currentMediaItem?.mediaMetadata?.extras?.getLong("albumId") ?: 0L
                    val intro = SettingsStore(this@PlaybackService).albumSkip(album).introSec * 1000L
                    ListeningPolicy.rewindTarget(exoPlayer.currentPosition, now - since, intro)
                        ?.let { exoPlayer.seekTo(it) }
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int,
            ) {
                if (reason != Player.DISCONTINUITY_REASON_SEEK) return
                pausedAt = null
                val id = newPosition.mediaItem?.mediaId?.toLongOrNull() ?: return
                // A seek back into the episode invalidates a pending outro skip.
                if (id == outroSkippedTrackId) outroSkippedTrackId = null
                TranscriptStore.playbackProgress(id, newPosition.positionMs, seek = true)
                if (exoPlayer.isPlaying) startProgressSaver()
            }

            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                if (exoPlayer.isPlaying) startProgressSaver()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    downloadStore.playbackChanged(exoPlayer.currentMediaItem?.mediaId?.toLongOrNull())
                    // 起播强制重挂音效：session 就绪后确保真生效
                    audioEffects?.apply(SettingsStore(this@PlaybackService).audioEffect, force = true)
                    startProgressSaver()
                    checkSleepDeadline()
                    // 真起播才记历史，快速连点切过的集不记。
                    pendingHistoryRecord?.let { (track, albumTitle, cover) ->
                        if (exoPlayer.currentMediaItem?.mediaId
                                ?.toLongOrNull() == track.id
                        ) {
                            pendingHistoryRecord = null
                            historyStore.record(track, albumTitle, cover)
                        }
                    }
                } else {
                    stopProgressSaver()
                    persistPosition(durable = true)
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                pausedAt = null
                val id = mediaItem?.mediaId?.toLongOrNull()
                downloadStore.playbackChanged(id)
                val skipped = outroSkippedTrackId
                if (skipped != null && id != skipped) {
                    outroSkippedTrackId = null
                    if (id != null) downloadStore.listenedToEnd(skipped)
                }
                // 本地缓存播放不需要 Wi-Fi 锁，只保 CPU；在线播放才
                // WAKE_MODE_NETWORK（CPU + Wi-Fi），避免离线听书也
                // 把 Wi-Fi 一直唤醒（2026-12-26 耗电审计）。
                val scheme = mediaItem?.localConfiguration?.uri?.scheme
                exoPlayer.setWakeMode(
                    if (scheme == "file") C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK
                )
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) {
                    localRetryTrackId = null
                    streamRetryTrackId = null
                    snapshotBeforeAdvance = null
                }
                if (state == Player.STATE_ENDED) {
                    stopProgressSaver()
                    persistPosition(durable = true)
                    val id = exoPlayer.currentMediaItem?.mediaId?.toLongOrNull() ?: return
                    downloadStore.playbackChanged(null)
                    downloadStore.listenedToEnd(id)
                    if (outroSkippedTrackId != id) finishEpisode(id)
                    outroSkippedTrackId = null
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                // UI 在时 PlayerController 处理重试/跳集，服务不抢；
                // UI 不在时服务自己自愈，别停在坏集上整夜。
                if (PlayerQueueBridge.onNext != null) return
                handleServicePlayerError(error)
            }
        })
        val player = QueueForwardingPlayer(exoPlayer) { onPlayRequested() }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // 通知/超级岛封面与 App 内封面同款请求头：xmcdn 无 UA/Referer
        // 偶尔 403，默认 bitmap loader 会让岛上只剩占位图。
        val bitmapLoader = CacheBitmapLoader(
            DataSourceBitmapLoader.Builder(this)
                .setDataSourceFactory(
                    DefaultHttpDataSource.Factory()
                        .setUserAgent(
                            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
                                "AppleWebKit/537.36 (KHTML, like Gecko) " +
                                "Chrome/128.0.0.0 Safari/537.36"
                        )
                        .setDefaultRequestProperties(
                            mapOf("Referer" to "https://www.ximalaya.com/")
                        )
                )
                .build()
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(sessionActivity)
            .setBitmapLoader(bitmapLoader)
            .build()
        // 服务启动时检查睡眠截止（进程被杀重开后接着执行）。
        checkSleepDeadline()
    }

    /**
     * 通知/耳机/超级岛点播放：ENDED 态直接 play() 无反应，先回
     * 开头重播；出错态重解析地址重试；其余正常 play。
     * 返回 true 表示已处理，ForwardingPlayer 不再默认 play。
     */
    private fun onPlayRequested(): Boolean {
        val player = exoPlayer ?: return false
        checkSleepDeadline(fromUserPlay = true)
        return when {
            player.playbackState == Player.STATE_ENDED -> {
                player.seekTo(0)
                player.play()
                true
            }
            player.playerError != null -> {
                // UI 在时交给 PlayerController 的 retry 逻辑更全
                // （断点/意图都在那边），服务只兜底 UI 不在的情况。
                if (PlayerQueueBridge.onNext != null) false
                else retryCurrentTrack(deleteLocalCache = false)
            }
            player.playbackState == Player.STATE_IDLE &&
                player.currentMediaItem != null -> {
                player.prepare()
                player.play()
                true
            }
            else -> false
        }
    }

    /**
     * UI 不在时的播放错误自愈：
     * - 本地缓存损坏：删缓存改在线地址重试一次；
     * - 流地址过期（403/404）：重解析一次；
     * - 自动连播仍失败且是单集问题：跳过坏集（最多 5 集），
     *   快照不推进到坏集；
     * - 其余停下，并把快照回滚到切集前，不停在坏集上。
     */
    private fun handleServicePlayerError(error: PlaybackException) {
        val player = exoPlayer ?: return
        val trackId = player.currentMediaItem?.mediaId?.toLongOrNull()
        val scheme = player.currentMediaItem?.localConfiguration?.uri?.scheme
        if (trackId != null && scheme == "file" && localRetryTrackId != trackId) {
            localRetryTrackId = trackId
            if (retryCurrentTrack(deleteLocalCache = true)) return
        }
        if (trackId != null && PlayerController.isStreamExpiredError(error) &&
            streamRetryTrackId != trackId
        ) {
            streamRetryTrackId = trackId
            if (retryCurrentTrack(deleteLocalCache = false)) return
        }
        if (serviceAutoSkipRemaining > 0 &&
            PlayerController.isPerTrackPlaybackError(error)
        ) {
            val snap = queueStore.load()
            val badIndex = snap?.tracks?.indexOfFirst { it.id == trackId }
                ?.takeIf { it >= 0 } ?: snap?.index
            if (snap != null && badIndex != null) {
                // 从坏集往后跳，但快照先回滚到切集前的好集，
                // 跳成功后 advanceFromSnapshot 再推进到新集。
                revertSnapshotIfBad(trackId)
                advanceFromSnapshot(
                    1, autoAdvance = true,
                    skipsLeft = serviceAutoSkipRemaining - 1,
                    fromIndex = badIndex,
                )
                return
            }
        }
        player.playWhenReady = false
        revertSnapshotIfBad(trackId)
    }

    /** 快照当前集是坏集时回滚到切集前的快照。 */
    private fun revertSnapshotIfBad(badTrackId: Long?) {
        val before = snapshotBeforeAdvance ?: return
        val snap = queueStore.load() ?: return
        if (badTrackId != null && snap.current?.id == badTrackId &&
            before.current?.id != badTrackId
        ) {
            queueStore.save(before, durable = true)
        }
        snapshotBeforeAdvance = null
    }

    /**
     * 重解析当前集地址并从原位置重试。deleteLocalCache 时先删
     * 本地缓存强制走在线。返回是否已发起重试。
     */
    private fun retryCurrentTrack(deleteLocalCache: Boolean): Boolean {
        val player = exoPlayer ?: return false
        if (advancing) return false
        val snap = queueStore.load() ?: return false
        val trackId = player.currentMediaItem?.mediaId?.toLongOrNull()
            ?: return false
        val index = snap.tracks.indexOfFirst { it.id == trackId }
            .takeIf { it >= 0 } ?: return false
        val track = snap.tracks[index]
        val resume = player.currentPosition.coerceAtLeast(0)
        advancing = true
        val generation = playbackGeneration
        serviceScope.launch {
            try {
                val settings = SettingsStore(this@PlaybackService)
                if (deleteLocalCache) downloadStore.delete(track.id)
                val api = XimalayaApi(
                    cookieProvider = { CookieStore(this@PlaybackService).cookie },
                    qualityProvider = { settings.quality },
                )
                val url = try {
                    if (deleteLocalCache) resolveForPlayback { api.resolvePlayUrl(track) }
                    else downloadStore.localUri(track.id)
                        ?.takeIf { downloadStore.cachedQuality(track.id) == settings.quality }
                        ?: resolveForPlayback { api.resolvePlayUrl(track) }
                } catch (_: Exception) {
                    player.playWhenReady = false
                    revertSnapshotIfBad(track.id)
                    return@launch
                }
                if (playbackGeneration == generation) playResolvedTrack(snap, index, track, url, resume)
            } finally {
                advancing = false
                consumePendingDelta()
            }
        }
        return true
    }

    /** 把已解析地址的集装进播放器并起播，同步快照（commit）。 */
    private fun playResolvedTrack(
        snap: QueueSnapshot, index: Int, track: Track, url: String, resumeMs: Long,
    ) {
        val player = exoPlayer ?: return
        val albumTitle = track.albumTitle?.takeIf { it.isNotBlank() }
            ?: snap.albumTitle
        val cover = track.coverUrl?.takeIf { it.isNotBlank() } ?: snap.coverUrl
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(track.id.toString())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setDisplayTitle(track.title)
                    .setSubtitle(albumTitle.ifBlank { track.anchorName })
                    .setArtist(track.anchorName ?: albumTitle.ifBlank { null })
                    .setAlbumTitle(albumTitle.ifBlank { null })
                    .setAlbumArtist(track.anchorName)
                    .setArtworkUri(cover?.let { Uri.parse(it) })
                    .setExtras(Bundle().apply {
                        putLong("albumId", track.albumId)
                        putInt("durationSec", track.durationSec)
                    })
                    .setIsPlayable(true)
                    .build()
            )
            .build()
        queueStore.save(snap.copy(index = index), durable = true)
        // 历史等真起播再记（onIsPlayingChanged），快速连点不记中间集。
        pendingHistoryRecord = Triple(track, albumTitle, cover)
        // 跳过片头：后台切集起播位置在片头内直接跳过
        val startMs = applySkipIntro(
            resumeMs, track.durationSec * 1000L,
            SettingsStore(this).albumSkip(track.albumId).introSec,
        )
        player.setMediaItem(item, startMs)
        player.setPlaybackSpeed(PlaybackPrefs.loadSpeed(this, track.albumId))
        player.prepare()
        player.play()
        checkSleepDeadline()
    }

    /** 切集完成后执行排队的 delta（快速连点不丢）。 */
    private fun consumePendingDelta() {
        if (pendingDelta == 0) return
        val delta = pendingDelta
        val auto = pendingAutoAdvance
        pendingDelta = 0
        pendingAutoAdvance = false
        advanceFromSnapshot(delta, autoAdvance = auto)
    }

    /**
     * UI 不在时按队列快照切集：解析下一集地址（缓存优先、账号权限
     * 内）、必要时拉专辑下一页、更新快照与历史。自动下一集撞上
     * 付费/试听/下架集时最多跳 5 集，与 UI 层口径一致。
     * 切集进行中再收到切集请求时累积 delta，完成后一并执行。
     */
    private fun advanceFromSnapshot(
        delta: Int, autoAdvance: Boolean, skipsLeft: Int = 5,
        fromIndex: Int? = null,
    ) {
        if (advancing) {
            pendingDelta = accumulateDelta(pendingDelta, delta)
            pendingAutoAdvance = pendingAutoAdvance || autoAdvance
            return
        }
        val player = exoPlayer ?: return
        var snap = queueStore.load() ?: return
        val currentId = player.currentMediaItem?.mediaId?.toLongOrNull()
        // 跳过付费集时播放器还停在上一集，必须以被跳集为基准往后，
        // 不能按播放器当前集重算（会反复撞同一集）。
        val baseIndex = fromIndex ?: snap.tracks.indexOfFirst { it.id == currentId }
            .takeIf { it >= 0 } ?: snap.index
        if (snapshotBeforeAdvance == null) snapshotBeforeAdvance = snap
        advancing = true
        val generation = playbackGeneration
        serviceScope.launch {
            var handedOff = false
            try {
                var target = baseIndex + delta
                // 目标超出已加载队列且还有分页：逐页补到目标集为止
                // （快速连点 delta>1 时一页可能不够）。快照的
                // nextPage 已按窗口末尾对齐，补页不跳集。
                var pagesFetched = 0
                while (target >= snap.tracks.size && delta > 0 &&
                    snap.hasMore && snap.queueKind == QueueKind.ALBUM &&
                    snap.albumId > 0 && pagesFetched < 10
                ) {
                    pagesFetched++
                    val settings = SettingsStore(this@PlaybackService)
                    val api = XimalayaApi(
                        cookieProvider = { CookieStore(this@PlaybackService).cookie },
                        qualityProvider = { settings.quality },
                    )
                    val page = runCatching {
                        api.albumTracksPage(snap.albumId, page = snap.nextPage)
                    }.getOrNull()
                    if (page == null || page.tracks.isEmpty()) break
                    val merged = (snap.tracks + page.tracks).distinctBy { it.id }
                    if (merged.size == snap.tracks.size && !page.hasMore) break
                    snap = snap.copy(
                        tracks = merged, hasMore = page.hasMore,
                        nextPage = snap.nextPage + 1,
                    )
                    target = baseIndex + delta
                    if (!page.hasMore) break
                }
                val track = snap.tracks.getOrNull(target)
                if (track == null) {
                    if (autoAdvance) player.playWhenReady = false
                    snapshotBeforeAdvance = null
                    return@launch
                }
                val settings = SettingsStore(this@PlaybackService)
                val cookieStore = CookieStore(this@PlaybackService)
                val api = XimalayaApi(
                    cookieProvider = { cookieStore.cookie },
                    qualityProvider = { settings.quality },
                )
                val url = try {
                    val local = downloadStore.localUri(track.id)
                    when {
                        local == null -> resolveForPlayback { api.resolvePlayUrl(track) }
                        downloadStore.cachedQuality(track.id) == settings.quality -> local
                        else -> try {
                            api.resolvePlayUrl(track)
                        } catch (_: Exception) {
                            local
                        }
                    }
                } catch (e: Exception) {
                    if (playbackGeneration != generation) return@launch
                    if (autoAdvance && skipsLeft > 0 &&
                        PlayerController.isPerTrackBlock(e.message.orEmpty())
                    ) {
                        // 不把快照推进到付费集：只以它为基准往后跳
                        //（含拉下一页），成功起播后才落新集快照。
                        advancing = false
                        handedOff = true
                        advanceFromSnapshot(
                            1, autoAdvance = true, skipsLeft = skipsLeft - 1,
                            fromIndex = target,
                        )
                    } else {
                        player.playWhenReady = false
                        snapshotBeforeAdvance = null
                    }
                    return@launch
                }
                serviceAutoSkipRemaining = if (autoAdvance) skipsLeft else 0
                val resume = if (delta > 0 && autoAdvance) 0L
                    else historyStore.positionFor(track.id)
                if (playbackGeneration == generation) playResolvedTrack(snap, target, track, url, resume)
            } finally {
                if (!handedOff) {
                    advancing = false
                    consumePendingDelta()
                }
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 划掉任务且没在播：停服务释放通知/会话，别让空服务常驻；
        // 正在播则继续后台播放（Media3 官方口径）。
        if (exoPlayer?.playWhenReady != true) stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PlayerQueueBridge.rescheduleSleep = null
        PlayerQueueBridge.applyNotificationFocus = null
        PlayerQueueBridge.applyAudioEffect = null
        audioEffects?.release()
        audioEffects = null
        PlayerQueueBridge.onNextFallback = null
        PlayerQueueBridge.onPrevFallback = null
        PlayerQueueBridge.canNextFallback = null
        PlayerQueueBridge.canPrevFallback = null
        downloadStore.playbackChanged(null)
        serviceScope.cancel()
        handler.removeCallbacks(saveProgress)
        handler.removeCallbacks(sleepPause)
        persistPosition(durable = true)
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/** 快速连点切集的 delta 累积，钳制防连点几十下跳太远。 */
internal fun accumulateDelta(current: Int, delta: Int): Int =
    (current + delta).coerceIn(-20, 20)

/** UI 队列与播放服务的桥：系统媒体控件切集时回调 PlayerController。 */
object PlayerQueueBridge {
    @Volatile var uiVisible: (() -> Boolean)? = null
    @Volatile var onAutoAdvance: ((Long) -> Unit)? = null
    @Volatile var onEpisodeCount: ((Int) -> Unit)? = null
    @Volatile var onTimerStopped: (() -> Unit)? = null
    @Volatile var rescheduleSleep: (() -> Unit)? = null
    @Volatile var onNext: (() -> Unit)? = null
    @Volatile var onPrev: (() -> Unit)? = null
    @Volatile var canNext: (() -> Boolean)? = null
    @Volatile var canPrev: (() -> Boolean)? = null
    /** UI 不在时服务按队列快照切集的兜底（桥为空才用）。 */
    @Volatile var onNextFallback: (() -> Unit)? = null
    @Volatile var onPrevFallback: (() -> Unit)? = null
    @Volatile var canNextFallback: (() -> Boolean)? = null
    @Volatile var canPrevFallback: (() -> Boolean)? = null
    /** 设置页切换音效预设后通知服务即时套用到当前播放。 */
    @Volatile var applyAudioEffect: (() -> Unit)? = null
    @Volatile var applyNotificationFocus: ((Boolean) -> Unit)? = null
}

/**
 * 队列在 UI 层逐集解析地址，ExoPlayer 里永远只有当前一集；
 * 不包装的话通知/超级岛/锁屏的上一集下一集是灰的或点了没反应。
 */
@UnstableApi
private class QueueForwardingPlayer(
    player: Player,
    private val onPlayRequested: () -> Boolean,
) : ForwardingPlayer(player) {
    override fun play() {
        // ENDED/出错态先经服务处理（回开头/重解析），其余默认。
        if (!onPlayRequested()) super.play()
    }

    override fun getAvailableCommands(): Player.Commands =
        super.getAvailableCommands().buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .build()

    override fun isCommandAvailable(command: Int): Boolean = when (command) {
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
            PlayerQueueBridge.canNext?.invoke()
                ?: PlayerQueueBridge.canNextFallback?.invoke()
                ?: super.isCommandAvailable(command)
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
            PlayerQueueBridge.canPrev?.invoke()
                ?: PlayerQueueBridge.canPrevFallback?.invoke()
                ?: super.isCommandAvailable(command)
        else -> super.isCommandAvailable(command)
    }

    override fun hasNextMediaItem(): Boolean =
        PlayerQueueBridge.canNext?.invoke()
            ?: PlayerQueueBridge.canNextFallback?.invoke()
            ?: super.hasNextMediaItem()

    override fun hasPreviousMediaItem(): Boolean =
        PlayerQueueBridge.canPrev?.invoke()
            ?: PlayerQueueBridge.canPrevFallback?.invoke()
            ?: super.hasPreviousMediaItem()

    override fun seekToNext() {
        (PlayerQueueBridge.onNext ?: PlayerQueueBridge.onNextFallback)?.invoke()
    }
    override fun seekToNextMediaItem() = seekToNext()
    override fun seekToPrevious() {
        (PlayerQueueBridge.onPrev ?: PlayerQueueBridge.onPrevFallback)?.invoke()
    }
    override fun seekToPreviousMediaItem() = seekToPrevious()
}
