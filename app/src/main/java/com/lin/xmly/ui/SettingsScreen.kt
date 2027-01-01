package com.lin.xmly.ui

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import com.lin.xmly.data.PlaybackPrefs
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lin.xmly.data.AudioEffectPreset
import com.lin.xmly.data.AudioQuality
import com.lin.xmly.data.ThemeMode
import com.lin.xmly.data.MAX_SKIP_SEC
import com.lin.xmly.data.formatBytes
import com.lin.xmly.player.parseSkipSeconds
import com.lin.xmly.feedback.FeedbackClient
import com.lin.xmly.feedback.FeedbackInput
import com.lin.xmly.feedback.MyFeedback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward

/** 设置首页展示当前选择，详细选项和清空确认在独立对话框中处理。 */
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeMode: ((ThemeMode) -> Unit)?,
    quality: AudioQuality,
    onQuality: (AudioQuality) -> Unit,
    audioEffect: AudioEffectPreset = AudioEffectPreset.OFF,
    onAudioEffect: ((AudioEffectPreset) -> Unit)? = null,
    downloadsCount: Int,
    downloadsTotalBytes: Long,
    onClearDownloads: (() -> Unit)?,
    historyCount: Int,
    onClearHistory: (() -> Unit)?,
    versionName: String,
    onCheckUpdate: (() -> Unit)? = null,
    onOpenAbout: (() -> Unit)? = null,
    onOpenDonate: (() -> Unit)? = null,
    onOpenFeedback: (() -> Unit)? = null,
    diagnosticsLogEnabled: Boolean = false,
    onDiagnosticsLogEnabled: ((Boolean) -> Unit)? = null,
    transcripts: com.lin.xmly.transcript.TranscriptStore? = null,
    downloadStore: com.lin.xmly.data.DownloadStore? = null,
    cloudWritebackEnabled: Boolean = true,
    onCloudWritebackEnabled: ((Boolean) -> Unit)? = null,
    cloudWritebackStatus: String = "已打开：播放进度会同步回官方云端历史",
    duckNotifications: Boolean = false,
    onDuckNotifications: ((Boolean) -> Unit)? = null,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
    onBack: () -> Unit,
) {
    val sizes = rememberTranscriptSizes()
    var showSizes by remember { mutableStateOf(false) }
    val playbackContext = LocalContext.current.applicationContext
    var rewind by remember { mutableStateOf(PlaybackPrefs.smartRewind(playbackContext)) }
    var manage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    var storage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (storage && downloadStore != null) {
        StorageSettings(downloadStore, bottomInset) { storage = false }
        return
    }
    if (manage && transcripts != null) {
        TranscriptSettings(transcripts, sizes, bottomInset) { manage = false }
        return
    }
    var clearTarget by remember { mutableStateOf<ClearTarget?>(null) }
    val canClearCache = downloadsCount > 0 && onClearDownloads != null
    val canClearHistory = historyCount > 0 && onClearHistory != null
    LaunchedEffect(canClearCache, canClearHistory) {
        if ((clearTarget == ClearTarget.Cache && !canClearCache) ||
            (clearTarget == ClearTarget.History && !canClearHistory)) clearTarget = null
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = XmlySpace.Page)) {
        PageHeader("设置", back = onBack)
        Column(Modifier.weight(1f).verticalScroll(scroll)) {
            SettingsGroup("播放") {
                ChoiceSetting("播放音质", quality, qualityOptions, onQuality, "下次播放或缓存时生效")
                SettingsDivider()
                ChoiceSetting("音效", audioEffect, effectOptions, onAudioEffect, "选择后立即生效")
                SettingsDivider()
                SwitchSetting("通知时继续播放", "普通通知只降低音量，来电仍暂停",
                    duckNotifications, onDuckNotifications)
                SettingsDivider()
                SwitchSetting("智能回听", "暂停满 1 分钟、10 分钟或 1 小时，续播时分别回退 5、10 或 15 秒",
                    rewind, { rewind = it; PlaybackPrefs.setSmartRewind(playbackContext, it) })

            }
            SettingsGroup("外观与阅读") {
                ChoiceSetting("主题模式", themeMode, themeOptions, onThemeMode)
                SettingsDivider()
                PreferenceRow("文稿字号", "跟读 ${sizes.focus}  ·  全屏 ${sizes.book}") { showSizes = true }
                if (transcripts != null) {
                    SettingsDivider()
                    PreferenceRow("AI 文稿", if (transcripts.installed) "模型已就绪" else "模型与识别") { manage = true }
                }
            }
            SettingsGroup("同步与存储") {
                SwitchSetting("同步播放进度到官方",
                    if (cloudWritebackEnabled) cloudWritebackStatus else "仅保存在本机，开启同步有账号风控风险",
                    cloudWritebackEnabled, onCloudWritebackEnabled)
                SettingsDivider()
                if (downloadStore != null) {
                    PreferenceRow("缓存与存储", if (downloadsCount == 0) "空间管理"
                        else "音频 ${formatBytes(downloadsTotalBytes)}") { storage = true }
                } else {
                    PreferenceRow(if (canClearCache) "清空离线缓存" else "离线缓存",
                        if (downloadsCount == 0) "暂无缓存" else "$downloadsCount 集 · ${formatBytes(downloadsTotalBytes)}",
                        onClick = if (canClearCache) ({ clearTarget = ClearTarget.Cache }) else null)
                }
                SettingsDivider()
                PreferenceRow(if (canClearHistory) "清空本机收听历史" else "本机收听历史",
                    if (historyCount == 0) "暂无记录" else "$historyCount 条",
                    onClick = if (canClearHistory) ({ clearTarget = ClearTarget.History }) else null)
            }
            SettingsGroup("帮助与关于") {
                PreferenceRow("问题反馈", onClick = onOpenFeedback)
                SettingsDivider()
                SwitchSetting("诊断日志", if (diagnosticsLogEnabled) "记录中，提交反馈时会附上日志"
                    else "开启后记录日志，提交反馈时一并发送",
                    diagnosticsLogEnabled, onDiagnosticsLogEnabled)
                if (onCheckUpdate != null) {
                    SettingsDivider()
                    PreferenceRow("检查更新", versionName, onCheckUpdate)
                }
                SettingsDivider()
                PreferenceRow("关于听屿", if (onCheckUpdate == null) versionName else null, onOpenAbout)
                SettingsDivider()
                PreferenceRow("赞赏支持", onClick = onOpenDonate)
            }
            Spacer(Modifier.height(bottomInset))
        }
    }

    if (showSizes) {
        PreferenceDialog("文稿字号", onDismiss = { showSizes = false }, dismissLabel = "完成") {
            TranscriptSizeRows(sizes)
        }
    }
    clearTarget?.let { target ->
        val cache = target == ClearTarget.Cache
        val canClear = if (cache) canClearCache else canClearHistory
        if (canClear) {
            PreferenceDialog(
                title = if (cache) "清空离线缓存？" else "清空本机收听历史？",
                onDismiss = { clearTarget = null },
                onConfirm = {
                    clearTarget = null
                    if (cache) onClearDownloads?.invoke() else onClearHistory?.invoke()
                },
            ) {
                Text(
                    if (cache) clearCacheMessage(transcripts?.options?.keepText ?: true)
                    else "将删除本机的 $historyCount 条收听记录和待同步的进度。未在播放时还会清空播放队列。云端历史不受影响。",
                    Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary,
                )
            }
        }
    }
}

/**
 * 反馈页：Bug 反馈表单 + 我的反馈处理进度合并一页（2026-12-26 lin 要求），
 * 设置页只留入口。反馈真提交到服务器（FeedbackClient），成功清草稿并
 * 自动刷新下方「我的反馈」，失败保留草稿重试，不假装已发送。
 */
@Composable
fun FeedbackScreen(
    feedbackDraft: String,
    onSaveFeedback: (String) -> Unit,
    onSubmitFeedback: (suspend (FeedbackInput) -> Long)? = null,
    onLoadMyFeedback: (suspend () -> List<MyFeedback>)? = null,
    initialMyFeedback: List<MyFeedback>? = null,
    diagnosticsLogEnabled: Boolean = false,
    onDiagnosticsLogEnabled: ((Boolean) -> Unit)? = null,
    diagnosticsLogLines: Int = 0,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
    onBack: () -> Unit,
) {
    // 只取初始草稿：输入即自动保存，remember(feedbackDraft) 会在保存后
    // 因草稿变化重置输入框、光标跳走。
    var feedback by remember { mutableStateOf(feedbackDraft) }
    var feedbackNote by remember { mutableStateOf<String?>(null) }
    var feedbackSending by remember { mutableStateOf(false) }
    var feedbackSteps by remember { mutableStateOf("") }
    var screenshotBase64 by remember { mutableStateOf<String?>(null) }
    var screenshotBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    // 我的反馈：null=加载中（有 loader 时），空列表=暂无，error 非空=失败可重试
    var myFeedback by remember { mutableStateOf(initialMyFeedback) }
    var myFeedbackError by remember { mutableStateOf<String?>(null) }
    var myFeedbackLoading by remember { mutableStateOf(false) }
    var myFeedbackRefreshPending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // force=true（提交成功后刷新）不被 loading 守卫吞：正在加载时
    // 先记 pending，当前加载一结束立刻再拉一次，保证新反馈出现；
    // 普通刷新仍防重复并发。
    fun refreshMyFeedback(force: Boolean = false) {
        val loader = onLoadMyFeedback ?: return
        if (myFeedbackLoading) {
            if (force) myFeedbackRefreshPending = true
            return
        }
        myFeedbackLoading = true
        scope.launch {
            try {
                myFeedback = loader()
                myFeedbackError = null
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                myFeedbackError = e.message ?: "网络不通"
            } finally {
                myFeedbackLoading = false
                if (myFeedbackRefreshPending) {
                    myFeedbackRefreshPending = false
                    refreshMyFeedback(force = true)
                }
            }
        }
    }
    LaunchedEffect(Unit) { if (initialMyFeedback == null) refreshMyFeedback() }
    // 截图由用户主动从相册选（先截 bug 页面再附），压缩后 base64 上传
    val pickScreenshot = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val encoded = withContext(Dispatchers.IO) {
                    runCatching {
                        // 两遍流式：先 bounds 只读尺寸算采样率，再开新流
                        // 采样解码；绝不 readBytes 把整张原图读进内存
                        // （大截图/原图直接 OOM）。
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            BitmapFactory.decodeStream(input, null, bounds)
                        } ?: return@runCatching null
                        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                            return@runCatching null
                        }
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                        val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
                            BitmapFactory.decodeStream(
                                input, null,
                                BitmapFactory.Options().apply { inSampleSize = sample },
                            )
                        } ?: return@runCatching null
                        val out = java.io.ByteArrayOutputStream()
                        bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, out)
                        bitmap to Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    }.getOrNull()
                }
                if (encoded != null) {
                    screenshotBitmap = encoded.first
                    screenshotBase64 = encoded.second
                    feedbackNote = "已附截图"
                } else {
                    feedbackNote = "这张图读不了，换一张试试"
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = XmlySpace.Page).imePadding()
            .verticalScroll(rememberScrollState()),
    ) {
        PageHeader("问题反馈", back = onBack)
        Spacer(Modifier.height(12.dp))

        // Bug 反馈（真提交 + 自动诊断）
        SettingsSection("提交反馈", "提交到服务器")
        Spacer(Modifier.height(12.dp))
        SettingsCard {
            Column(Modifier.padding(16.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(110.dp)
                        .clip(RoundedCornerShape(XmlyRadius.NestedInput)).background(XmlyColors.Bg)
                        .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.NestedInput))
                        .padding(14.dp)
                ) {
                    if (feedback.isEmpty()) {
                        Text("哪里出错了？描述一下问题…",
                            style = XmlyType.BodyRegular, color = XmlyColors.TextTertiary)
                    }
                    BasicTextField(
                        value = feedback,
                        onValueChange = {
                            feedback = it.take(FeedbackClient.MAX_CHARS); feedbackNote = null
                            // 输入即存草稿，切页/退后台不丢；删空即清除旧草稿。
                            onSaveFeedback(it.trim())
                        },
                        textStyle = TextStyle(fontSize = 15.sp, color = XmlyColors.TextPrimary,
                            lineHeight = 22.sp),
                        cursorBrush = SolidColor(XmlyColors.Accent),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier.fillMaxWidth().height(72.dp)
                        .clip(RoundedCornerShape(XmlyRadius.NestedInput)).background(XmlyColors.Bg)
                        .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.NestedInput))
                        .padding(14.dp)
                ) {
                    if (feedbackSteps.isEmpty()) {
                        Text("复现步骤（选填）：1. 打开… 2. 点… 3. 出现…",
                            style = XmlyType.BodyRegular, color = XmlyColors.TextTertiary)
                    }
                    BasicTextField(
                        value = feedbackSteps,
                        onValueChange = {
                            feedbackSteps = it.take(FeedbackClient.MAX_CHARS); feedbackNote = null
                        },
                        textStyle = TextStyle(fontSize = 15.sp, color = XmlyColors.TextPrimary,
                            lineHeight = 22.sp),
                        cursorBrush = SolidColor(XmlyColors.Accent),
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.height(12.dp))
                // 诊断日志开关（默认关）：关时不记录不上传；遇 Bug 打开后
                // 去复现一次，回来发送即自动附带本次日志。
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(XmlyRadius.NestedInput))
                        .background(XmlyColors.Bg)
                        .border(0.5.dp, XmlyColors.CardBorder,
                            RoundedCornerShape(XmlyRadius.NestedInput))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (diagnosticsLogEnabled) "诊断日志记录中" else "诊断日志",
                            style = XmlyType.BodyRegular,
                            fontWeight = FontWeight.Medium,
                            color = XmlyColors.TextPrimary,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (diagnosticsLogEnabled)
                                "已记录 $diagnosticsLogLines 行，发送反馈时自动附带；" +
                                    "还没复现的话先去复现一次再回来发"
                            else "默认关闭，不会记录。遇到问题先打开开关，" +
                                "再复现一次，日志会随反馈一起上传",
                            style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                            lineHeight = 18.sp,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    SettingsSwitch(
                        enabled = diagnosticsLogEnabled,
                        onEnabledChange = onDiagnosticsLogEnabled,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                            .pressClickable(scale = 0.95f) { pickScreenshot.launch("image/*") }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(if (screenshotBase64 == null) "＋ 附截图" else "换截图",
                            style = XmlyType.Caption, fontWeight = FontWeight.SemiBold,
                            color = XmlyColors.TextSecondary)
                    }
                    if (screenshotBitmap != null) {
                        Spacer(Modifier.width(10.dp))
                        Image(
                            bitmap = screenshotBitmap!!.asImageBitmap(),
                            contentDescription = "已附截图",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(44.dp)
                                .clip(RoundedCornerShape(XmlyRadius.NestedInput)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Box(
                            Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                                .pressClickable(scale = 0.95f) {
                                    screenshotBase64 = null; screenshotBitmap = null
                                }
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text("移除", style = XmlyType.Caption,
                                fontWeight = FontWeight.SemiBold,
                                color = XmlyColors.TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .shadow(12.dp, CircleShape, clip = false,
                                ambientColor = XmlyColors.Accent.copy(alpha = 0.28f),
                                spotColor = XmlyColors.Accent.copy(alpha = 0.34f))
                            .clip(CircleShape)
                            .background(Brush.horizontalGradient(
                                listOf(Color(0xFFF97B4A), XmlyColors.AccentDeep)))
                            .pressClickable(scale = 0.95f) {
                                val text = feedback.trim()
                                when {
                                    feedbackSending -> Unit
                                    text.isBlank() -> feedbackNote = "先写下哪里出错了再发送"
                                    onSubmitFeedback == null -> {
                                        onSaveFeedback(text)
                                        feedbackNote = "草稿已存本机"
                                    }
                                    else -> {
                                        feedbackSending = true
                                        feedbackNote = null
                                        onSaveFeedback(text)
                                        scope.launch {
                                            try {
                                                val id = onSubmitFeedback(
                                                    FeedbackInput(
                                                        content = text,
                                                        steps = feedbackSteps.trim(),
                                                        screenshotBase64 = screenshotBase64,
                                                        // 只在日志开关开着时附带本次日志
                                                        includeDiagnostics = diagnosticsLogEnabled,
                                                    )
                                                )
                                                feedback = ""
                                                feedbackSteps = ""
                                                screenshotBase64 = null
                                                screenshotBitmap = null
                                                onSaveFeedback("")
                                                feedbackNote = "已发送，谢谢反馈（编号 #$id）"
                                                refreshMyFeedback(force = true)
                                            } catch (e: Exception) {
                                                if (e is kotlinx.coroutines.CancellationException) throw e
                                                feedbackNote =
                                                    "发送失败：${e.message ?: "网络不通"}，草稿已保留"
                                            } finally {
                                                feedbackSending = false
                                            }
                                        }
                                    }
                                }
                            }
                            .padding(horizontal = 24.dp, vertical = 11.dp)
                    ) {
                        Text(if (feedbackSending) "发送中…" else "发送反馈", color = Color.White,
                            style = XmlyType.BodyRegular, fontWeight = FontWeight.SemiBold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(feedbackNote ?: if (diagnosticsLogEnabled)
                        "将附带版本/机型/系统/页面/网络与本次诊断日志，不发送账号信息"
                    else "附带版本/机型/系统/页面，不发送账号信息；日志开关关着，不附带日志",
                        style = XmlyType.Meta, color = XmlyColors.TextTertiary,
                        modifier = Modifier.weight(1f), lineHeight = 18.sp)
                }
            }
        }
        // 我的反馈：本机提交过的反馈与处理进度（待处理/处理中/已修复/已拒绝）
        if (onLoadMyFeedback != null || initialMyFeedback != null) {
            Spacer(Modifier.height(28.dp))
            SettingsSection("我的反馈", "处理进度")
            Spacer(Modifier.height(12.dp))
            SettingsCard {
                val items = myFeedback
                when {
                    items == null && myFeedbackError == null -> {
                        Text("正在加载…", style = XmlyType.BodyRegular,
                            color = XmlyColors.TextSecondary,
                            modifier = Modifier.padding(16.dp))
                    }
                    items.isNullOrEmpty() && myFeedbackError != null -> {
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("加载失败：$myFeedbackError",
                                style = XmlyType.BodyRegular,
                                color = XmlyColors.TextSecondary,
                                modifier = Modifier.weight(1f))
                            Spacer(Modifier.width(12.dp))
                            Box(
                                Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                                    .pressClickable(scale = 0.92f) { refreshMyFeedback() }
                                    .padding(horizontal = 14.dp, vertical = 7.dp)
                            ) {
                                Text("重试", style = XmlyType.Caption,
                                    fontWeight = FontWeight.SemiBold,
                                    color = XmlyColors.TextSecondary)
                            }
                        }
                    }
                    items.isNullOrEmpty() -> {
                        Text("还没有提交过反馈，提交后可在这里看处理进度",
                            style = XmlyType.BodyRegular,
                            color = XmlyColors.TextSecondary,
                            modifier = Modifier.padding(16.dp))
                    }
                    else -> {
                        items.forEachIndexed { index, item ->
                            if (index > 0) SettingsDivider()
                            MyFeedbackRow(item)
                        }
                        if (myFeedbackError != null) {
                            SettingsDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("刷新失败：$myFeedbackError",
                                    style = XmlyType.Meta,
                                    color = XmlyColors.TextTertiary,
                                    modifier = Modifier.weight(1f))
                                Box(
                                    Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                                        .pressClickable(scale = 0.92f) { refreshMyFeedback() }
                                        .padding(horizontal = 14.dp, vertical = 7.dp)
                                ) {
                                    Text("重试", style = XmlyType.Caption,
                                        fontWeight = FontWeight.SemiBold,
                                        color = XmlyColors.TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }
        // 给浮动迷你播放器 + 底栏留白，避免最后一张卡被盖住
        Spacer(Modifier.height(bottomInset))
    }
}


/**
 * 跳过片头/片尾自定义秒数行（播放页每本专辑独立设置共用）：
 * 点行展开输入框自己填秒数（0-${'$'}MAX_SKIP_SEC），-5/+5 微调，
 * 保存才生效；填 0 或点关闭即关。不要预设档位循环切换。
 */
@Composable
fun SkipSecondsRow(
    title: String,
    subtitle: String,
    seconds: Int,
    editing: Boolean,
    onToggleEdit: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var text by remember(seconds, editing) {
        mutableStateOf(if (seconds > 0) seconds.toString() else "")
    }
    val parsed = parseSkipSeconds(text)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(
            Modifier.fillMaxWidth().pressClickable(scale = 0.99f, onClick = onToggleEdit),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium,
                    color = XmlyColors.TextPrimary)
                Spacer(Modifier.height(2.dp))
                Text(subtitle, style = XmlyType.Meta, color = XmlyColors.TextSecondary)
            }
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Text(if (seconds > 0) "$seconds 秒" else "关",
                    style = XmlyType.Caption, fontWeight = FontWeight.SemiBold,
                    color = XmlyColors.TextSecondary)
            }
        }
        if (editing) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SkipStepChip("-5") {
                    val cur = parsed ?: 0
                    text = (cur - 5).coerceAtLeast(0).toString()
                }
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.weight(1f).height(48.dp)
                        .clip(RoundedCornerShape(XmlyRadius.NestedInput))
                        .background(XmlyColors.Bg)
                        .border(0.5.dp, XmlyColors.CardBorder,
                            RoundedCornerShape(XmlyRadius.NestedInput))
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (text.isEmpty()) {
                        Text("输入秒数", style = XmlyType.BodyRegular,
                            color = XmlyColors.TextTertiary, textAlign = TextAlign.Center)
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { text = it.filter { c -> c.isDigit() }.take(3) },
                        textStyle = TextStyle(fontSize = 17.sp,
                            color = XmlyColors.TextPrimary, textAlign = TextAlign.Center),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        cursorBrush = SolidColor(XmlyColors.Accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text("秒", style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                Spacer(Modifier.width(10.dp))
                SkipStepChip("+5") {
                    val cur = parsed ?: 0
                    text = (cur + 5).coerceAtMost(MAX_SKIP_SEC).toString()
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                        .pressClickable(scale = 0.95f) { onSave(0) }
                        .padding(horizontal = 18.dp, vertical = 9.dp)
                ) {
                    Text("关闭", style = XmlyType.Caption, fontWeight = FontWeight.SemiBold,
                        color = XmlyColors.TextSecondary)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    if (parsed == null) "填 1-$MAX_SKIP_SEC 的秒数，0 为关"
                    else if (parsed == 0) "保存后关闭"
                    else "保存后跳过 $parsed 秒",
                    style = XmlyType.Meta, color = XmlyColors.TextTertiary,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.clip(CircleShape)
                        .background(if (parsed != null) XmlyColors.Accent else XmlyColors.ChipBg)
                        .pressClickable(scale = 0.95f) { parsed?.let(onSave) }
                        .padding(horizontal = 22.dp, vertical = 9.dp)
                ) {
                    Text("保存", style = XmlyType.Caption, fontWeight = FontWeight.SemiBold,
                        color = if (parsed != null) Color.White else XmlyColors.TextTertiary)
                }
            }
        }
    }
}

@Composable
private fun SkipStepChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(width = 52.dp, height = 48.dp).clip(CircleShape)
            .background(XmlyColors.ChipBg)
            .pressClickable(scale = 0.94f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = XmlyType.BodyRegular, fontWeight = FontWeight.SemiBold,
            color = XmlyColors.TextSecondary)
    }
}


internal fun clearCacheMessage(keepText: Boolean) = if (keepText)
    "将停止所有下载并删除本机缓存的音频。文稿和识别模型会保留。"
else "将停止所有下载，删除本机缓存的音频和全部文稿，包括在线生成的文稿。已下载的识别模型会保留。"

private enum class ClearTarget { Cache, History }

internal data class SettingOption<T>(val value: T, val label: String, val detail: String? = null)

private val themeOptions = listOf(
    SettingOption(ThemeMode.SYSTEM, "跟随系统"),
    SettingOption(ThemeMode.LIGHT, "浅色"),
    SettingOption(ThemeMode.DARK, "深色"),
)
private val qualityOptions = listOf(
    SettingOption(AudioQuality.HIGH, "高音质", "优先 128k，其次 64k"),
    SettingOption(AudioQuality.STANDARD, "标准", "优先 64k，兼顾音质与流量"),
    SettingOption(AudioQuality.DATA_SAVER, "省流量", "优先最低码率，适合弱网"),
)
private val effectOptions = listOf(
    SettingOption(AudioEffectPreset.OFF, "原声", "保留原始声音"),
    SettingOption(AudioEffectPreset.SLEEP, "助眠", "柔化高频，适合夜间收听"),
    SettingOption(AudioEffectPreset.VOCAL, "清澈人声", "减弱低频，让人声更清晰"),
    SettingOption(AudioEffectPreset.SURROUND, "环绕", "拓宽声场，戴耳机更明显"),
)

@Composable
internal fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Text(title, Modifier.padding(start = 6.dp, top = 20.dp, bottom = 9.dp)
        .semantics { heading() }, style = XmlyType.BodyRegular.copy(fontSize = 14.sp), fontWeight = FontWeight.SemiBold,
        color = XmlyColors.TextSecondary)
    SettingsCard(content)
}

@Composable
internal fun PreferenceRow(title: String, value: String? = null, onClick: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .then(if (onClick == null) Modifier else Modifier.pressClickable(0.99f, onClick))
        .padding(horizontal = XmlySpace.CardPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium,
            color = XmlyColors.TextPrimary)
        if (value != null) {
            Spacer(Modifier.width(8.dp))
            Text(value, Modifier.widthIn(max = 144.dp), textAlign = TextAlign.End,
                style = XmlyType.Meta, color = XmlyColors.TextSecondary)
        }
        if (onClick != null) {
            Spacer(Modifier.width(6.dp))
            Icon(MiuixIcons.Regular.ChevronForward, null, Modifier.size(16.dp), tint = XmlyColors.TextTertiary)
        }
    }
}

@Composable
private fun SettingLabel(title: String, detail: String?, modifier: Modifier) {
    Column(modifier) {
        Text(title, style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium, color = XmlyColors.TextPrimary)
        if (detail != null) {
            Spacer(Modifier.height(3.dp))
            Text(detail, style = XmlyType.Meta, color = XmlyColors.TextSecondary)
        }
    }
}

@Composable
internal fun SwitchSetting(title: String, detail: String, checked: Boolean, onChange: ((Boolean) -> Unit)?) {
    Row(Modifier.fillMaxWidth().toggleable(
        value = checked, enabled = onChange != null, role = Role.Switch,
        onValueChange = { onChange?.invoke(it) },
    ).padding(horizontal = XmlySpace.CardPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SettingLabel(title, detail, Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        // 整行只有一个开关焦点，点轨道或文字均能切换。
        SettingsSwitch(enabled = checked, onEnabledChange = null)
    }
}

@Composable
internal fun <T> ChoiceSetting(
    title: String, current: T, options: List<SettingOption<T>>, onChange: ((T) -> Unit)?, hint: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    PreferenceRow(title, options.first { it.value == current }.label,
        onClick = if (onChange == null) null else ({ open = true }))
    if (open && onChange != null) {
        PreferenceDialog(title, onDismiss = { open = false }) {
            if (hint != null) {
                Text(hint, Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    style = XmlyType.Meta, color = XmlyColors.TextSecondary)
            }
            Column(Modifier.selectableGroup()) {
                options.forEach { option ->
                    val selected = current == option.value
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .selectable(selected, role = Role.RadioButton, onClick = {
                            open = false
                            if (!selected) onChange(option.value)
                        }).padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        SettingLabel(option.label, option.detail, Modifier.weight(1f))
                        Spacer(Modifier.width(10.dp))
                        Box(Modifier.size(21.dp).border(if (selected) 6.dp else 1.5.dp,
                            if (selected) XmlyColors.Accent else XmlyColors.TextTertiary, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
internal fun PreferenceDialog(
    title: String,
    onDismiss: () -> Unit,
    dismissLabel: String = "取消",
    onConfirm: (() -> Unit)? = null,
    confirmLabel: String = "确认清空",
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().padding(20.dp)
            .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
            .verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
            Text(title, Modifier.padding(horizontal = 20.dp, vertical = 6.dp).semantics { heading() },
                style = XmlyType.Title, color = XmlyColors.TextPrimary)
            content()
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                    .background(XmlyColors.ChipBg).pressClickable(0.97f, onDismiss),
                    contentAlignment = Alignment.Center) {
                    Text(dismissLabel, style = XmlyType.Body, color = XmlyColors.TextPrimary)
                }
                if (onConfirm != null) {
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
                        .background(XmlyColors.AccentSoft).pressClickable(0.97f, onConfirm),
                        contentAlignment = Alignment.Center) {
                        Text(confirmLabel, style = XmlyType.Body, color = XmlyColors.AccentDeep)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(title, style = XmlyType.Section, color = XmlyColors.TextPrimary)
        Spacer(Modifier.width(8.dp))
        Text(subtitle, style = XmlyType.Caption, color = XmlyColors.TextTertiary)
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
    ) { content() }
}

@Composable
internal fun SettingsDivider() {
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(0.5.dp)
        .background(XmlyColors.Divider))
}

/** 开关轨道由所在行响应点击，反馈页也可以单独使用。 */
@Composable
private fun SettingsSwitch(
    enabled: Boolean,
    onEnabledChange: ((Boolean) -> Unit)?,
) {
    val knobOffset by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (enabled) 22.dp else 0.dp,
        animationSpec = XmlyMotion.tab(),
        label = "settingsSwitch",
    )
    Box(
        Modifier.size(width = 52.dp, height = 30.dp)
            .clip(CircleShape)
            .background(if (enabled) XmlyColors.Accent else XmlyColors.ChipBg)
            .then(
                if (onEnabledChange != null)
                    Modifier.pressClickable(scale = 0.94f) { onEnabledChange(!enabled) }
                else Modifier
            )
            .padding(3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.offset { androidx.compose.ui.unit.IntOffset(knobOffset.roundToPx(), 0) }.size(24.dp)
                .shadow(3.dp, CircleShape, clip = false)
                .clip(CircleShape).background(Color.White)
        )
    }
}

@Composable
private fun MyFeedbackRow(item: MyFeedback) {
    val (label, bg, fg) = when (item.status) {
        "processing", "in_progress" -> Triple(
            "处理中",
            if (XmlyColors.dark) Color(0xFF1D2A3A) else Color(0xFFE3EEFC),
            if (XmlyColors.dark) Color(0xFF7AB3F5) else Color(0xFF1F6FDE),
        )
        "fixed" -> Triple(
            "已修复",
            if (XmlyColors.dark) Color(0xFF1C2E22) else Color(0xFFE2F3E7),
            if (XmlyColors.dark) Color(0xFF6FCF97) else Color(0xFF1E7D46),
        )
        "rejected" -> Triple(
            "已拒绝", XmlyColors.ChipBg, XmlyColors.TextTertiary,
        )
        else -> Triple("待处理", XmlyColors.AccentSoft, XmlyColors.AccentDeep)
    }
    // 进度段：待处理 1/3、处理中 2/3、已修复 3/3；已拒绝不画进度段
    val step = when (item.status) {
        "processing", "in_progress" -> 2
        "fixed" -> 3
        "rejected" -> 0
        else -> 1
    }
    val dateText = remember(item.createdAtSec) {
        if (item.createdAtSec <= 0) "" else java.text.SimpleDateFormat(
            "MM-dd HH:mm", java.util.Locale.CHINA,
        ).format(java.util.Date(item.createdAtSec * 1000))
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                item.summary.ifBlank { "（无摘要）" },
                style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium,
                color = XmlyColors.TextPrimary,
                maxLines = 2, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(12.dp))
            Box(
                Modifier.clip(CircleShape).background(bg)
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(label, style = XmlyType.Caption,
                    fontWeight = FontWeight.SemiBold, color = fg)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text("#${item.id} · $dateText 提交",
            style = XmlyType.Meta, color = XmlyColors.TextTertiary)
        if (step > 0) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { i ->
                    Box(
                        Modifier.weight(1f).height(4.dp).clip(CircleShape)
                            .background(if (i < step) fg else XmlyColors.ChipBg)
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            Row {
                Text("待处理", style = XmlyType.Meta,
                    color = if (step >= 1) fg else XmlyColors.TextTertiary,
                    modifier = Modifier.weight(1f))
                Text("处理中", style = XmlyType.Meta,
                    color = if (step >= 2) fg else XmlyColors.TextTertiary,
                    modifier = Modifier.weight(1f))
                Text("已修复", style = XmlyType.Meta,
                    color = if (step >= 3) fg else XmlyColors.TextTertiary)
            }
        }
    }
}
