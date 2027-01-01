package com.lin.xmly.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.semantics.selected
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lin.xmly.data.SettingsStore
import com.lin.xmly.data.PlaybackPrefs
import com.lin.xmly.player.ListeningPolicy
import java.util.Calendar
import com.lin.xmly.player.PlayerController
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.*

@Stable
internal class TranscriptSizes(private val settings: SettingsStore) {
    var focus by mutableIntStateOf(settings.transcriptSize(false))
        private set
    var book by mutableIntStateOf(settings.transcriptSize(true))
        private set

    fun change(full: Boolean, value: Int) {
        val sp = value.coerceIn(14, 36)
        if (full) book = sp else focus = sp
        settings.saveTranscriptSize(full, sp)
    }
}

@Composable
internal fun rememberTranscriptSizes(): TranscriptSizes {
    val context = LocalContext.current.applicationContext
    return remember(context) { TranscriptSizes(SettingsStore(context)) }
}

@Composable
internal fun TranscriptSizeRows(sizes: TranscriptSizes) {
    for (full in listOf(false, true)) {
        val size = if (full) sizes.book else sizes.focus
        val label = if (full) "全屏阅读" else "播放器跟读"
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicText(label, Modifier.weight(1f), style = XmlyType.BodyRegular.copy(color = XmlyColors.TextPrimary))
            Row(Modifier.clip(CircleShape).background(XmlyColors.ChipBg),
                verticalAlignment = Alignment.CenterVertically) {
                for (delta in listOf(-1, 0, 1)) {
                    val enabled = delta != 0 && size + delta in 14..36
                    val action = if (delta == 0) Modifier else Modifier
                        .semantics { contentDescription = label + if (delta > 0) "增大字号" else "减小字号" }
                        .clickable(enabled = enabled) { sizes.change(full, size + delta) }
                    Box(Modifier.size(44.dp).then(action), contentAlignment = Alignment.Center) {
                        BasicText(when (delta) { -1 -> "−"; 1 -> "+"; else -> "$size" },
                            style = TextStyle(fontSize = if (delta == 0) 16.sp else 22.sp,
                                fontWeight = FontWeight.Medium, color = if (delta == 0 || enabled)
                                    XmlyColors.TextPrimary else XmlyColors.TextTertiary))
                    }
                }
            }
        }
    }
}

@Composable
private fun SeekButton(forward: Boolean, color: Color, clicked: () -> Unit) {
    Box(Modifier.size(48.dp).semantics { contentDescription = if (forward) "快进15秒" else "快退15秒" }
        .pressClickable(scale = 0.9f, onClick = clicked), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(27.dp)) {
            val w = size.width
            val stroke = 1.8.dp.toPx()
            drawArc(color, if (forward) -45f else -135f, if (forward) 315f else -315f,
                useCenter = false, style = Stroke(stroke, cap = StrokeCap.Round))
            val x = w * 0.5f
            val dx = w * if (forward) -0.14f else 0.14f
            for (y in listOf(-0.13f, 0.13f))
                drawLine(color, Offset(x, 0f), Offset(x + dx, w * y), stroke, StrokeCap.Round)
        }
        BasicText("15", style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = color))
    }
}

@Composable
internal fun TransportKeys(player: PlayerController, modifier: Modifier = Modifier, onSeek: () -> Unit = {}) {
    val color = XmlyColors.TextPrimary
    Row(modifier.fillMaxWidth().height(82.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        SeekButton(false, color.copy(alpha = 0.82f)) { player.seekBy(-15000); onSeek() }
        Box(Modifier.size(48.dp).semantics { contentDescription = "上一集" }
            .pressClickable(0.9f) { player.playPrev() }, contentAlignment = Alignment.Center) {
            SkipGlyph(false, color, 28.dp)
        }
        Box(Modifier.size(70.dp).shadow(10.dp, CircleShape, ambientColor = Color.Black.copy(0.15f),
            spotColor = Color.Black.copy(0.2f)).clip(CircleShape).background(color)
            .semantics { contentDescription = if (player.playWhenReady) "暂停" else "播放" }
            .pressClickable(0.93f) { player.toggle() }, contentAlignment = Alignment.Center) {
            PlayPauseGlyph(player.playWhenReady, XmlyColors.InverseFg, 29.dp)
        }
        Box(Modifier.size(48.dp).semantics { contentDescription = "下一集" }
            .pressClickable(0.9f) { player.playNext() }, contentAlignment = Alignment.Center) {
            SkipGlyph(true, color, 28.dp)
        }
        SeekButton(true, color.copy(alpha = 0.82f)) { player.seekBy(15000); onSeek() }
    }
}

@Composable
internal fun PlayerShortcuts(player: PlayerController, onAlbum: (() -> Unit)?, onComments: (() -> Unit)?, onPanel: (ToolPanel) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
        .background(XmlyColors.Card.copy(alpha = 0.58f), RoundedCornerShape(24.dp))
        .padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically) {
        if (onAlbum != null) Shortcut("列表", MiuixIcons.Regular.Playlist, click = onAlbum)
        Shortcut("倍速", value = "${player.speed}×", active = player.speed != 1f) { onPanel(ToolPanel.Speed) }
        val timer = player.timerLabel()
        Shortcut("定时", MiuixIcons.Regular.Timer, value = timer,
            active = timer != null) { onPanel(ToolPanel.Timer) }
        if (onComments != null) Shortcut("评论", MiuixIcons.Regular.Messages, click = onComments)
    }
}

@Composable
private fun Shortcut(label: String, icon: ImageVector? = null, value: String? = null,
                     active: Boolean = false, click: () -> Unit) {
    val color = if (active) XmlyColors.AccentDeep else XmlyColors.TextPrimary.copy(alpha = 0.84f)
    Column(Modifier.width(62.dp).height(58.dp).clip(RoundedCornerShape(16.dp))
        .pressClickable(0.94f, click), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.height(26.dp), contentAlignment = Alignment.Center) {
            if (value != null) BasicText(value, maxLines = 1,
                style = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = color))
            else if (icon != null) Icon(icon, null, Modifier.size(24.dp), tint = color)
        }
        Spacer(Modifier.height(4.dp))
        BasicText(label, style = XmlyType.Caption.copy(color = color))
    }
}

@Composable
internal fun PageIndicator(pages: PagerState, onPage: (Int) -> Unit) {
    val color = XmlyColors.TextPrimary
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        repeat(2) { page ->
            Box(Modifier.size(44.dp, 36.dp).semantics {
                contentDescription = if (page == 0) "显示封面" else "显示跟读"
                selected = pages.settledPage == page
            }.pressClickable { onPage(page) },
                contentAlignment = if (page == 0) Alignment.CenterEnd else Alignment.CenterStart) {
                Canvas(Modifier.padding(horizontal = 4.dp).size(17.dp, 5.dp)) {
                    val progress = (pages.currentPage + pages.currentPageOffsetFraction).coerceIn(0f, 1f)
                    val active = if (page == 0) 1 - progress else progress
                    val w = (6 + 11 * active).dp.toPx()
                    drawRoundRect(color.copy(alpha = 0.3f + active * 0.55f),
                        Offset(if (page == 0) size.width - w else 0f, 0f),
                        androidx.compose.ui.geometry.Size(w, size.height),
                        androidx.compose.ui.geometry.CornerRadius(size.height / 2))
                }
            }
        }
    }
}

internal enum class ToolPanel(val title: String) {
    More("更多操作"), Font("文稿字号"), Speed("播放倍速"), Timer("睡眠定时")
}

internal fun PlayerController.timerLabel(): String? = when {
    sleepEpisodes == 1 -> "本集"
    sleepEpisodes > 1 -> "余 ${sleepEpisodes} 集"
    sleepRemainingMs >= 3_600_000L -> "${(sleepRemainingMs + 59_999) / 60_000}分"
    sleepTimerMinutes > 0 -> formatMs(sleepRemainingMs)
    else -> null
}

@Composable
private fun OptionRow(labels: List<String>, selected: Int = -1, select: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { index, label ->
            val chosen = index == selected
            Box(Modifier.weight(1f).heightIn(min = 48.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(if (chosen) XmlyColors.AccentDeep.copy(alpha = 0.14f) else XmlyColors.ChipBg)
                .semantics { this.selected = chosen }
                .pressClickable { select(index) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                BasicText(label, style = XmlyType.Meta.copy(fontWeight = FontWeight.SemiBold,
                    color = if (chosen) XmlyColors.AccentDeep else XmlyColors.TextPrimary))
            }
        }
    }
}

@Composable
private fun OptionHint(hint: String) {
    BasicText(hint, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        style = XmlyType.Meta.copy(color = XmlyColors.TextSecondary))
}

@Composable
internal fun SpeedOptions(player: PlayerController, close: () -> Unit) {
    OptionHint(if ((player.currentTrack?.albumId ?: 0) > 0) "自动记住这本专辑的倍速" else "设置默认播放倍速")
    val speeds = PlaybackPrefs.SPEEDS
    OptionRow(speeds.map { "${it}×" }, speeds.indexOf(player.speed)) {
        player.selectSpeed(speeds[it])
        close()
    }
}

@Composable
internal fun TimerOptions(player: PlayerController, close: () -> Unit) {
    val context = LocalContext.current
    var pickTime by remember { mutableStateOf(false) }
    val durations = listOf(15, 30, 45, 60)
    val counts = listOf(1, 2, 3, 5)
    val summary = when {
        player.sleepEpisodes > 0 -> "还剩 ${player.sleepEpisodes} 集，包含当前集"
        player.sleepTimerMinutes > 0 -> "剩余 ${formatMs(player.sleepRemainingMs)}"
        else -> "选择时长"
    }
    OptionHint(summary)
    OptionRow(durations.map { "${it} 分钟" }) {
        player.sleepAfterMinutes(durations[it])
        close()
    }
    OptionHint("按集停止，包含当前集")
    OptionRow(counts.map { if (it == 1) "听完本集" else "${it} 集" }, counts.indexOf(player.sleepEpisodes)) {
        player.sleepAfterEpisodes(counts[it])
        close()
    }
    SheetAction(MiuixIcons.Regular.Timer, "指定时刻停止") { pickTime = true }
    if (player.timerLabel() != null) {
        Box(Modifier.fillMaxWidth().height(48.dp).pressClickable {
            player.sleepAfterMinutes(0)
            close()
        }, contentAlignment = Alignment.Center) {
            BasicText("关闭定时", style = XmlyType.Body.copy(color = XmlyColors.AccentDeep))
        }
    }
    if (pickTime) DisposableEffect(context) {
        val initial = Calendar.getInstance().apply { add(Calendar.MINUTE, 30) }
        val dialog = android.app.TimePickerDialog(context, { _, hour, minute ->
            player.sleepAt(ListeningPolicy.nextClockTime(Calendar.getInstance(), hour, minute))
            close()
        }, initial.get(Calendar.HOUR_OF_DAY), initial.get(Calendar.MINUTE), true)
        dialog.setTitle("指定时刻停止 · 已过的时间按明天计算")
        dialog.setOnDismissListener { pickTime = false }
        dialog.show()
        onDispose { dialog.dismiss() }
    }
}

@Composable
internal fun PlayerSheet(panel: ToolPanel, visible: Boolean, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(visible) { onDismiss() }
    AnimatedVisibility(visible = visible, enter = fadeIn(XmlyMotion.fadeInSpec(190)), exit = fadeOut(XmlyMotion.fadeOutSpec(160))) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
                onClick = onDismiss))
    }
    Box(Modifier.fillMaxSize().statusBarsPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(visible = visible, enter = slideInVertically(XmlyMotion.fadeInSpec(250)) { it },
            exit = slideOutVertically(XmlyMotion.fadeOutSpec(190)) { it }) {
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                .background(XmlyColors.Card)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                .navigationBarsPadding().verticalScroll(rememberScrollState())
                .padding(top = 10.dp, bottom = 18.dp, start = 8.dp, end = 8.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(34.dp, 4.dp)
                    .clip(CircleShape).background(XmlyColors.TextTertiary.copy(alpha = 0.4f)))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(52.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    BasicText(panel.title, Modifier.weight(1f),
                        style = XmlyType.Title.copy(color = XmlyColors.TextPrimary))
                    BasicText("完成", Modifier.clickable(onClick = onDismiss).padding(vertical = 12.dp),
                        style = XmlyType.BodyRegular.copy(color = XmlyColors.AccentDeep))
                }
                content()
            }
        }
    }
}

@Composable
internal fun SheetAction(icon: ImageVector, name: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressClickable(0.98f, onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = XmlyColors.TextPrimary)
        Spacer(Modifier.width(14.dp))
        BasicText(name, style = XmlyType.BodyRegular.copy(color = XmlyColors.TextPrimary))
    }
}
