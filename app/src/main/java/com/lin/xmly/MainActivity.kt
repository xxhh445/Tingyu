package com.lin.xmly

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.animation.AnimatedVisibility

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lin.xmly.api.Album
import com.lin.xmly.api.Track
import com.lin.xmly.api.XimalayaApi
import com.lin.xmly.api.Anchor
import com.lin.xmly.api.CloudHistoryItem
import com.lin.xmly.api.CurrentUserResult
import com.lin.xmly.api.QrLoginSession
import com.lin.xmly.api.UserProfile
import com.lin.xmly.data.CookieStore
import com.lin.xmly.data.checkSavedSession
import com.lin.xmly.data.DownloadStore
import com.lin.xmly.data.ThemeMode
import com.lin.xmly.data.ThemeStore
import com.lin.xmly.data.HistoryItem
import com.lin.xmly.data.LaunchReporter
import com.lin.xmly.data.HistoryStore
import com.lin.xmly.data.Playlist
import com.lin.xmly.data.PlaylistStore
import com.lin.xmly.data.ProgressWritebackManager
import com.lin.xmly.data.QueueKind
import com.lin.xmly.data.QueueStore
import com.lin.xmly.data.SearchHistoryStore
import com.lin.xmly.data.AlbumSkip
import com.lin.xmly.data.SettingsStore
import com.lin.xmly.feedback.DiagnosticsLog
import com.lin.xmly.feedback.FeedbackClient
import com.lin.xmly.feedback.collectDiagnostics
import com.lin.xmly.player.PlayerController
import com.lin.xmly.update.UpdateCheckOverlay
import com.lin.xmly.ui.AlbumScreen
import com.lin.xmly.ui.CommentsScreen
import com.lin.xmly.ui.HomeScreen
import com.lin.xmly.ui.PlaybackDock
import com.lin.xmly.ui.pressClickable
import com.lin.xmly.ui.AddToPlaylistOverlay
import com.lin.xmly.ui.MineScreen
import com.lin.xmly.ui.OfficialLogin
import com.lin.xmly.ui.OfficialSubscription
import com.lin.xmly.ui.WebLoginMethod
import com.lin.xmly.ui.PlayerScreen
import com.lin.xmly.ui.PlaylistDetailScreen
import com.lin.xmly.ui.AboutScreen
import com.lin.xmly.ui.DonateScreen
import com.lin.xmly.ui.FeedbackScreen
import com.lin.xmly.ui.SettingsScreen
import com.lin.xmly.ui.RouteMotion
import com.lin.xmly.ui.RouteTransition
import com.lin.xmly.ui.XmlyMotion
import com.lin.xmly.ui.SubscriptionScreen
import com.lin.xmly.api.Category
import com.lin.xmly.ui.XmlyColors
import com.lin.xmly.ui.XmlyRadius
import com.lin.xmly.ui.XmlyTheme
import com.lin.xmly.ui.XmlyType
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text

class MainActivity : ComponentActivity() {
    private lateinit var player: PlayerController
    /** AppRoot 注册：切回前台时重同步云端进度（节流在 AppRoot 内）。 */
    internal var foregroundSync: (() -> Unit)? = null

    override fun onResume() {
        super.onResume()
        foregroundSync?.invoke()
    }

    override fun onStart() {
        super.onStart()
        if (::player.isInitialized) player.setUiActive(true)
    }

    override fun onStop() {
        // 后台停止界面轮询，播放服务仍会保存断点。
        if (::player.isInitialized) player.setUiActive(false)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ->
                com.lin.xmly.ui.trimCoverCache(0L)
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ->
                com.lin.xmly.ui.trimCoverCache(12L * 1024 * 1024)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settingsStore = SettingsStore(this)
        // 诊断日志开关默认关：关时不记录、不生成日志文件（旧残留清掉）；
        // 用户遇 Bug 打开后复现，提交反馈自动附带本次日志。
        DiagnosticsLog.init(this, settingsStore.diagnosticsLogEnabled)
        DiagnosticsLog.record("启动", "App 冷启动")
        // 媒体通知/超级岛需要通知权限（Android 13+ 运行时申请）；
        // 不申请的话后台播放没有通知卡，岛上也不会出现。
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val cookieStore = CookieStore(this)
        val historyStore = HistoryStore(this)
        val themeStore = ThemeStore(this)
        val searchHistoryStore = SearchHistoryStore(this)
        val playlistStore = PlaylistStore(this)
        val downloadStore = DownloadStore.get(this)
        val api = XimalayaApi(
            cookieProvider = { cookieStore.cookie },
            qualityProvider = { settingsStore.quality },
            deviceIdProvider = { settingsStore.progressSyncDeviceId },
        )
        // 进度回写管理器（默认开）：界面与后台服务共用同一队列文件，
        // 开关关时不入队、不发请求。
        val progressWriteback = ProgressWritebackManager(
            context = this,
            apiProvider = { api },
            settingsStore = settingsStore,
            cookieStore = cookieStore,
        )
        val packageInfo = runCatching {
            packageManager.getPackageInfo(packageName, 0)
        }.getOrNull()
        val appVersionName = packageInfo?.versionName.orEmpty()
        val appVersionCode = packageInfo?.longVersionCode ?: 0L
        // 启动上报：冷启动报一次匿名 install_id + 版本 + 机型统计使用人数，
        // 失败静默不打扰（LaunchReporter 内部吞错）。用进程级静态标记判重：
        // savedInstanceState 在进程被杀后恢复时非空、会漏报冷启动，
        // 静态标记随进程生灭，旋转/重建不重复、真冷启动必报。
        if (!launchReported) {
            launchReported = true
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                LaunchReporter.report(
                    installId = settingsStore.feedbackInstallId,
                    versionName = appVersionName,
                    versionCode = appVersionCode,
                    model = android.os.Build.MODEL.orEmpty(),
                )
            }
        }
        player = PlayerController(this)
        // 离线缓存优先：命中本地文件直接播，断网也能听
        player.resolveUrl = { track ->
            val local = downloadStore.localUri(track.id)
            when {
                local == null -> api.resolvePlayUrl(track)
                downloadStore.cachedQuality(track.id) == settingsStore.quality -> local
                // 缓存是旧音质档：优先在线新档，断网/失败再兜底旧缓存。
                else -> try {
                    api.resolvePlayUrl(track)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    local
                }
            }
        }
        player.resumePositionFor = { track -> historyStore.positionFor(track.id) }
        player.onTrackStarted = { track, albumTitle, cover ->
            historyStore.record(track, albumTitle, cover)
        }
        // 播放中的周期写入统一由 PlaybackService 处理，避免两条路径重复写历史和上报。
        player.onPositionFlush = { track, position ->
            // 暂停/seek/切集同步落盘，覆盖更新杀进程不丢断点。
            // upsert：解析期间 flush 时记录可能还没建，不能丢。
            historyStore.upsertPosition(
                track, player.currentAlbumTitle, player.currentCoverUrl,
                position, durable = true,
            )
            progressWriteback.onFlush(
                track, player.currentAlbumTitle, player.currentCoverUrl, position,
            )
        }
        // 冷启动恢复态位置对齐历史断点（resumePositionFor 刚接好）。
        player.applyRestoredBreakpoint()
        player.onCachedFileError = { track -> downloadStore.delete(track.id) }
        player.onReadingSeek = { id, ms ->
            com.lin.xmly.transcript.TranscriptStore.playbackProgress(id, ms, seek = true)
        }
        setContent {
            var themeMode by remember { mutableStateOf(themeStore.mode) }
            val dark = when (themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            // 状态栏图标随深浅切换，避免深色底上黑图标看不见
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.runtime.SideEffect {
                val window = (view.context as? android.app.Activity)?.window
                if (window != null) {
                    val controller = androidx.core.view.WindowCompat
                        .getInsetsController(window, view)
                    controller.isAppearanceLightStatusBars = !dark
                    controller.isAppearanceLightNavigationBars = !dark
                }
            }
            XmlyTheme(dark = dark) {
                AppRoot(api, cookieStore, historyStore, player, themeMode,
                    onThemeMode = { themeMode = it; themeStore.mode = it },
                    downloadStore = downloadStore,
                    settingsStore = settingsStore,
                    progressWriteback = progressWriteback,
                    searchHistoryStore = searchHistoryStore,
                    playlistStore = playlistStore,
                    appVersionName = appVersionName,
                    appVersionCode = appVersionCode,
                    appUpdateTimeMs = packageInfo?.lastUpdateTime ?: 0L)
            }
        }
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    private companion object {
        /** 进程级启动上报标记：本进程只报一次，进程重启自动重置。 */
        @Volatile var launchReported = false
    }
}

private sealed interface Route {
    data object Home : Route
    data object Subscriptions : Route
    data object Mine : Route
    data class AlbumDetail(val album: Album, val returnTo: Route = Home) : Route
    data class Player(val returnTo: Route = Home) : Route
    data object Settings : Route
    data object About : Route
    data object Donate : Route
    /** 反馈页：Bug 提交 + 我的反馈进度合并一页，returnTo 是返回落点（设置/关于）。 */
    data class Feedback(val returnTo: Route = Settings) : Route
    /** 评论：albumId/trackId 二选一，returnTo 是返回落点。 */
    data class Comments(val title: String, val albumId: Long?, val trackId: Long?, val returnTo: Route) : Route
    /** 播放列表详情：只存 id，内容从 PlaylistStore 现读，改名/删集即时反映。 */
    data class PlaylistDetail(val playlistId: Long) : Route
}

/** 设置页回写状态文案：待同步/失败原因/上次成功，如实显示。 */
private fun progressWritebackStatusText(manager: ProgressWritebackManager?): String {
    val status = manager?.status()
        ?: return "已打开：播放进度会同步回官方云端历史"
    return when {
        status.lastError != null && status.pendingCount > 0 ->
            "待同步 ${status.pendingCount} 条 · 上次失败：${status.lastError}"
        status.pendingCount > 0 ->
            "待同步 ${status.pendingCount} 条，联网后自动上报"
        status.lastSuccessAtMs > 0 -> {
            val time = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                .format(java.util.Date(status.lastSuccessAtMs))
            "已同步到官方云端历史 · 上次 $time"
        }
        else -> "已打开：播放进度会同步回官方云端历史"
    }
}

private fun routeLabel(route: Route): String = when (route) {
    Route.Home -> "首页"
    Route.Subscriptions -> "订阅"
    Route.Mine -> "我的"
    is Route.AlbumDetail -> "专辑页"
    is Route.Player -> "播放页"
    Route.Settings -> "设置"
    Route.About -> "关于"
    Route.Donate -> "赞赏"
    is Route.Feedback -> "Bug 反馈"
    is Route.Comments -> "评论页"
    is Route.PlaylistDetail -> "播放列表"
}

@Composable
internal fun AppRoot(
    api: XimalayaApi, cookieStore: CookieStore, historyStore: HistoryStore, player: PlayerController,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeMode: ((ThemeMode) -> Unit)? = null,
    downloadStore: DownloadStore? = null,
    settingsStore: SettingsStore? = null,
    progressWriteback: ProgressWritebackManager? = null,
    searchHistoryStore: SearchHistoryStore? = null,
    playlistStore: PlaylistStore? = null,
    appVersionName: String = "",
    appVersionCode: Long = 0,
    appUpdatedAt: String = "",
    appUpdateTimeMs: Long = 0L,
) {
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf<Route>(Route.Home) }
    val libraryState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var tab by remember { mutableIntStateOf(0) }
    // 反馈附带「出问题时所在页面」：记最后一个非设置页
    var feedbackPage by remember { mutableStateOf("首页") }
    val appContext = androidx.compose.ui.platform.LocalContext.current
    // 页面转场方向（Motion.kt）：跳转时先定方向再换 route，
    // AnimatedContent 按导航方向选用转场。
    var routeMotion by remember { mutableStateOf(RouteMotion.Fade) }
    fun navigate(to: Route, motion: RouteMotion) {
        routeMotion = motion
        route = to
        val label = routeLabel(to)
        DiagnosticsLog.record("页面", label)
        if (to != Route.Settings && to !is Route.Feedback) feedbackPage = label
        // 底栏高亮跟随落点，别从订阅开专辑返回后还亮着订阅却在首页。
        tab = when (to) {
            Route.Home -> 0
            Route.Subscriptions -> 1
            Route.Mine, Route.Settings, Route.About, Route.Donate, is Route.Feedback, is Route.PlaylistDetail -> 2
            is Route.AlbumDetail -> when (to.returnTo) {
                Route.Subscriptions -> 1
                Route.Mine -> 2
                else -> tab
            }
            else -> tab
        }
    }
    // 系统返回与界面返回同动画：播放器收起、专辑页退回来源页
    BackHandler(enabled = route is Route.Player) {
        navigate((route as Route.Player).returnTo, RouteMotion.PlayerCollapse)
    }
    BackHandler(enabled = route is Route.AlbumDetail) {
        navigate((route as Route.AlbumDetail).returnTo, RouteMotion.Pop)
    }
    BackHandler(enabled = route == Route.Settings) {
        navigate(Route.Mine, RouteMotion.Pop)
    }
    BackHandler(enabled = route == Route.About) {
        navigate(Route.Settings, RouteMotion.Pop)
    }
    BackHandler(enabled = route == Route.Donate) {
        navigate(Route.Settings, RouteMotion.Pop)
    }
    BackHandler(enabled = route is Route.Feedback) {
        navigate((route as Route.Feedback).returnTo, RouteMotion.Pop)
    }
    BackHandler(enabled = route is Route.Comments) {
        navigate((route as Route.Comments).returnTo, RouteMotion.Pop)
    }
    BackHandler(enabled = route is Route.PlaylistDetail) {
        navigate(Route.Mine, RouteMotion.Pop)
    }

    // 首页真推荐流/真分类：启动拉 guessYouLike + allCategory，
    // 不再用写死示例专辑（2026-12-26 lin 批准真推荐流替示例精选）。
    var albums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var recommendedAlbums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var homeCategories by remember { mutableStateOf<List<Category>>(emptyList()) }
    var homeFeedTitle by remember { mutableStateOf("为你推荐") }
    var homeLoading by remember { mutableStateOf(true) }
    var homeMessage by remember { mutableStateOf<String?>(null) }

    var detailAlbum by remember { mutableStateOf<Album?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var detailLoading by remember { mutableStateOf(false) }
    var detailMessage by remember { mutableStateOf<String?>(null) }

    var cookieDraft by remember { mutableStateOf("") }
    var cookieValidating by remember { mutableStateOf(false) }
    var mineMessage by remember { mutableStateOf<String?>(null) }
    var loggedIn by remember { mutableStateOf(cookieStore.isLoggedIn) }
    var profile by remember { mutableStateOf<UserProfile?>(null) }
    var subscriptions by remember { mutableStateOf<List<Album>>(emptyList()) }
    var likedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var following by remember { mutableStateOf<List<Anchor>>(emptyList()) }
    var history by remember { mutableStateOf(historyStore.list()) }
    // 先用上次同步的云端缓存垫底：更新/重开后网络还没回来时
    // 继续收听也不空白/不回退，同步成功后再刷新成最新。
    var cloudHistory by remember {
        mutableStateOf(
            if (cookieStore.isLoggedIn) historyStore.cloudHistoryCache() else emptyList()
        )
    }
    var lastAccountSyncAt by remember { mutableStateOf(0L) }
    var cloudHistoryMessage by remember { mutableStateOf<String?>(null) }
    var syncing by remember { mutableStateOf(false) }
    var subscriptionMessage by remember { mutableStateOf<String?>(null) }
    var subscriptionAlbum by remember { mutableStateOf<Album?>(null) }
    var checkingSubscription by remember { mutableStateOf<Long?>(null) }
    var qrSession by remember { mutableStateOf<QrLoginSession?>(null) }
    var qrMessage by remember { mutableStateOf<String?>(null) }
    var qrExpired by remember { mutableStateOf(false) }
    var webLogin by remember { mutableStateOf<WebLoginMethod?>(null) }
    var cookieValidationGeneration by remember { mutableIntStateOf(0) }
    var detailPage by remember { mutableIntStateOf(1) }
    var canLoadMoreTracks by remember { mutableStateOf(false) }
    // 播放队列分页状态：与专辑页 tracks 分开，历史单集也能补齐同专辑队列，
    // 且播到已加载末尾时自动接下一页，不在分页边界断掉上一/下一集。
    var queueAlbumId by remember { mutableStateOf(0L) }
    var queueNextPage by remember { mutableIntStateOf(2) }
    var queueHasMore by remember { mutableStateOf(false) }
    var queuePageLoading by remember { mutableStateOf(false) }
    var queueGeneration by remember { mutableIntStateOf(0) }
    // 异步代次：慢响应不能盖掉用户已经切走的新页面/新搜索/新登录态。
    var searchGeneration by remember { mutableIntStateOf(0) }
    var detailGeneration by remember { mutableIntStateOf(0) }
    var commentsGeneration by remember { mutableIntStateOf(0) }
    var syncGeneration by remember { mutableIntStateOf(0) }
    var qrGeneration by remember { mutableIntStateOf(0) }
    var homeKeyword by remember { mutableStateOf("") }
    var searchHistory by remember {
        mutableStateOf(searchHistoryStore?.list() ?: emptyList())
    }
    var homeChannel by remember { mutableIntStateOf(0) }
    var manualUpdateCheck by remember { mutableIntStateOf(0) }
    // 播放列表（本机）：列表快照 + 加入弹层的目标曲目
    var playlistRevision by remember { mutableIntStateOf(0) }
    val playlists by remember(playlistStore) {
        androidx.compose.runtime.derivedStateOf {
            playlistRevision
            playlistStore?.list().orEmpty()
        }
    }
    var addToPlaylistTrack by remember { mutableStateOf<Track?>(null) }
    var addToPlaylistAlbumTitle by remember { mutableStateOf<String?>(null) }
    var addToPlaylistCover by remember { mutableStateOf<String?>(null) }
    var playlistMessage by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = addToPlaylistTrack != null) {
        addToPlaylistTrack = null
        playlistMessage = null
    }
    var playRequestGeneration by remember { mutableIntStateOf(0) }
    var bottomOverlayHeight by remember { mutableStateOf(190.dp) }
    // 全局错误提示（顶部条，自动消失）：播放/缓存/补队列失败无论用户
    // 在哪一页都看得见，不再只写首页 homeMessage 或「我的」downloadError。
    var globalMessage by remember { mutableStateOf<String?>(null) }
    var globalMessageSeq by remember { mutableIntStateOf(0) }
    fun showGlobalError(message: String) {
        if (message.isBlank()) return
        globalMessage = message
        globalMessageSeq++
    }
    androidx.compose.runtime.LaunchedEffect(globalMessageSeq) {
        if (globalMessageSeq > 0) {
            delay(4_000)
            globalMessage = null
        }
    }
    // 缓存失败经 DownloadStore.lastError 暴露：转成全局提示，
    // 在专辑页/播放页点缓存失败也能当场看到原因。
    val downloadError = downloadStore?.lastError
    androidx.compose.runtime.LaunchedEffect(downloadError) {
        if (!downloadError.isNullOrBlank()) {
            showGlobalError("缓存失败：$downloadError")
        }
    }
    // 分类还没拉回时点了占位频道：记下待切换频道，分类到达后执行，
    // 不以 albums 是否为空为条件（推荐已显示时点占位频道曾卡死）。
    var pendingChannel by remember { mutableStateOf<Int?>(null) }
    var homeFeedGeneration by remember { mutableIntStateOf(0) }
    // 首页分页（推荐/分类/搜索共用当前列表状态，推荐另存缓存分页）：
    // api 已有带 hasMore 的 AlbumPage 函数，按服务端 hasMore 加载更多。
    var homePage by remember { mutableIntStateOf(1) }
    var homeHasMore by remember { mutableStateOf(false) }
    var homeLoadMoreLoading by remember { mutableStateOf(false) }
    var recommendedPage by remember { mutableIntStateOf(1) }
    var recommendedHasMore by remember { mutableStateOf(false) }
    var activeSearchKeyword by remember { mutableStateOf("") }

    /**
     * 清账号相关数据（退出/明确登录失效/换账号共用）：订阅/喜欢/关注/
     * 云端历史（含本机缓存）/推荐缓存一并清，订阅页与继续收听不再
     * 显示旧账号内容。同步异常不走这里——异常不清数据、不假退出。
     */
    fun clearAccountData() {
        // 待回写队列是旧账号进度，换账号/退出必须清，不能写进新账号。
        progressWriteback?.clearForAccountChange()
        subscriptions = emptyList()
        likedTracks = emptyList()
        following = emptyList()
        cloudHistory = emptyList()
        cloudHistoryMessage = null
        subscriptionMessage = null
        subscriptionAlbum = null
        checkingSubscription = null
        historyStore.clearCloudHistory()
        recommendedAlbums = emptyList()
        recommendedPage = 1
        recommendedHasMore = false
        if (homeChannel == 0 && homeKeyword.isBlank()) {
            albums = emptyList()
            homeFeedTitle = "为你推荐"
            homePage = 1
            homeHasMore = false
            homeLoadMoreLoading = false
        }
    }

    var audioQuality by remember {
        mutableStateOf(settingsStore?.quality ?: com.lin.xmly.data.AudioQuality.HIGH)
    }
    var duckNotifications by remember { mutableStateOf(settingsStore?.duckNotifications ?: false) }
    var audioEffect by remember {
        mutableStateOf(
            settingsStore?.audioEffect ?: com.lin.xmly.data.AudioEffectPreset.OFF
        )
    }
    // 跳过片头/片尾每本专辑独立（播放页设置）：按当前集 albumId 读，
    // 切到别的书自动换成那本书的值；保存只写当前专辑。
    val currentAlbumId = player.currentTrack?.albumId ?: 0L
    var albumSkip by remember(currentAlbumId) {
        mutableStateOf(settingsStore?.albumSkip(currentAlbumId) ?: AlbumSkip())
    }
    // 诊断日志开关（默认关）：设置页与反馈页共用同一状态，切换即持久化
    // 并同步 DiagnosticsLog（开=清旧开始记录，关=停记并删日志）。
    var diagnosticsLogEnabled by remember {
        mutableStateOf(settingsStore?.diagnosticsLogEnabled ?: DiagnosticsLog.enabled)
    }
    fun setDiagnosticsLogEnabled(value: Boolean) {
        diagnosticsLogEnabled = value
        settingsStore?.diagnosticsLogEnabled = value
        DiagnosticsLog.setEnabled(value)
    }
    // 进度回写开关（默认开）：打开立刻把当前进度入队并补报积压，
    // 状态行如实显示待同步/已同步/失败；关掉停止上报，只存本机。
    var cloudWritebackEnabled by remember {
        mutableStateOf(settingsStore?.cloudProgressWritebackEnabled ?: true)
    }
    var cloudWritebackStatus by remember { mutableStateOf("") }
    fun refreshCloudWritebackStatus() {
        cloudWritebackStatus = if (cloudWritebackEnabled && !loggedIn) {
            "已打开，登录后播放进度会自动同步到官方"
        } else {
            progressWritebackStatusText(progressWriteback)
        }
    }
    fun setCloudWritebackEnabled(value: Boolean) {
        cloudWritebackEnabled = value
        settingsStore?.cloudProgressWritebackEnabled = value
        if (value) {
            player.currentTrack?.let { track ->
                progressWriteback?.onFlush(
                    track, player.currentAlbumTitle, player.currentCoverUrl,
                    player.positionMs,
                )
            }
            progressWriteback?.kick(clearCooldown = true)
        }
        refreshCloudWritebackStatus()
    }
    // 进设置页时刷新一次状态（后台服务可能刚同步成功/失败）。
    androidx.compose.runtime.LaunchedEffect(route) {
        if (route == Route.Settings) refreshCloudWritebackStatus()
    }
    var comments by remember { mutableStateOf<List<com.lin.xmly.api.CommentItem>>(emptyList()) }
    var commentsTotal by remember { mutableIntStateOf(0) }
    var commentsLoading by remember { mutableStateOf(false) }
    var commentsMessage by remember { mutableStateOf<String?>(null) }
    var commentsPage by remember { mutableIntStateOf(1) }
    var commentsHasMore by remember { mutableStateOf(false) }
    fun loadComments(target: Route.Comments, page: Int) {
        // 同步置位防重入：旧版在协程里才置 loading，连点加载更多会
        // 在置位前重复发请求；第一页同步重置全部评论状态，
        // 不让上一专辑/单集的总数、页码、hasMore 闪现在新评论页。
        if (page > 1 && commentsLoading) return
        val generation = if (page == 1) ++commentsGeneration else commentsGeneration
        commentsLoading = true
        if (page == 1) {
            comments = emptyList()
            commentsTotal = 0
            commentsPage = 1
            commentsHasMore = false
            commentsMessage = null
        }
        scope.launch {
            runCatching {
                when {
                    target.trackId != null -> api.trackComments(target.trackId, page)
                    target.albumId != null -> api.albumComments(target.albumId, page)
                    else -> throw IllegalStateException("没有可看评论的内容")
                }
            }.onSuccess { result ->
                if (generation != commentsGeneration) return@onSuccess
                comments = if (page == 1) result.comments
                    else (comments + result.comments).distinctBy { it.id }
                commentsTotal = result.total
                commentsHasMore = result.hasMore
                commentsPage = page
                if (comments.isEmpty()) commentsMessage = null
            }.onFailure {
                if (generation == commentsGeneration) {
                    commentsMessage = it.message ?: "评论加载失败，稍后再试"
                }
            }
            if (generation == commentsGeneration) commentsLoading = false
        }
    }

    fun openComments(title: String, albumId: Long?, trackId: Long?, returnTo: Route) {
        val target = Route.Comments(title, albumId, trackId, returnTo)
        // 先同步重置评论状态再切页，新评论页第一帧就是空+加载中，
        // 不闪上一专辑/单集的评论与总数。
        loadComments(target, 1)
        navigate(target, RouteMotion.Push)
    }

    fun toggleDownload(track: Track, albumTitle: String, cover: String?) {
        val store = downloadStore ?: return
        when {
            store.isDownloading(track.id) -> store.cancel(track.id)
            store.isCached(track.id) -> store.delete(track.id)
            else -> store.download(track, albumTitle, cover) { api.resolvePlayUrl(it) }
        }
    }

    var batchDownloadBusy by remember { mutableStateOf(false) }

    /**
     * 批量缓存专辑页已加载的集：已缓存/下载中跳过；每集仍经
     * resolvePlayUrl 按账号权限解析，无权限/试听集自动跳过，
     * 不缓存试听片段。并发仍由 DownloadStore 限 2，完成后汇总一次。
     */
    fun batchDownloadLoaded(albumTitle: String, cover: String?, selected: Set<Long>) {
        val store = downloadStore ?: return
        if (batchDownloadBusy) return
        val loaded = tracks.filter { it.id in selected }.distinctBy { it.id }
        val candidates = loaded.filterNot {
            store.isCached(it.id) || store.isDownloading(it.id)
        }
        if (candidates.isEmpty()) {
            showGlobalError(
                if (loaded.isEmpty()) "还没有加载到节目，先等曲目加载完"
                else "已加载的 ${loaded.size} 集都已缓存或正在缓存"
            )
            return
        }
        batchDownloadBusy = true
        showGlobalError("开始批量缓存 ${candidates.size} 集，无权限集会自动跳过")
        var remaining = candidates.size
        var succeeded = 0
        var unauthorized = 0
        var full = 0
        var failed = 0
        var cancelled = 0
        candidates.forEach { track ->
            store.download(
                track, albumTitle, cover,
                reportError = false,
                onFinished = { ok, error ->
                    when {
                        ok -> succeeded++
                        error is kotlinx.coroutines.CancellationException -> cancelled++
                        error is com.lin.xmly.data.CacheFull -> full++
                        com.lin.xmly.data.BatchCachePolicy.isUnauthorized(error) ->
                            unauthorized++
                        else -> failed++
                    }
                    remaining--
                    if (remaining == 0) {
                        batchDownloadBusy = false
                        val parts = mutableListOf("批量缓存完成：成功 $succeeded 集")
                        if (unauthorized > 0) parts += "无权限跳过 $unauthorized 集"
                        if (full > 0) parts += "缓存空间不足 $full 集"
                        if (failed > 0) parts += "失败 $failed 集"
                        if (cancelled > 0) parts += "取消 $cancelled 集"
                        showGlobalError(parts.joinToString("，"))
                    }
                },
            ) { api.resolvePlayUrl(it) }
        }
    }

    player.onError = { showGlobalError(it) }

    fun loadNextQueuePage() {
        if (queuePageLoading || !queueHasMore || queueAlbumId <= 0) return
        val generation = queueGeneration
        val albumId = queueAlbumId
        val page = queueNextPage
        queuePageLoading = true
        scope.launch {
            var more: com.lin.xmly.api.AlbumTracksPage? = null
            var failure: Throwable? = null
            // 瞬时网络抖动自动重试一次；仍失败保留 hasMore，用户再点
            // 下一集还能重试，不能把队列永久判死。
            for (attempt in 0..1) {
                val result = runCatching { api.albumTracksPage(albumId, page = page) }
                more = result.getOrNull()
                failure = result.exceptionOrNull()
                if (more != null) break
                if (attempt == 0) delay(600)
            }
            if (generation == queueGeneration) {
                if (more != null && player.currentTrack?.albumId == albumId) {
                    queueNextPage = page + 1
                    // 服务端每页上限 30 集且自带 hasMore，不能按满页条数猜。
                    queueHasMore = more.hasMore
                    player.appendQueue(more.tracks, queueHasMore, nextPage = page + 1)
                } else if (more == null) {
                    showGlobalError(
                        "下一页节目加载失败：${failure?.message ?: "检查网络后点下一集重试"}"
                    )
                    // 清掉排队的切集意图：不清的话重试成功会多跳一集。
                    player.clearPendingSkip()
                    player.setQueueAvailability(hasMore = true)
                }
                queuePageLoading = false
            }
        }
    }
    player.onQueueNearEnd = { loadNextQueuePage() }

    fun startQueue(
        tracks: List<Track>,
        index: Int,
        albumId: Long,
        albumTitle: String,
        cover: String?,
        nextPage: Int,
        hasMore: Boolean,
        contextLoading: Boolean = false,
        startPositionMs: Long? = null,
        queueKind: QueueKind? = null,
        playlistId: Long = 0,
    ) {
        val effectiveKind = queueKind ?: QueueKind.infer(albumId, tracks.size)
        // 点的正是当前正在播/暂停的同一集：只切换播放/暂停并保持位置，
        // 不重新起播倒退到断点/开头。队列上下文不同（专辑↔播放列表）
        // 且新队列是完整列表时把队列接过去，位置仍不动；单集列表
        // 不接，避免把已有完整队列截断成一集。
        val selected = tracks.getOrNull(index)
        if (selected != null && selected.id == player.currentTrack?.id) {
            if (tracks.size > 1 &&
                (albumId != queueAlbumId || tracks.size >= player.queueSize)
            ) {
                queueGeneration++
                playRequestGeneration++
                queueAlbumId = albumId
                queueNextPage = nextPage
                queueHasMore = hasMore
                queuePageLoading = false
                if (player.attachQueue(tracks, selected.id, hasMore, nextPage = nextPage)) {
                    // attachQueue 默认把来源定为专辑，播放列表上下文要纠正，
                    // 否则快照 kind 错、冷启动恢复会误补专辑队列。
                    player.setQueueKind(effectiveKind, playlistId)
                } else {
                    queueHasMore = false
                    player.setQueueAvailability(contextLoading = false, hasMore = false)
                }
            }
            player.toggle()
            return
        }
        queueGeneration++
        playRequestGeneration++
        queueAlbumId = albumId
        queueNextPage = nextPage
        queueHasMore = hasMore
        queuePageLoading = false
        player.playQueue(
            tracks, index, albumTitle, cover,
            contextLoading = contextLoading, hasMore = hasMore,
            startPositionMs = startPositionMs,
            albumId = albumId, nextPage = nextPage,
            queueKind = effectiveKind, playlistId = playlistId,
        )
    }

    fun refreshPlaylists() {
        playlistRevision++
    }

    /**
     * 播放列表连播：整个列表就是队列（跨专辑），上一/下一集与
     * 播完自动下一集走现有队列逻辑；albumId 传 0 不触发专辑分页补齐。
     */
    fun playPlaylist(playlist: Playlist, startIndex: Int, shuffle: Boolean) {
        val items = playlist.items
        if (items.isEmpty()) return
        val ordered = if (shuffle) items.shuffled() else items
        val index = if (shuffle) 0 else startIndex.coerceIn(0, ordered.lastIndex)
        val first = ordered[index].track
        startQueue(
            ordered.map { it.track }, index, albumId = 0,
            albumTitle = first.albumTitle ?: playlist.name,
            cover = first.coverUrl,
            nextPage = 1, hasMore = false,
            queueKind = QueueKind.PLAYLIST, playlistId = playlist.id,
        )
        history = historyStore.list()
    }

    fun openAddToPlaylist(track: Track, albumTitle: String?, cover: String?) {
        addToPlaylistTrack = track
        addToPlaylistAlbumTitle = albumTitle
        addToPlaylistCover = cover
        playlistMessage = null
        refreshPlaylists()
    }

    /**
     * 历史/继续收听/喜欢/缓存都是单集入口：先立即播当前集，再后台按
     * albumId 分页定位这一集并接回完整队列。旧版只传单集，播放页
     * 上一/下一集永远无反应。
     */
    fun playTrackInAlbum(
        track: Track,
        albumTitle: String,
        cover: String?,
        startPlayback: Boolean = true,
        startPositionMs: Long? = null,
        // 冷启动恢复补队列时传入快照已有队列：合并而非截断；
        // 补队列失败时保留已有 hasMore/nextPage，不把队列判死。
        mergeExistingTracks: List<Track> = emptyList(),
        preservedHasMore: Boolean = false,
        preservedNextPage: Int = 2,
    ) {
        // 点当前正在播/暂停的同一集：切换播放/暂停、保持位置，
        // 不按卡片断点倒退重播（卡片断点可能比当前位置旧）。
        if (startPlayback && player.currentTrack?.id == track.id) {
            player.toggle()
            return
        }
        val detail = detailAlbum
        if (startPlayback && track.albumId > 0 && detail?.id == track.albumId) {
            val index = tracks.indexOfFirst { it.id == track.id }
            if (index >= 0) {
                startQueue(
                    tracks, index, track.albumId, albumTitle, cover,
                    nextPage = detailPage + 1, hasMore = canLoadMoreTracks,
                    startPositionMs = startPositionMs,
                )
                return
            }
        }
        if (startPlayback) {
            startQueue(
                listOf(track), 0, track.albumId, albumTitle, cover,
                nextPage = 1, hasMore = false, contextLoading = track.albumId > 0,
                startPositionMs = startPositionMs,
            )
        } else {
            // 从仍在运行的播放服务恢复当前集：只补队列，不重播打断。
            // 已有分页状态（快照 hasMore/nextPage）先保留，补队列
            // 成功再更新、失败也不清掉。
            queueGeneration++
            queueAlbumId = track.albumId
            queueNextPage = preservedNextPage
            queueHasMore = preservedHasMore
            queuePageLoading = false
        }
        if (track.albumId <= 0) {
            if (!startPlayback) {
                player.setQueueAvailability(contextLoading = false, hasMore = false)
            }
            return
        }
        val generation = queueGeneration
        scope.launch {
            val collected = mutableListOf<Track>()
            var page = 1
            var found = false
            var hasMore = false
            var foundNextPage = 2
            var failure: Throwable? = null
            // 服务端每页只回 30 集（2026-12-28 实测），旧版按 100 集
            // 判断分页，第 30 集之后的历史单集永远补不回队列、下一曲
            // 必断。按服务端 hasMore 翻页，8 页一批并行拉（长篇听到
            // 第几百集也不用串行等几十个请求），上限 200 页=6000 集。
            while (page <= 200 && !found) {
                val batchPages = (page until minOf(page + 8, 201)).toList()
                val results = coroutineScope {
                    batchPages.map { pg ->
                        async {
                            var r: Result<com.lin.xmly.api.AlbumTracksPage>? = null
                            for (attempt in 0..1) {
                                r = runCatching { api.albumTracksPage(track.albumId, page = pg) }
                                if (r.isSuccess) break
                                if (attempt == 0) delay(600)
                            }
                            pg to r!!
                        }
                    }.awaitAll()
                }
                var stop = false
                for ((pg, result) in results) {
                    val pageResult = result.getOrNull()
                    if (pageResult == null) {
                        failure = result.exceptionOrNull()
                        stop = true
                        break
                    }
                    if (pageResult.tracks.isEmpty()) { stop = true; break }
                    collected += pageResult.tracks
                    if (pageResult.tracks.any { it.id == track.id }) {
                        found = true
                        hasMore = pageResult.hasMore
                        foundNextPage = pg + 1
                        break
                    }
                    if (!pageResult.hasMore) { stop = true; break }
                }
                if (found || stop) break
                page += batchPages.size
            }
            if (generation != queueGeneration || player.currentTrack?.id != track.id) {
                return@launch
            }
            if (found) {
                // 与快照已有队列合并：collected 只到当前集所在页，
                // 直接 attach 会把快照里当前集之后的队列截断。
                val merged = (collected + mergeExistingTracks).distinctBy { it.id }
                // 已有队列延伸得更远时保留它的分页状态，不回退 nextPage。
                val effectiveNextPage = maxOf(foundNextPage, preservedNextPage)
                val effectiveHasMore = if (preservedNextPage > foundNextPage) {
                    preservedHasMore
                } else hasMore
                queueAlbumId = track.albumId
                queueHasMore = effectiveHasMore
                queueNextPage = effectiveNextPage
                if (!player.attachQueue(
                        merged, track.id, effectiveHasMore,
                        nextPage = effectiveNextPage,
                    )
                ) {
                    // 接队列失败也不清已有 hasMore，点下一集还能补页重试。
                    queueHasMore = preservedHasMore
                    queueNextPage = preservedNextPage
                    player.setQueueAvailability(
                        contextLoading = false, hasMore = preservedHasMore,
                    )
                }
            } else {
                // 补队列失败保留已有队列与 hasMore，只关 contextLoading。
                queueHasMore = preservedHasMore
                queueNextPage = preservedNextPage
                player.setQueueAvailability(
                    contextLoading = false, hasMore = preservedHasMore,
                )
                if (failure != null) {
                    showGlobalError(
                        "同专辑节目加载失败，上一/下一集暂时不可用：" +
                            (failure.message ?: "检查网络后重新点这一集")
                    )
                }
            }
        }
    }

    /**
     * 继续收听/历史卡片点播：卡片显示的位置精确覆盖本机断点
     * （upsertPosition 直接写，不取 max——倒回去重听的位置不能被
     * 旧的更远断点顶回去）；点的是当前同一集则只切换播放/暂停。
     * startPositionMs=0 表示本机记录、无显式位置，走历史断点。
     */
    fun playHistoryTrack(
        track: Track,
        albumTitle: String,
        cover: String?,
        startPositionMs: Long,
    ) {
        if (player.currentTrack?.id == track.id) {
            player.toggle()
            return
        }
        if (startPositionMs > 0) {
            historyStore.upsertPosition(
                track, albumTitle, cover, startPositionMs, durable = true,
            )
        }
        playTrackInAlbum(
            track, albumTitle, cover,
            startPositionMs = startPositionMs.takeIf { it > 0 },
        )
        history = historyStore.list()
    }

    /**
     * 冷启动/会话恢复的队列上下文判定（读队列快照 albumId）：
     * - 快照 albumId=0 是播放列表队列（跨专辑），不补专辑队列，
     *   否则恢复后队列被换成当前集所在专辑、连播顺序全错；
     * - 快照未截断当前集之前（队列完整）不无条件补队列，
     *   只把分页状态同步到界面层，点下一集/播到末尾正常补页；
     * - 快照截断了之前才后台补齐，并与已有队列合并、失败保留 hasMore。
     * 无快照匹配（只从 MediaItem 元数据恢复的单集）按专辑补队列。
     */
    fun restoreQueueContext(track: Track) {
        val snapshot = runCatching { QueueStore(appContext).load() }.getOrNull()
        if (snapshot != null && snapshot.current?.id == track.id) {
            if (snapshot.queueKind != QueueKind.ALBUM || snapshot.albumId <= 0) {
                queueGeneration++
                queueAlbumId = 0
                queueNextPage = 1
                queueHasMore = false
                queuePageLoading = false
                player.setQueueAvailability(contextLoading = false, hasMore = false)
                return
            }
            queueAlbumId = snapshot.albumId
            queueNextPage = snapshot.nextPage
            queueHasMore = snapshot.hasMore
            queuePageLoading = false
            if (!snapshot.truncatedBefore) {
                queueGeneration++
                player.setQueueAvailability(
                    contextLoading = false, hasMore = snapshot.hasMore,
                )
                return
            }
            playTrackInAlbum(
                track,
                track.albumTitle.orEmpty(),
                track.coverUrl,
                startPlayback = false,
                mergeExistingTracks = snapshot.tracks,
                preservedHasMore = snapshot.hasMore,
                preservedNextPage = snapshot.nextPage,
            )
            return
        }
        playTrackInAlbum(
            track,
            track.albumTitle.orEmpty(),
            track.coverUrl,
            startPlayback = false,
            preservedHasMore = player.queueHasMore,
        )
    }

    // Activity 重建后服务还在播：恢复当前集并按快照判定补队列。
    player.onSessionRestored = { track -> restoreQueueContext(track) }

    // 冷启动从队列快照恢复的当前集：按快照判定是否补队列，
    // 播放列表队列不补专辑队列、完整队列不截断。只消费一次。
    player.consumeRestoredTrack()?.let { track -> restoreQueueContext(track) }
    // 播放列表/单集恢复 consumeRestoredTrack 不返回（不补专辑队列），
    // 界面层分页状态也要同步成无专辑分页，避免点下一集等补页卡住。
    var restoredNonAlbumSyncedFor by remember { mutableStateOf<Long?>(null) }
    val restoredKind = player.restoredQueueKind
    val restoredCurrentId = player.currentTrack?.id
    if (restoredKind != null && restoredKind != QueueKind.ALBUM &&
        restoredCurrentId != null && restoredNonAlbumSyncedFor != restoredCurrentId
    ) {
        restoredNonAlbumSyncedFor = restoredCurrentId
        queueAlbumId = 0
        queueNextPage = 1
        queueHasMore = false
        queuePageLoading = false
        player.setQueueAvailability(contextLoading = false, hasMore = false)
    }

    /** 给缺封面的专辑用详情接口回填真封面（并发、失败保留原样）。 */
    suspend fun enrichCovers(list: List<Album>): List<Album> = coroutineScope {
        list.map { album ->
            async {
                if (!album.coverUrl.isNullOrBlank()) album
                else {
                    // 三层兜底：详情封面 → 按标题搜同 ID 专辑封面 →
                    // 第一集曲目封面。任一接口字段变化都不至于全占位。
                    val detail = runCatching { api.albumDetail(album.id) }.getOrNull()
                    val cover = detail?.coverUrl?.takeIf { it.isNotBlank() }
                        ?: runCatching { api.searchAlbums(album.title, rows = 10) }.getOrNull()
                            ?.firstOrNull { it.id == album.id }?.coverUrl
                            ?.takeIf { it.isNotBlank() }
                        ?: runCatching { api.albumTracks(album.id, pageSize = 1) }.getOrNull()
                            ?.firstOrNull()?.coverUrl?.takeIf { it.isNotBlank() }
                    if (cover == null) album else album.copy(
                        coverUrl = cover,
                        anchorName = album.anchorName ?: detail?.anchorName,
                        intro = album.intro ?: detail?.intro,
                        playCount = if (album.playCount > 0) album.playCount
                            else detail?.playCount ?: 0,
                        trackCount = if (album.trackCount > 0) album.trackCount
                            else detail?.trackCount ?: 0,
                    )
                }
            }
        }.awaitAll()
    }

    /**
     * 首页真推荐流：guessYouLike（登录带 Cookie 个性化）；空/失败时
     * 用官网首页分类推荐卡 getRecommend 兜底，仍是真数据不回示例。
     * 分类列表与推荐并发拉，频道栏随之变成真分类。
     */
    var selectChannelAction: ((Int) -> Unit)? = null

    fun loadHomeFeed() {
        // 推荐刷新用独立代次：登录后无条件刷新推荐缓存时，不能作废
        // 正在进行的分类/搜索加载，也不能把用户从当前频道拽回推荐。
        val feedGeneration = ++homeFeedGeneration
        val searchGenAtStart = searchGeneration
        scope.launch {
            val showingRecommend = homeChannel <= 0 && homeKeyword.isBlank()
            if (showingRecommend || pendingChannel != null) {
                homeLoading = true
                if (showingRecommend) homeMessage = null
            }
            val categoriesDeferred = async { runCatching { api.categories() } }
            var failure: Throwable? = null
            var resultPage = runCatching { api.recommendedAlbumsPage() }
                .onFailure { failure = it }.getOrNull()
            var result = resultPage?.items.orEmpty()
            if (result.isEmpty()) {
                result = runCatching { api.exploreRecommendAlbums() }
                    .onFailure { if (failure == null) failure = it }
                    .getOrNull().orEmpty()
                if (result.isNotEmpty()) resultPage = null // 兜底卡无分页
            }
            val cats = categoriesDeferred.await().getOrNull().orEmpty()
            if (feedGeneration != homeFeedGeneration) return@launch
            if (cats.isNotEmpty()) homeCategories = cats
            if (result.isNotEmpty()) {
                recommendedAlbums = result
                recommendedPage = 1
                recommendedHasMore = resultPage?.hasMore == true
            }
            // 占位频道待切换：分类一到就执行，不以 albums 是否为空
            // 为条件（推荐已显示时点占位频道曾永远卡在推荐列表）。
            val pending = pendingChannel
            if (pending != null && homeKeyword.isBlank() &&
                homeCategories.getOrNull(pending - 1) != null
            ) {
                pendingChannel = null
                homeLoading = false
                selectChannelAction?.invoke(pending)
                return@launch
            }
            // 期间用户已切分类/搜索：只更新缓存，不动当前列表与 loading。
            if (searchGenAtStart != searchGeneration) return@launch
            when {
                homeChannel <= 0 && homeKeyword.isBlank() -> {
                    if (result.isNotEmpty()) {
                        albums = result
                        homeFeedTitle = "为你推荐"
                        homeMessage = null
                        homePage = 1
                        homeHasMore = recommendedHasMore
                        homeLoadMoreLoading = false
                    } else {
                        albums = emptyList()
                        homeHasMore = false
                        homeMessage = (failure?.message ?: "推荐加载失败") +
                            "，点「推荐」重试"
                    }
                    homeLoading = false
                }
                pendingChannel != null -> {
                    // 分类仍未拉回：保留待切换，用户再点频道可重试，
                    // 不能一直转圈卡死。分类已到但用户在输搜索词时
                    // 静默保留待切换，不误报失败。
                    homeLoading = false
                    if (homeCategories.isEmpty()) {
                        homeMessage = "分类加载失败，点频道重试"
                    }
                }
                else -> Unit // 分类/搜索页的后台推荐刷新，不打扰当前页
            }
        }
    }

    /** 频道切换：0=真推荐流，其余=真分类专辑（category/v2/albums）。 */
    fun selectChannel(index: Int) {
        // 负数频道是主播搜索态（-1）：清空搜索回这里按推荐处理，
        // 不能把 -1 当频道下标卡在搜索结果上。
        val target = index.coerceAtLeast(0)
        homeChannel = target
        homeKeyword = ""
        if (target == 0) {
            pendingChannel = null
            activeSearchKeyword = ""
            homeFeedTitle = "为你推荐"
            if (recommendedAlbums.isNotEmpty()) {
                searchGeneration++
                albums = recommendedAlbums; homeMessage = null; homeLoading = false
                homePage = recommendedPage
                homeHasMore = recommendedHasMore
                homeLoadMoreLoading = false
            } else {
                loadHomeFeed()
            }
            return
        }
        val category = homeCategories.getOrNull(target - 1) ?: run {
            if (homeCategories.isNotEmpty()) {
                // 真分类已回来但下标越界（占位频道比真分类多）：回推荐，不卡死。
                selectChannel(0)
            } else {
                // 分类还没拉回来就点了占位频道：记录待切换并补拉，
                // 分类到达后 loadHomeFeed 执行切换。
                pendingChannel = target
                homeLoading = true
                homeMessage = null
                loadHomeFeed()
            }
            return
        }
        pendingChannel = null
        activeSearchKeyword = ""
        homePage = 1
        homeHasMore = false
        homeLoadMoreLoading = false
        val generation = ++searchGeneration
        homeFeedTitle = category.title
        scope.launch {
            homeLoading = true; homeMessage = null
            runCatching { api.categoryAlbumsPage(category.id) }
                .onSuccess { pageResult ->
                    if (generation != searchGeneration) return@onSuccess
                    albums = pageResult.items
                    homePage = 1
                    homeHasMore = pageResult.hasMore && pageResult.items.isNotEmpty()
                    if (pageResult.items.isEmpty()) {
                        homeMessage = "这个分类暂时没有专辑，换个频道看看"
                    }
                }
                .onFailure {
                    if (generation == searchGeneration) {
                        albums = emptyList()
                        homeHasMore = false
                        homeMessage = it.message ?: "分类加载失败，点频道重试"
                    }
                }
            if (generation == searchGeneration) homeLoading = false
        }
    }

    selectChannelAction = ::selectChannel

    fun search(keyword: String, recordHistory: Boolean = true) {
        if (keyword.isBlank()) { // 清空搜索回当前频道真数据
            selectChannel(homeChannel)
            return
        }
        pendingChannel = null
        activeSearchKeyword = keyword
        homePage = 1
        homeHasMore = false
        homeLoadMoreLoading = false
        // 只记用户在搜索框主动提交的词；点主播名跳转不记。
        if (recordHistory) {
            searchHistoryStore?.let { searchHistory = it.record(keyword) }
        }
        val generation = ++searchGeneration
        homeFeedTitle = "搜索结果"
        scope.launch {
            homeLoading = true; homeMessage = null
            runCatching { api.searchAlbumsPage(keyword) }
                .onSuccess { pageResult ->
                    if (generation != searchGeneration) return@onSuccess
                    val result = pageResult.items
                    homePage = 1
                    homeHasMore = pageResult.hasMore && result.isNotEmpty()
                    if (result.isEmpty()) {
                        // 空结果不能留着上一轮列表冒充这次搜索结果。
                        albums = emptyList()
                        homeMessage = "没搜到，换个关键词试试"
                    } else {
                        albums = result
                        // 搜索接口偶尔不给封面字段：前几张大卡缺图就回填，
                        // 回来时若用户已换频道/关键词则不覆盖当前列表。
                        if (result.take(8).any { it.coverUrl.isNullOrBlank() }) {
                            val ids = result.map { it.id }
                            scope.launch {
                                val enriched = enrichCovers(result.take(8)) + result.drop(8)
                                if (generation == searchGeneration &&
                                    albums.map { it.id } == ids) albums = enriched
                            }
                        }
                    }
                }
                .onFailure {
                    if (generation == searchGeneration) {
                        albums = emptyList()
                        homeHasMore = false
                        homeMessage = it.message ?: "搜索失败"
                    }
                }
            if (generation == searchGeneration) homeLoading = false
        }
    }

    /**
     * 首页加载更多：按当前上下文（搜索词/推荐/分类）拉下一页并去重追加。
     * 同步置位防连点重复请求；失败保留 hasMore 可重试并全局提示；
     * 期间切频道/新搜索则旧结果不落到新列表。
     */
    fun loadMoreHome() {
        if (homeLoading || homeLoadMoreLoading || !homeHasMore) return
        val keyword = activeSearchKeyword
        val channel = homeChannel
        val category = if (keyword.isBlank() && channel > 0) {
            homeCategories.getOrNull(channel - 1) ?: return
        } else null
        val nextPage = homePage + 1
        val generation = searchGeneration
        homeLoadMoreLoading = true
        scope.launch {
            val result = runCatching {
                when {
                    keyword.isNotBlank() -> api.searchAlbumsPage(keyword, page = nextPage)
                    channel <= 0 -> api.recommendedAlbumsPage(page = nextPage)
                    else -> api.categoryAlbumsPage(category!!.id, page = nextPage)
                }
            }
            if (generation != searchGeneration ||
                keyword != activeSearchKeyword || channel != homeChannel
            ) {
                return@launch
            }
            result.onSuccess { pageResult ->
                albums = (albums + pageResult.items).distinctBy { it.id }
                homePage = nextPage
                homeHasMore = pageResult.hasMore && pageResult.items.isNotEmpty()
                if (keyword.isBlank() && channel <= 0) {
                    recommendedAlbums = albums
                    recommendedPage = nextPage
                    recommendedHasMore = homeHasMore
                }
            }.onFailure {
                showGlobalError("加载更多失败：${it.message ?: "检查网络后重试"}")
            }
            homeLoadMoreLoading = false
        }
    }

    /** 列表专辑与详情专辑字段合并：非空/非零优先，详情缺字段不盖掉列表已有值。 */
    fun mergeAlbum(listAlbum: Album, detail: Album): Album = Album(
        id = listAlbum.id,
        title = detail.title.ifBlank { listAlbum.title },
        coverUrl = detail.coverUrl?.takeIf { it.isNotBlank() } ?: listAlbum.coverUrl,
        anchorName = detail.anchorName?.takeIf { it.isNotBlank() } ?: listAlbum.anchorName,
        intro = detail.intro?.takeIf { it.isNotBlank() } ?: listAlbum.intro,
        playCount = if (detail.playCount > 0) detail.playCount else listAlbum.playCount,
        trackCount = if (detail.trackCount > 0) detail.trackCount else listAlbum.trackCount,
        isPaid = detail.isPaid || listAlbum.isPaid,
        anchorUid = if (detail.anchorUid > 0) detail.anchorUid else listAlbum.anchorUid,
        lastTrackTitle = listAlbum.lastTrackTitle ?: detail.lastTrackTitle,
    )

    fun playAlbum(album: Album) {
        val request = ++playRequestGeneration
        scope.launch {
            // 封面与曲目并行拉：缺封面时旧版先等详情接口才拉曲目，
            // 详情慢/超时就迟迟不起播。曲目回来立即播，封面赶上就用、
            // 没赶上用曲目自带封面兜底，不阻塞播放。
            val coverDeferred = if (album.coverUrl.isNullOrBlank()) {
                async {
                    runCatching { api.albumDetail(album.id).coverUrl }.getOrNull()
                }
            } else null
            runCatching { api.albumTracksPage(album.id) }
                .onSuccess { pageResult ->
                    if (request != playRequestGeneration) return@onSuccess
                    if (pageResult.tracks.isEmpty()) {
                        showGlobalError("这个专辑暂时没有可播的节目")
                    } else {
                        val cover = album.coverUrl?.takeIf { it.isNotBlank() }
                            ?: coverDeferred
                                ?.takeIf { it.isCompleted }
                                ?.let { runCatching { it.await() }.getOrNull() }
                        startQueue(
                            pageResult.tracks, 0, album.id, album.title, cover,
                            nextPage = 2, hasMore = pageResult.hasMore,
                        )
                    }
                }
                .onFailure {
                    if (request == playRequestGeneration) {
                        showGlobalError(it.message ?: "播放失败")
                    }
                }
            coverDeferred?.cancel()
        }
    }

    fun openAlbum(album: Album, returnToOverride: Route? = null) {
        val returnTo = returnToOverride ?: when (route) {
            Route.Subscriptions -> Route.Subscriptions
            Route.Mine -> Route.Mine
            else -> Route.Home
        }
        val generation = ++detailGeneration
        detailAlbum = album
        tracks = emptyList()
        detailPage = 1
        canLoadMoreTracks = false
        detailMessage = null
        detailLoading = true
        navigate(Route.AlbumDetail(album, returnTo), RouteMotion.Push)
        // 详情与曲目并行拉：旧版串行，详情慢则曲目迟迟不显示；
        // 详情回来与列表字段合并（非空优先），失败保留列表专辑。
        scope.launch {
            runCatching { api.albumDetail(album.id) }
                .onSuccess { detail ->
                    if (generation == detailGeneration) {
                        detailAlbum = mergeAlbum(album, detail)
                    }
                }
        }
        scope.launch {
            runCatching { api.albumTracksPage(album.id) }
                .onSuccess { pageResult ->
                    if (generation != detailGeneration) return@onSuccess
                    tracks = pageResult.tracks.distinctBy { it.id }
                    canLoadMoreTracks = pageResult.hasMore
                    if (pageResult.tracks.isEmpty()) {
                        detailMessage = "曲目列表为空，这个专辑可能已下架或需要登录后查看"
                    }
                }
                .onFailure {
                    if (generation == detailGeneration) {
                        detailMessage = it.message ?: "曲目加载失败"
                    }
                }
            if (generation == detailGeneration) detailLoading = false
        }
    }


    fun refreshHistory() { history = historyStore.list() }

    // 自动下一集/切集后本机历史已写入，界面状态也要跟上（设置条数等）。
    androidx.compose.runtime.LaunchedEffect(player.currentTrack?.id) {
        if (player.currentTrack != null) {
            delay(300)
            refreshHistory()
        }
    }
    // 播放中每 15 秒刷一次本机历史状态，继续收听断点不一直停在旧位置。
    // 不在组合里读 positionMs 当 key：旧版 AppRoot 每秒因进度变化
    // 整体重组，首页/底栏跟着每秒重画（2026-12-26 性能审计）。
    androidx.compose.runtime.LaunchedEffect(player.currentTrack?.id, player.isPlaying) {
        if (player.currentTrack != null && player.isPlaying) {
            player.uiVisible.collectLatest { visible ->
                if (visible) {
                    refreshHistory()
                    while (true) {
                        delay(15_000)
                        refreshHistory()
                    }
                }
            }
        }
    }

    fun closeQr() {
        qrGeneration++
        qrSession = null
        qrMessage = null
        qrExpired = false
    }

    fun refreshQr() {
        val generation = ++qrGeneration
        scope.launch {
            if (qrSession == null) qrMessage = "正在生成二维码…"
            runCatching { api.createQrLogin() }
                .onSuccess {
                    if (generation != qrGeneration) return@onSuccess
                    qrSession = it
                    qrExpired = false
                    qrMessage = "用喜马拉雅 App 扫码并确认"
                }
                .onFailure {
                    if (generation != qrGeneration) return@onFailure
                    val old = qrSession
                    if (old != null && System.currentTimeMillis() < old.expiresAtMs) {
                        // 刷新失败但旧码还没过期：保留旧码，别把能扫的码弄没。
                        qrMessage = "刷新失败，当前二维码还能扫；或稍后再刷新"
                    } else {
                        qrSession = null
                        qrExpired = true
                        qrMessage = it.message ?: "二维码生成失败，请重试"
                    }
                }
        }
    }

    fun syncAccount(showMessage: Boolean = true, checkAlbum: Long? = null) {
        val savedCookie = cookieStore.cookie ?: return
        // 非手动同步（切 tab/回前台）60 秒内只跑一次：一次同步最多
        // 30+ 个分页请求，反复切 tab 不该反复全量拉（耗电审计）。
        // 手动点同步/刷新（showMessage=true）不受节流。
        if (!showMessage && lastAccountSyncAt > 0 &&
            System.currentTimeMillis() - lastAccountSyncAt < 60_000
        ) return
        if (syncing && !showMessage) return
        val generation = ++syncGeneration
        checkingSubscription = checkAlbum
        lastAccountSyncAt = System.currentTimeMillis()
        scope.launch {
            syncing = true
            // 云端历史与当前用户并行拉：旧版串行且历史排最后，
            // 前面任一接口慢/超时，听书进度就迟迟不同步甚至被拖没。
            val cloudDeferred = async { runCatching { api.myAllCloudHistory() } }
            // 三态区分：明确未登录才清登录态；接口/网络异常只提示
            // 同步异常，保留已有订阅/云端缓存、不假退出。
            var renewedCookie = savedCookie
            val userResult = runCatching {
                checkSavedSession(
                    verify = { api.currentUserResult(savedCookie) { renewedCookie = it } },
                    historyFailure = { cloudDeferred.await().exceptionOrNull() },
                )
            }
                .getOrElse {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    CurrentUserResult.Error(it.message ?: "同步账号失败，请稍后重试")
                }
            if (generation != syncGeneration) return@launch
            if (cookieStore.cookie != savedCookie) {
                checkingSubscription = null
                syncing = false
                return@launch
            }
            if (userResult is CurrentUserResult.NotLoggedIn) {
                // 明确失效：清 Cookie 与全部账号数据，订阅页/继续收听
                // 不再显示旧账号，推荐缓存也清掉等重新登录后刷新。
                cloudDeferred.cancel()
                syncGeneration++
                cookieStore.clear()
                loggedIn = false
                profile = null
                clearAccountData()
                mineMessage = "登录已失效，请重新登录"
                if (checkAlbum != null) showGlobalError("登录已失效，请在「我的」重新登录")
                loadHomeFeed()
                syncing = false
                return@launch
            }
            val user = (userResult as? CurrentUserResult.LoggedIn)?.profile
            val userError = (userResult as? CurrentUserResult.Error)?.message
            if (user != null) {
                val previousUid = profile?.uid
                    ?: cookieStore.uid()?.toLongOrNull()
                if (previousUid != null && previousUid != user.uid) {
                    // 换账号：先清旧账号数据再同步新账号，
                    // 同步失败也不能把旧订阅/历史挂在新账号下。
                    clearAccountData()
                }
                profile = user
                loggedIn = true
                if (renewedCookie != savedCookie) cookieStore.cookie = renewedCookie
            }
            // 异常时仍尝试同步其余数据（关注用已知 uid），
            // 任一成功就更新、失败保留旧数据。
            val followUid = user?.uid ?: profile?.uid
                ?: cookieStore.uid()?.toLongOrNull()
            val subsDeferred = async { runCatching { api.myAllSubscriptions() } }
            val likesDeferred = async { runCatching { api.myAllLikedTracks() } }
            val followsDeferred = async {
                if (followUid != null && followUid > 0) {
                    runCatching { api.myAllFollowing(followUid) }
                } else {
                    Result.failure(IllegalStateException("账号同步失败"))
                }
            }
            // 先反馈专辑页的操作结果，不等历史、喜欢和关注全部翻页结束。
            val subs = subsDeferred.await()
            if (generation != syncGeneration) return@launch
            val wasSubscribed = checkAlbum != null && subscriptions.any { it.id == checkAlbum }
            subs.onSuccess { subscriptions = it }
            checkingSubscription = null
            if (checkAlbum != null && (route as? Route.AlbumDetail)?.album?.id == checkAlbum) {
                when {
                    subs.isFailure -> showGlobalError("暂时无法核对订阅，请稍后在「订阅」刷新")
                    subscriptions.any { it.id == checkAlbum } -> showGlobalError("已同步，当前已订阅")
                    wasSubscribed -> showGlobalError("这张专辑已不在云端订阅列表中")
                    else -> showGlobalError("云端尚未显示订阅，可稍后刷新")
                }
            }
            val cloudHist = cloudDeferred.await()
            val likes = likesDeferred.await()
            val follows = followsDeferred.await()
            if (generation != syncGeneration) return@launch
            likes.onSuccess { likedTracks = it }
            follows.onSuccess { following = it }
            cloudHist.onSuccess {
                cloudHistory = it
                cloudHistoryMessage = null
                // 缓存 + 合并进本机断点：下次更新/重开先显示这份，
                // 从专辑页直接点集也按云端断点续播。
                historyStore.saveCloudHistory(it)
                historyStore.mergeCloud(it)
                history = historyStore.list()
            }.onFailure {
                // 同步失败保留缓存显示，只在「我的」说明，不把进度清空。
                cloudHistoryMessage = "云端历史同步失败：${it.message ?: "稍后再试"}"
            }
            val failures = listOf(
                "订阅" to subs, "喜欢" to likes, "关注" to follows,
            ).mapNotNull { (label, result) ->
                result.exceptionOrNull()?.let { "$label（${it.message ?: "失败"}）" }
            }
            subscriptionMessage = subs.exceptionOrNull()?.let {
                "订阅同步失败，已保留上次数据。${it.message.orEmpty()}"
            }
            if (showMessage) {
                mineMessage = when {
                    user == null ->
                        "同步异常，已保留上次数据：${userError ?: "检查网络后重试"}"
                    failures.isEmpty() && cloudHistoryMessage == null ->
                        "已同步：订阅 ${subscriptions.size}、喜欢 ${likedTracks.size}、" +
                            "关注 ${following.size}、历史 ${cloudHistory.size}"
                    else ->
                        "账号已登录，部分同步失败：" +
                            (failures + listOfNotNull(
                                cloudHistoryMessage?.let { "云端历史" }
                            )).joinToString("、")
                }
            }
            syncing = false
        }
    }

    /**
     * 登录成功统一收尾：换账号先清旧账号数据，
     * 同步账号并无条件刷新首页推荐（不在推荐频道也刷新缓存，
     * 回到推荐就是新账号的个性化列表，不再只在频道 0 才刷新）。
     */
    fun onLoginSuccess(user: UserProfile, cookie: String, successMessage: String) {
        closeQr()
        webLogin = null
        cookieValidating = false
        cookieDraft = ""
        val previousUid = profile?.uid ?: cookieStore.uid()?.toLongOrNull()
        if (previousUid != user.uid) clearAccountData()
        cookieValidationGeneration++
        cookieStore.cookie = cookie
        loggedIn = true
        profile = user
        mineMessage = successMessage
        progressWriteback?.kick()
        syncAccount()
        loadHomeFeed()
    }

    // 切回前台重同步：旧版只在冷启动同步一次，在官方 App 听完
    // 切回来、或更新后从后台恢复，进度都停在旧值。60 秒节流。
    androidx.compose.runtime.SideEffect {
        (appContext as? MainActivity)?.foregroundSync = {
            // 回前台补报回写积压（开关关时管理器直接返回）。
            progressWriteback?.kick()
            if (cookieStore.isLoggedIn &&
                System.currentTimeMillis() - lastAccountSyncAt > 60_000
            ) {
                syncAccount(showMessage = false)
            }
        }
    }

    androidx.compose.runtime.LaunchedEffect(Unit) {
        loadHomeFeed()
        if (cookieStore.isLoggedIn) syncAccount(showMessage = false)
        // 仅在打开「喜马拉雅扫码」时生成二维码。
    }

    if (loggedIn) subscriptionAlbum?.let { album ->
        OfficialSubscription(album.id, cookieStore.cookie.orEmpty()) {
            subscriptionAlbum = null
            syncAccount(checkAlbum = album.id)
        }
    }
    if (!loggedIn && route == Route.Mine) webLogin?.let { method ->
        OfficialLogin(
            method = method,
            verify = { session, renew -> api.currentUserResult(session, renew) },
            onVerified = { user, session ->
                if (!loggedIn && route == Route.Mine && webLogin == method) {
                    onLoginSuccess(user, session, "登录成功，正在同步账号…")
                }
            },
            onClose = { webLogin = null },
        )
    }

    androidx.compose.runtime.LaunchedEffect(qrSession?.qrId, loggedIn, route) {
        val session = qrSession ?: return@LaunchedEffect
        if (loggedIn || route != Route.Mine) return@LaunchedEffect
        while (System.currentTimeMillis() < session.expiresAtMs) {
            delay(2000)
            val cookie = runCatching { api.checkQrLogin(session.qrId) }.getOrNull()
            if (qrSession !== session || route != Route.Mine || loggedIn) return@LaunchedEffect
            if (!cookie.isNullOrBlank()) {
                // 先验证 Cookie 真能拿到当前用户，再宣布登录成功；
                // 半截 Cookie 直接存下会让界面假登录、同步全失败。
                qrMessage = "扫码确认成功，正在验证登录…"
                var verifiedCookie: String = cookie
                val result = runCatching { api.currentUserResult(cookie) { verifiedCookie = it } }
                    .getOrElse {
                        CurrentUserResult.Error(it.message ?: "登录验证失败")
                    }
                if (qrSession !== session || route != Route.Mine || loggedIn) return@LaunchedEffect
                if (result !is CurrentUserResult.LoggedIn) {
                    qrSession = null
                    qrExpired = true
                    qrMessage = when (result) {
                        is CurrentUserResult.Error ->
                            "登录验证失败：${result.message}，请刷新二维码重新扫码"
                        else -> "登录验证失败，请刷新二维码重新扫码"
                    }
                    return@LaunchedEffect
                }
                qrSession = null
                qrExpired = false
                qrMessage = null
                onLoginSuccess(result.profile, verifiedCookie, "扫码登录成功，正在同步账号…")
                return@LaunchedEffect
            }
        }
        if (!loggedIn && qrSession?.qrId == session.qrId) {
            // 过期码不能继续以可扫的样子留在界面上。
            qrSession = null
            qrExpired = true
            qrMessage = "二维码已过期，点刷新重新生成"
        }
    }

    fun loadMoreTracks() {
        val album = detailAlbum ?: return
        if (detailLoading || !canLoadMoreTracks) return
        val generation = detailGeneration
        scope.launch {
            detailLoading = true
            val nextPage = detailPage + 1
            runCatching { api.albumTracksPage(album.id, page = nextPage) }
                .onSuccess { pageResult ->
                    if (generation != detailGeneration) return@onSuccess
                    val more = pageResult.tracks
                    val merged = (tracks + more).distinctBy { it.id }
                    canLoadMoreTracks = pageResult.hasMore
                    tracks = merged
                    detailPage = nextPage
                    // 正在播这个专辑时，手动加载的曲目也要接进播放队列，
                    // 否则界面看得到下一集、播放页却切不过去。
                    if (queueAlbumId == album.id &&
                        player.currentTrack?.albumId == album.id
                    ) {
                        queueNextPage = nextPage + 1
                        queueHasMore = pageResult.hasMore
                        player.appendQueue(merged, queueHasMore, nextPage = nextPage + 1)
                    }
                    if (more.isEmpty()) detailMessage = "已经到底了"
                }
                .onFailure {
                    if (generation == detailGeneration) {
                        detailMessage = it.message ?: "加载更多失败"
                    }
                }
            if (generation == detailGeneration) detailLoading = false
        }
    }

    val overlayDensity = androidx.compose.ui.platform.LocalDensity.current
    Box(Modifier.fillMaxSize().background(XmlyColors.Bg)) {
        RouteTransition(targetState = route, motion = routeMotion,
            modifier = Modifier.fillMaxSize()) { currentRoute ->
            when (val r = currentRoute) {
                Route.Home -> libraryState.SaveableStateProvider("home") {
                    HomeScreen(
                        albums, homeLoading, homeMessage, { search(it) }, ::openAlbum,
                        searchResults = activeSearchKeyword.isNotBlank(),
                        onPlayAlbum = ::playAlbum,
                        cloudHistory = if (loggedIn) cloudHistory else emptyList(),
                        history = history,
                        onPlayHistory = ::playHistoryTrack,
                        keyword = homeKeyword,
                        onKeywordChange = { value ->
                            val wasBlank = homeKeyword.isBlank()
                            homeKeyword = value
                            if (value.isBlank() && !wasBlank) {
                                selectChannel(homeChannel)
                            }
                        },
                        channel = homeChannel,
                        onChannelChange = ::selectChannel,
                        channels = if (homeCategories.isEmpty()) {
                            // 分类接口回来前的占位顺序（官网 orderNum），
                            // 点了会等真分类回来再切，不按词搜索冒充。
                            listOf("推荐", "有声书", "儿童", "相声评书", "音乐", "历史",
                                "娱乐", "外语", "个人成长", "商业财经", "广播剧")
                        } else {
                            listOf("推荐") + homeCategories.map { it.title }
                        },
                        feedTitle = homeFeedTitle,
                        searchHistory = searchHistory,
                        onRemoveSearchHistory = { term ->
                            searchHistoryStore?.let { searchHistory = it.remove(term) }
                        },
                        onClearSearchHistory = {
                            searchHistory = searchHistoryStore?.clear() ?: emptyList()
                        },
                        bottomInset = bottomOverlayHeight,
                        currentTrackId = player.currentTrack?.id,
                        isPlaying = player.isPlaying,
                        canLoadMore = homeHasMore,
                        loadMoreLoading = homeLoadMoreLoading,
                        onLoadMore = ::loadMoreHome,
                    )
                }
                Route.Subscriptions -> libraryState.SaveableStateProvider("subscriptions") {
                    SubscriptionScreen(
                        loggedIn = loggedIn,
                        albums = if (loggedIn) subscriptions else emptyList(),
                        loading = syncing,
                        message = subscriptionMessage,
                        onRefresh = { syncAccount() },
                        onOpenAlbum = ::openAlbum,
                        onGoMine = { tab = 2; navigate(Route.Mine, RouteMotion.TabForward) },
                        bottomInset = bottomOverlayHeight,
                    )
                }
                Route.Mine -> libraryState.SaveableStateProvider("mine") {
                    MineScreen(
                        loggedIn = loggedIn,
                        profile = profile,
                        uid = cookieStore.uid(),
                        qrImageBase64 = qrSession?.imageBase64,
                        qrMessage = qrMessage,
                        qrExpired = qrExpired,
                        onRefreshQr = ::refreshQr,
                        onCloseQr = ::closeQr,
                        onWebLogin = { method ->
                            closeQr()
                            mineMessage = null
                            webLogin = method
                        },
                        cookieDraft = cookieDraft,
                        onCookieDraftChange = {
                            cookieValidationGeneration++
                            cookieValidating = false
                            mineMessage = null
                            cookieDraft = it
                        },
                        onSaveCookie = {
                            when {
                                cookieValidating -> Unit
                                cookieDraft.isBlank() -> mineMessage = "先粘贴 Cookie，或直接扫码登录"
                                !CookieStore.looksValid(cookieDraft) ->
                                    mineMessage = "这段不像喜马拉雅登录 Cookie，请复制完整 Cookie，或扫码登录"
                                else -> scope.launch {
                                    val generation = ++cookieValidationGeneration
                                    cookieValidating = true
                                    mineMessage = "正在验证登录…"
                                    var normalized = CookieStore.normalize(cookieDraft)
                                    val result = runCatching {
                                        api.currentUserResult(normalized) { normalized = it }
                                    }.getOrElse {
                                        CurrentUserResult.Error(
                                            it.message ?: "验证失败，检查网络后重试"
                                        )
                                    }
                                    if (generation != cookieValidationGeneration) {
                                        return@launch
                                    }
                                    when (result) {
                                        is CurrentUserResult.LoggedIn -> {
                                            cookieDraft = ""
                                            onLoginSuccess(
                                                result.profile, normalized,
                                                "登录成功，正在同步账号…",
                                            )
                                        }
                                        is CurrentUserResult.Error ->
                                            mineMessage = "验证失败：${result.message}"
                                        CurrentUserResult.NotLoggedIn ->
                                            mineMessage =
                                                "Cookie 已失效或不完整，请重新复制，或扫码登录"
                                    }
                                    cookieValidating = false
                                }
                            }
                        },
                        onClearCookie = {
                            syncGeneration++
                            cookieValidationGeneration++
                            cookieValidating = false
                            syncing = false
                            cookieStore.clear()
                            loggedIn = false
                            profile = null
                            // 订阅/喜欢/关注/云端历史/推荐缓存全清，
                            // 再拉匿名推荐，订阅页不显示旧账号。
                            clearAccountData()
                            mineMessage = "已退出登录"
                            loadHomeFeed()
                        },
                        onSync = { syncAccount() },
                        syncing = syncing,
                        subscriptions = if (loggedIn) subscriptions else emptyList(),
                        likedTracks = if (loggedIn) likedTracks else emptyList(),
                        following = if (loggedIn) following else emptyList(),
                        history = history,
                        cloudHistory = if (loggedIn) cloudHistory else emptyList(),
                        cloudHistoryMessage = cloudHistoryMessage,
                        onOpenAlbum = ::openAlbum,
                        onPlayTrack = ::playHistoryTrack,
                        onClearHistory = {
                            historyStore.clear()
                            player.clearRestoredQueue()
                            refreshHistory()
                            mineMessage = "本机收听历史已清空"
                        },
                        message = mineMessage,
                        themeMode = themeMode,
                        onThemeMode = onThemeMode,
                        downloads = downloadStore?.items ?: emptyList(),
                        downloadsTotalBytes = downloadStore?.totalBytes() ?: 0,
                        downloadError = downloadStore?.lastError,
                        onPlayCached = { item ->
                            playTrackInAlbum(item.track, item.albumTitle, item.coverUrl)
                            refreshHistory()
                        },
                        onDeleteCached = { downloadStore?.delete(it.track.id) },
                        onClearDownloads = { downloadStore?.clearAll() },
                        keepText = downloadStore?.transcripts?.options?.keepText ?: true,
                        onOpenSettings = { navigate(Route.Settings, RouteMotion.Push) },
                        onOpenSubscriptions = {
                            tab = 1
                            navigate(Route.Subscriptions, RouteMotion.TabBack)
                        },
                        onSearchAnchor = { anchor ->
                            libraryState.removeState("home")
                            homeKeyword = anchor.nickname
                            homeChannel = -1
                            tab = 0
                            navigate(Route.Home, RouteMotion.TabBack)
                            search(anchor.nickname, recordHistory = false)
                        },
                        playlists = playlists,
                        onOpenPlaylist = { playlist ->
                            refreshPlaylists()
                            navigate(Route.PlaylistDetail(playlist.id), RouteMotion.Push)
                        },
                        onCreatePlaylist = { name ->
                            if (playlistStore?.create(name) == null) {
                                mineMessage = "播放列表最多 50 个，先删掉不用的"
                            }
                            refreshPlaylists()
                        },
                        bottomInset = bottomOverlayHeight,
                    )
                }
                is Route.AlbumDetail -> AlbumScreen(
                    album = detailAlbum ?: r.album,
                    subscribed = subscriptions.any { it.id == r.album.id },
                    checkingSubscription = checkingSubscription == r.album.id,
                    onSubscription = {
                        if (loggedIn) subscriptionAlbum = r.album
                        else {
                            mineMessage = "请先登录喜马拉雅账号，再到专辑页订阅"
                            tab = 2
                            navigate(Route.Mine, RouteMotion.TabForward)
                        }
                    },
                    tracks = tracks,
                    loading = detailLoading,
                    message = detailMessage,
                    currentTrackId = player.currentTrack?.id,
                    isPlaying = player.isPlaying,
                    onBack = { navigate(r.returnTo, RouteMotion.Pop) },
                    onPlayTrack = { index ->
                        val a = detailAlbum ?: r.album
                        startQueue(
                            tracks, index, a.id, a.title, a.coverUrl,
                            nextPage = detailPage + 1, hasMore = canLoadMoreTracks,
                        )
                        refreshHistory()
                    },
                    onLoadMore = ::loadMoreTracks,
                    canLoadMore = canLoadMoreTracks,
                    cachedIds = downloadStore?.items?.map { it.track.id }?.toSet() ?: emptySet(),
                    downloadProgress = downloadStore?.progress ?: emptyMap(),
                    onToggleDownload = { track ->
                        val a = detailAlbum ?: r.album
                        toggleDownload(track, a.title, a.coverUrl)
                    },
                    onBatchDownload = { selected ->
                        val a = detailAlbum ?: r.album
                        batchDownloadLoaded(a.title, a.coverUrl, selected)
                    },
                    batchDownloadBusy = batchDownloadBusy,
                    onOpenComments = {
                        val a = detailAlbum ?: r.album
                        openComments(a.title, a.id, null, r)
                    },
                    onAddToPlaylist = { track ->
                        val a = detailAlbum ?: r.album
                        openAddToPlaylist(track, a.title, a.coverUrl)
                    },
                    bottomInset = bottomOverlayHeight,
                    onRetryTracks = { openAlbum(detailAlbum ?: r.album, r.returnTo) },
                )
                is Route.Player -> PlayerScreen(
                    player,
                    downloads = downloadStore,
                    resolveReadingUrl = { track -> api.resolvePlayUrl(track) },
                    onBack = { navigate(r.returnTo, RouteMotion.PlayerCollapse) },
                    onOpenComments = player.currentTrack?.let { track ->
                        { openComments(track.title, null, track.id, r) }
                    },
                    currentCached = player.currentTrack?.let {
                        downloadStore?.isCached(it.id) == true
                    } ?: false,
                    currentDownloadProgress = player.currentTrack?.let {
                        downloadStore?.progress?.get(it.id)
                    },
                    onToggleCacheCurrent = player.currentTrack?.let { track ->
                        { toggleDownload(track, player.currentAlbumTitle, player.currentCoverUrl) }
                    },
                    onOpenAlbum = player.currentTrack
                        ?.takeIf { it.albumId > 0 }
                        ?.let { track ->
                            {
                                openAlbum(
                                    Album(
                                        id = track.albumId,
                                        title = player.currentAlbumTitle.ifBlank {
                                            track.albumTitle.orEmpty()
                                        },
                                        coverUrl = player.currentCoverUrl,
                                        anchorName = track.anchorName,
                                        intro = null,
                                        playCount = 0,
                                        trackCount = 0,
                                        isPaid = false,
                                    ),
                                    returnToOverride = r,
                                )
                            }
                        },
                    onAddCurrentToPlaylist = player.currentTrack?.let { track ->
                        {
                            openAddToPlaylist(
                                track, player.currentAlbumTitle, player.currentCoverUrl,
                            )
                        }
                    },
                    skipIntroSec = albumSkip.introSec,
                    onSkipIntroSec = player.currentTrack
                        ?.takeIf { it.albumId > 0 }
                        ?.let { track ->
                            { sec: Int ->
                                albumSkip = albumSkip.copy(introSec = sec)
                                settingsStore?.setAlbumSkipIntro(track.albumId, sec)
                            }
                        },
                    skipOutroSec = albumSkip.outroSec,
                    onSkipOutroSec = player.currentTrack
                        ?.takeIf { it.albumId > 0 }
                        ?.let { track ->
                            { sec: Int ->
                                albumSkip = albumSkip.copy(outroSec = sec)
                                settingsStore?.setAlbumSkipOutro(track.albumId, sec)
                            }
                        },
                )
                Route.Settings -> SettingsScreen(
                    downloadStore = downloadStore,
                    transcripts = downloadStore?.transcripts,
                    themeMode = themeMode,
                    onThemeMode = onThemeMode,
                    quality = audioQuality,
                    onQuality = { audioQuality = it; settingsStore?.quality = it },
                    duckNotifications = duckNotifications,
                    onDuckNotifications = { enabled ->
                        settingsStore?.duckNotifications = enabled
                        duckNotifications = enabled
                        com.lin.xmly.player.PlayerQueueBridge.applyNotificationFocus?.invoke(enabled)
                    },
                    audioEffect = audioEffect,
                    onAudioEffect = {
                        audioEffect = it
                        settingsStore?.audioEffect = it
                        com.lin.xmly.player.PlayerQueueBridge.applyAudioEffect?.invoke()
                    },
                    downloadsCount = downloadStore?.activeCount() ?: 0,
                    downloadsTotalBytes = downloadStore?.totalBytes() ?: 0,
                    onClearDownloads = downloadStore?.let { store -> { store.clearAll() } },
                    historyCount = history.size,
                    onClearHistory = {
                        historyStore.clear()
                        progressWriteback?.clearForAccountChange()
                        player.clearRestoredQueue()
                        refreshHistory()
                    },
                    versionName = appVersionName,
                    onCheckUpdate = { manualUpdateCheck++ },
                    onOpenAbout = { navigate(Route.About, RouteMotion.Push) },
                    onOpenDonate = { navigate(Route.Donate, RouteMotion.Push) },
                    onOpenFeedback = { navigate(Route.Feedback(Route.Settings), RouteMotion.Push) },
                    diagnosticsLogEnabled = diagnosticsLogEnabled,
                    onDiagnosticsLogEnabled = ::setDiagnosticsLogEnabled,
                    cloudWritebackEnabled = cloudWritebackEnabled,
                    onCloudWritebackEnabled = ::setCloudWritebackEnabled,
                    cloudWritebackStatus = cloudWritebackStatus,
                    bottomInset = bottomOverlayHeight,
                    onBack = { navigate(Route.Mine, RouteMotion.Pop) },
                )
                Route.About -> AboutScreen(
                    versionName = appVersionName,
                    versionCode = appVersionCode,
                    updatedAtText = remember(appUpdatedAt, appUpdateTimeMs) {
                        if (appUpdateTimeMs <= 0L) appUpdatedAt
                        else java.text.SimpleDateFormat("yyyy年M月d日 HH:mm", java.util.Locale.CHINA)
                            .format(java.util.Date(appUpdateTimeMs))
                    },
                    onCheckUpdate = { manualUpdateCheck++ },
                    onOpenFeedback = { navigate(Route.Feedback(Route.About), RouteMotion.Push) },
                    bottomInset = bottomOverlayHeight,
                    onBack = { navigate(Route.Settings, RouteMotion.Pop) },
                )
                Route.Donate -> DonateScreen(
                    bottomInset = bottomOverlayHeight,
                    onBack = { navigate(Route.Settings, RouteMotion.Pop) },
                )
                is Route.Feedback -> FeedbackScreen(
                    feedbackDraft = settingsStore?.feedbackDraft.orEmpty(),
                    onSaveFeedback = { settingsStore?.saveFeedback(it) },
                    onSubmitFeedback = { input ->
                        FeedbackClient.submit(
                            input = input,
                            versionName = appVersionName,
                            versionCode = appVersionCode,
                            model = android.os.Build.MODEL.orEmpty(),
                            androidSdk = android.os.Build.VERSION.SDK_INT,
                            installId = settingsStore?.feedbackInstallId.orEmpty(),
                            page = feedbackPage,
                            // 日志开关关着不收集系统诊断、不附日志
                            diagnostics = if (diagnosticsLogEnabled)
                                collectDiagnostics(appContext) else null,
                            log = DiagnosticsLog.recent(),
                        )
                    },
                    onLoadMyFeedback = {
                        FeedbackClient.fetchMine(
                            settingsStore?.feedbackInstallId.orEmpty())
                    },
                    diagnosticsLogEnabled = diagnosticsLogEnabled,
                    onDiagnosticsLogEnabled = ::setDiagnosticsLogEnabled,
                    diagnosticsLogLines = DiagnosticsLog.lineCount(),
                    bottomInset = bottomOverlayHeight,
                    onBack = { navigate(r.returnTo, RouteMotion.Pop) },
                )
                is Route.Comments -> CommentsScreen(
                    title = r.title,
                    comments = comments,
                    total = commentsTotal,
                    loading = commentsLoading,
                    message = commentsMessage,
                    canLoadMore = commentsHasMore,
                    onBack = { navigate(r.returnTo, RouteMotion.Pop) },
                    onLoadMore = { if (!commentsLoading) loadComments(r, commentsPage + 1) },
                    onRetry = {
                        if (!commentsLoading) {
                            loadComments(r, if (comments.isEmpty()) 1 else commentsPage + 1)
                        }
                    },
                    bottomInset = bottomOverlayHeight,
                )
                is Route.PlaylistDetail -> {
                    val playlist = playlists.firstOrNull { it.id == r.playlistId }
                    if (playlist == null) {
                        // 列表已被删除：给明确落点，不留空白页
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("这个播放列表不存在了",
                                    style = XmlyType.BodyRegular,
                                    color = XmlyColors.TextSecondary)
                                Spacer(Modifier.height(14.dp))
                                Text("回我的页", style = XmlyType.BodyRegular,
                                    fontWeight = FontWeight.SemiBold,
                                    color = XmlyColors.AccentDeep,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        navigate(Route.Mine, RouteMotion.Pop)
                                    }.padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                    } else {
                        PlaylistDetailScreen(
                            playlist = playlist,
                            currentTrackId = player.currentTrack?.id,
                            isPlaying = player.isPlaying,
                            onBack = { navigate(Route.Mine, RouteMotion.Pop) },
                            onPlayAll = { shuffle -> playPlaylist(playlist, 0, shuffle) },
                            onPlayItem = { index -> playPlaylist(playlist, index, false) },
                            onRemoveItem = { trackId ->
                                playlistStore?.removeTrack(playlist.id, trackId)
                                refreshPlaylists()
                            },
                            onMoveItem = { trackId, delta ->
                                playlistStore?.moveTrack(playlist.id, trackId, delta)
                                refreshPlaylists()
                            },
                            onRename = { name ->
                                playlistStore?.rename(playlist.id, name)
                                refreshPlaylists()
                            },
                            onDelete = {
                                navigate(Route.Mine, RouteMotion.Pop)
                                playlistStore?.delete(playlist.id)
                                refreshPlaylists()
                            },
                            bottomInset = bottomOverlayHeight,
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = route !is Route.Player,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(XmlyMotion.fadeInSpec(215)) { it } + fadeIn(XmlyMotion.fadeInSpec(160)),
            exit = slideOutVertically(XmlyMotion.fadeOutSpec(160)) { it } + fadeOut(XmlyMotion.fadeOutSpec(130)),
        ) {
            PlaybackDock(player, tab, Modifier.onSizeChanged {
                bottomOverlayHeight = with(overlayDensity) { it.height.toDp() } + 12.dp
            }, onPlayer = { navigate(Route.Player(route), RouteMotion.PlayerExpand) }) { i ->
                val motion = when {
                    i > tab -> RouteMotion.TabForward
                    i < tab -> RouteMotion.TabBack
                    else -> RouteMotion.Fade
                }
                tab = i
                navigate(when (i) {
                    1 -> Route.Subscriptions
                    2 -> Route.Mine
                    else -> Route.Home
                }, motion)
                if (i == 2) refreshHistory()
                if (i != 0 && loggedIn && !syncing) syncAccount(showMessage = false)
            }
        }

        // 加入播放列表弹层（盖住底栏/迷你播放器，点遮罩或返回关闭）
        addToPlaylistTrack?.let { target ->
            AddToPlaylistOverlay(
                trackTitle = target.title,
                playlists = playlists,
                containsIds = playlists
                    .filter { pl -> pl.items.any { it.track.id == target.id } }
                    .map { it.id }.toSet(),
                message = playlistMessage,
                onPick = { playlist ->
                    val added = playlistStore?.addTrack(
                        playlist.id, target,
                        addToPlaylistAlbumTitle, addToPlaylistCover,
                    ) == true
                    refreshPlaylists()
                    if (added) {
                        addToPlaylistTrack = null
                        playlistMessage = null
                    } else {
                        playlistMessage = "没加进去：可能已在列表里，或列表已满"
                    }
                },
                onCreate = { name ->
                    val created = playlistStore?.create(name)
                    if (created == null) {
                        playlistMessage = "播放列表最多 50 个，先删掉不用的"
                    } else {
                        playlistStore.addTrack(
                            created.id, target,
                            addToPlaylistAlbumTitle, addToPlaylistCover,
                        )
                        refreshPlaylists()
                        addToPlaylistTrack = null
                        playlistMessage = null
                    }
                },
                onDismiss = {
                    addToPlaylistTrack = null
                    playlistMessage = null
                },
            )
        }

        // 全局错误提示条：播放/缓存/补队列失败在当前页顶部可见，4 秒自动消失。
        AnimatedVisibility(
            visible = globalMessage != null,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(XmlyMotion.entrance()) { -it } +
                fadeIn(XmlyMotion.fadeInSpec()),
            exit = slideOutVertically(XmlyMotion.fadeOutSpec(160)) { -it } +
                fadeOut(XmlyMotion.fadeOutSpec()),
        ) {
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .shadow(
                        14.dp, RoundedCornerShape(16.dp), clip = false,
                        ambientColor = XmlyColors.Shadow.copy(alpha = 0.20f),
                        spotColor = XmlyColors.Shadow.copy(alpha = 0.26f),
                    )
                    .clip(RoundedCornerShape(16.dp))
                    .background(XmlyColors.InverseBg)
                    .clickable { globalMessage = null }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Text(
                    globalMessage.orEmpty(),
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    color = XmlyColors.InverseFg,
                )
            }
        }

        // 在线更新：启动检查服务器新版，有新版弹窗下载安装（最外层盖住底栏）
        UpdateCheckOverlay(manualCheckKey = manualUpdateCheck)
    }
}
