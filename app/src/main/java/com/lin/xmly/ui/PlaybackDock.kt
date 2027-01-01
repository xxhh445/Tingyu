package com.lin.xmly.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lin.xmly.player.PlayerController
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ContactsCircle
import top.yukonga.miuix.kmp.icon.extended.Favorites
import top.yukonga.miuix.kmp.icon.extended.Home

/** 内容从底栏下方滑过，底栏不需要每帧截取和模糊页面。 */
@Composable
internal fun PlaybackDock(
    player: PlayerController, tab: Int, modifier: Modifier,
    onPlayer: () -> Unit, onTab: (Int) -> Unit,
) {
    val shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    Column(modifier.fillMaxWidth().shadow(10.dp, shape, clip = false)
        .clip(shape).background(XmlyColors.Card).navigationBarsPadding()
        .padding(horizontal = 16.dp)) {
        // 一次量出最终高度，动画只影响绘制，避免反复回写各页面的 bottomInset。
        AnimatedVisibility(player.currentTrack != null,
            enter = slideInVertically(XmlyMotion.fadeInSpec(180)) { it / 3 } +
                fadeIn(XmlyMotion.fadeInSpec(160)), exit = androidx.compose.animation.ExitTransition.None) {
            MiniPlayer(player, onPlayer)
        }
        val tabs = remember { listOf(MiuixIcons.Regular.Home to "首页",
            MiuixIcons.Regular.Favorites to "订阅", MiuixIcons.Regular.ContactsCircle to "我的") }
        val position by animateFloatAsState(tab.toFloat(), XmlyMotion.tab(), label = "tabPosition")
        val highlight = XmlyColors.AccentSoft
        Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 6.dp).drawBehind {
            val slot = size.width / tabs.size
            val w = minOf(slot - 8.dp.toPx(), 78.dp.toPx())
            val center = (position + 0.5f) * slot
            val x = if (layoutDirection == LayoutDirection.Ltr) center else size.width - center
            drawRoundRect(highlight, Offset(x - w / 2, 0f), Size(w, size.height),
                CornerRadius(size.height / 2))
        }, verticalAlignment = Alignment.CenterVertically) {
            tabs.forEachIndexed { i, (icon, label) ->
                val active = tab == i
                val ink = if (active) XmlyColors.AccentDeep else XmlyColors.TextSecondary
                Column(Modifier.weight(1f).semantics {
                    role = Role.Tab
                    selected = active
                }.pressClickable(0.95f) { onTab(i) }.heightIn(min = 56.dp).padding(vertical = 5.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(icon, null, Modifier.size(23.dp), tint = ink)
                    Spacer(Modifier.height(2.dp))
                    Text(label, style = XmlyType.Caption, color = ink,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayer(player: PlayerController, onPlayer: () -> Unit) {
    val track = player.currentTrack ?: return
    val playing = player.playWhenReady
    Column {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).pressClickable(0.985f, onPlayer).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.runtime.key(player.artworkRetry) {
                    CoverImage(player.currentCoverUrl, Modifier.size(48.dp), corner = 12.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(track.title, style = XmlyType.BodyRegular, fontWeight = FontWeight.SemiBold,
                        color = XmlyColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(player.recoveryMessage ?: if (!playing && player.positionMs > 5000) "听至 ${formatMs(player.positionMs)} · 继续播放"
                        else player.currentAlbumTitle, style = XmlyType.Caption,
                        color = XmlyColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(Modifier.size(48.dp).semantics { contentDescription = if (playing) "暂停" else "播放" }
                .pressClickable(0.92f) { player.toggle() }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp).background(XmlyColors.InverseBg, CircleShape),
                    contentAlignment = Alignment.Center) {
                    PlayPauseGlyph(playing, XmlyColors.InverseFg, 20.dp)
                }
            }
            val canSkip = player.hasNext || player.queueContextLoading || player.queueHasMore
            Box(Modifier.size(48.dp).semantics {
                contentDescription = "下一集"
                if (!canSkip) disabled()
            }.then(if (canSkip) Modifier.pressClickable(0.92f) { player.playNext() } else Modifier),
                contentAlignment = Alignment.Center) {
                SkipGlyph(true, XmlyColors.TextPrimary.copy(alpha = if (canSkip) 1f else 0.3f), 24.dp)
            }
        }
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            val duration = player.durationMs
            val fraction = if (duration > 0) (player.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
            drawRect(XmlyColors.ChipBg)
            drawRect(XmlyColors.Accent, size = Size(size.width * fraction, size.height))
        }
    }
}
