package com.lin.xmly.ui

import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import top.yukonga.miuix.kmp.icon.extended.More
import top.yukonga.miuix.kmp.icon.extended.MoreCircle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lin.xmly.api.Album
import com.lin.xmly.api.Anchor
import com.lin.xmly.api.CloudHistoryItem
import com.lin.xmly.api.CommentItem
import com.lin.xmly.api.Track
import com.lin.xmly.api.UserProfile
import com.lin.xmly.data.CachedTrack
import com.lin.xmly.data.HistoryItem
import com.lin.xmly.data.Playlist
import com.lin.xmly.data.ThemeMode
import com.lin.xmly.data.formatBytes
import com.lin.xmly.player.PlayerController
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.AddCircle
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.ContactsCircle
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Messages
import top.yukonga.miuix.kmp.icon.extended.Playlist
import top.yukonga.miuix.kmp.icon.extended.Search

/** 频道图标按分类名选自绘字形（Components.ChannelGlyph 的 kind）。 */
private fun channelIconKind(title: String): Int = when (title) {
    "推荐" -> 0
    "有声书", "有声图书", "人文国学" -> 1
    "相声评书", "娱乐", "广播剧" -> 2
    "音乐" -> 3
    "儿童" -> 4
    "历史" -> 5
    else -> 6
}

/**
 * 搜索历史面板：搜索框聚焦且输入为空时展示在搜索框下方。
 * 点词直接搜，× 删单条，右上角清空全部。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchHistoryPanel(
    history: List<String>,
    onPick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("搜索历史", style = XmlyType.Meta, fontWeight = FontWeight.SemiBold,
                    color = XmlyColors.TextSecondary)
                Spacer(Modifier.weight(1f))
                Text(
                    "清空", style = XmlyType.Meta, color = XmlyColors.TextTertiary,
                    modifier = Modifier.pressClickable(scale = 0.92f) {
                        onClear()
                    }.padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                history.forEach { term ->
                    Row(
                        modifier = Modifier.clip(CircleShape)
                            .background(XmlyColors.ChipBg)
                            .pressClickable(scale = 0.94f) {
                                onPick(term)
                            }
                            .padding(start = 14.dp, end = 8.dp,
                                top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            term, style = XmlyType.BodyRegular,
                            color = XmlyColors.TextPrimary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "×", style = XmlyType.BodyRegular,
                            color = XmlyColors.TextTertiary,
                            modifier = Modifier.pressClickable(scale = 0.85f) {
                                onRemove(term)
                            }.padding(horizontal = 4.dp),
                        )
                    }
                }
            }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    albums: List<Album>,
    loading: Boolean,
    message: String?,
    onSearch: (String) -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onPlayAlbum: ((Album) -> Unit)? = null,
    cloudHistory: List<CloudHistoryItem> = emptyList(),
    history: List<HistoryItem> = emptyList(),
    onPlayHistory: ((Track, String, String?, Long) -> Unit)? = null,
    keyword: String = "",
    onKeywordChange: (String) -> Unit = {},
    channel: Int = 0,
    onChannelChange: (Int) -> Unit = {},
    // 真分类频道（首项「推荐」+ 官网 allCategory），由 MainActivity 拉取；
    // 默认值只是接口回来前的占位顺序，与官网 orderNum 一致。
    channels: List<String> = listOf(
        "推荐", "有声书", "儿童", "相声评书", "音乐", "历史",
        "娱乐", "外语", "个人成长", "商业财经", "广播剧",
    ),
    feedTitle: String = "为你推荐",
    searchResults: Boolean = false,
    // 搜索历史：搜索框聚焦且输入为空时展示，点词直接搜，× 删单条。
    searchHistory: List<String> = emptyList(),
    onRemoveSearchHistory: (String) -> Unit = {},
    onClearSearchHistory: () -> Unit = {},
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
    // 只有播放器中确实选中的集才标记播放或暂停。
    currentTrackId: Long? = null,
    isPlaying: Boolean = false,
    // 加载更多放列表底部，滑到底才出现；浮层常驻会遮挡首页内容。
    canLoadMore: Boolean = false,
    loadMoreLoading: Boolean = false,
    onLoadMore: (() -> Unit)? = null,
) {
    var searchFocused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun submit(term: String) {
        if (term.isBlank()) return
        focus.clearFocus()
        onSearch(term.trim())
    }
    val hour = remember { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val greeting = when (hour) {
        in 5..10 -> "早上好"
        in 11..13 -> "中午好"
        in 14..17 -> "下午好"
        else -> "晚上好"
    }
    // 正在听 / 连续在听：云端与本机合并，按专辑去重。
    // 同一集以时间新的一边为准（倒回去重听也要延续新位置），
    // 不能取较远者把续播顶回早已听过的地方。
    val listening = remember(cloudHistory, history) {
        val cloud = cloudHistory.map {
            ListeningEntry(it.track, it.albumTitle, it.coverUrl,
                it.breakSecond * 1000L, cloud = true, updatedAtMs = it.startedAtMs)
        }
        val local = history.map {
            ListeningEntry(it.track, it.albumTitle, it.coverUrl,
                it.positionMs, cloud = false, updatedAtMs = it.updatedAtMs)
        }
        val merged = LinkedHashMap<Long, ListeningEntry>()
        for (entry in (cloud + local).sortedByDescending { it.updatedAtMs }) {
            val key = if (entry.track.albumId > 0) entry.track.albumId else -entry.track.id
            val existing = merged[key]
            // 已按时间倒序遍历，先到的就是最新记录，直接保留。
            if (existing == null) merged[key] = entry
        }
        merged.values.sortedByDescending { it.updatedAtMs }.take(8)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = XmlySpace.Page),
        verticalArrangement = Arrangement.spacedBy(XmlySpace.Gap),
    ) {
        item {
            PageHeader("听屿") {
                Text(greeting, style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth()
                    .clip(CircleShape)
                    .background(XmlyColors.Card)
                    .border(1.dp, if (searchFocused) XmlyColors.Accent else XmlyColors.CardBorder, CircleShape)
                    .padding(start = 18.dp, end = 8.dp).heightIn(min = 50.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = MiuixIcons.Regular.Search,
                    contentDescription = null,
                    tint = XmlyColors.TextTertiary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (keyword.isEmpty()) {
                        Text("搜索专辑", style = XmlyType.BodyRegular,
                            color = XmlyColors.TextTertiary)
                    }
                    BasicTextField(
                        value = keyword,
                        onValueChange = onKeywordChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            submit(keyword)
                        }),
                        textStyle = XmlyType.BodyRegular.copy(color = XmlyColors.TextPrimary),
                        cursorBrush = SolidColor(XmlyColors.Accent),
                        modifier = Modifier.fillMaxWidth()
                            .onFocusChanged { searchFocused = it.isFocused }.padding(vertical = 12.dp),
                    )
                }
                if (keyword.isNotEmpty()) {
                    Box(Modifier.size(44.dp).clip(CircleShape).semantics { contentDescription = "清空搜索" }
                        .pressClickable { onKeywordChange("") }, contentAlignment = Alignment.Center) {
                        Text("×", style = XmlyType.Title, color = XmlyColors.TextSecondary)
                    }
                    TextAction("搜索", enabled = keyword.isNotBlank(), accent = true) { submit(keyword) }
                }
            }
            if (searchFocused && keyword.isBlank() && searchHistory.isNotEmpty()) {
                SearchHistoryPanel(
                    history = searchHistory,
                    onPick = { term -> onKeywordChange(term); submit(term) },
                    onRemove = onRemoveSearchHistory,
                    onClear = onClearSearchHistory,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                channels.forEachIndexed { i, c ->
                    ChannelPill(c, selected = !searchResults && channel == i, iconKind = channelIconKind(c)) {
                        // 推荐走 guessYouLike 真推荐流，其余走真分类专辑接口
                        focus.clearFocus()
                        onChannelChange(i)
                    }
                }
            }
            if (loading) {
                Spacer(Modifier.height(14.dp))
                Text("加载中…", style = XmlyType.Meta, color = XmlyColors.TextSecondary)
            }
            message?.let {
                Spacer(Modifier.height(14.dp))
                Text(it, style = XmlyType.Meta, color = XmlyColors.Accent, lineHeight = 19.sp)
            }
        }
        if (!searchResults && listening.isNotEmpty() && onPlayHistory != null) {
            item {
                FeedHeading("继续收听", when {
                    listening.all { it.cloud } -> "云端记录"
                    listening.none { it.cloud } -> "本机记录"
                    else -> "云端与本机"
                })
                Spacer(Modifier.height(12.dp))
                ListeningRow(listening, onPlayHistory, currentTrackId, isPlaying)
            }
        }
        if (albums.isNotEmpty() && !(searchResults && loading)) {
            if (!searchResults) {
                item {
                    FeedHeading(feedTitle)
                    Spacer(Modifier.height(XmlySpace.Gap))
                    key(channel, feedTitle) {
                        HeroCarousel(albums.take(5), onOpenAlbum, onPlayAlbum ?: onOpenAlbum)
                    }
                }
                if (albums.size > 5) {
                    item {
                        FeedHeading("热播榜", "按播放量")
                        Spacer(Modifier.height(XmlySpace.Gap))
                        RankCard(remember(albums) { albums.sortedByDescending { it.playCount }.take(5) }, onOpenAlbum)
                    }
                }
            }
            if (searchResults || albums.size > 5) {
                item { FeedHeading(if (searchResults) "搜索结果" else "全部专辑", "${albums.size} 本") }
                itemsIndexed(albums) { _, album ->
                    AlbumRow(album) { onOpenAlbum(album) }
                }
            }
        }
        if (albums.isNotEmpty() && canLoadMore && onLoadMore != null) {
            item {
                Box(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.clip(CircleShape).background(XmlyColors.ChipBg)
                            .border(0.5.dp, XmlyColors.CardBorder, CircleShape)
                            .then(
                                if (loadMoreLoading) Modifier
                                else Modifier.pressClickable(scale = 0.95f) { onLoadMore() }
                            )
                            .padding(horizontal = 22.dp, vertical = 10.dp)
                    ) {
                        Text(
                            if (loadMoreLoading) "加载中…" else "加载更多",
                            style = XmlyType.BodyRegular,
                            fontWeight = FontWeight.SemiBold,
                            color = if (loadMoreLoading) XmlyColors.TextSecondary
                                else XmlyColors.AccentDeep,
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(bottomInset)) }
    }
}

/** 首页继续收听条目：云端/本机历史统一成一种卡片数据。 */
private data class ListeningEntry(
    val track: Track,
    val albumTitle: String,
    val coverUrl: String?,
    val positionMs: Long,
    val cloud: Boolean,
    val updatedAtMs: Long = 0,
)

/** 横向续听卡优先显示专辑和集名，进度按最近一次断点计算。 */
@Composable
private fun ListeningRow(
    entries: List<ListeningEntry>,
    onPlay: (Track, String, String?, Long) -> Unit,
    currentTrackId: Long? = null,
    isPlaying: Boolean = false,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = if (entries.size == 1) maxWidth else (maxWidth * 0.89f).coerceAtMost(376.dp)
        val state = rememberLazyListState()
        LazyRow(state = state, flingBehavior = rememberSnapFlingBehavior(state),
            horizontalArrangement = Arrangement.spacedBy(XmlySpace.Gap)) {
            itemsIndexed(entries, key = { _, e -> e.track.id }) { _, entry ->
                val current = entry.track.id == currentTrackId
                val playing = current && isPlaying
                val duration = entry.track.durationSec * 1000L
                val pos = entry.positionMs.coerceAtLeast(0L)
                val status = when {
                    playing -> "正在播放"
                    current -> "已暂停"
                    duration > 0 && pos >= duration -> "已听完"
                    pos > 0 -> "听至 ${formatMs(pos)}"
                    else -> "继续播放"
                }
                Row(Modifier.width(width)
                    .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
                    .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                    .pressClickable(0.98f) {
                        onPlay(entry.track, entry.albumTitle, entry.coverUrl, entry.positionMs)
                    }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    CoverImage(entry.coverUrl, Modifier.size(76.dp), corner = 14.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(entry.albumTitle.ifBlank { entry.track.title }, style = XmlyType.Body,
                            color = XmlyColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (entry.albumTitle.isNotBlank() && entry.albumTitle != entry.track.title) {
                            Text(entry.track.title, style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(status, style = XmlyType.Caption, fontWeight = FontWeight.Medium,
                            color = if (current) XmlyColors.AccentDeep else XmlyColors.TextSecondary)
                        if (duration > 0) {
                            Spacer(Modifier.height(5.dp))
                            Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(XmlyColors.ChipBg)) {
                                Box(Modifier.fillMaxWidth((pos.toFloat() / duration).coerceIn(0f, 1f))
                                    .height(3.dp).background(XmlyColors.Accent))
                            }
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.size(38.dp).clip(CircleShape).background(XmlyColors.AccentSoft),
                        contentAlignment = Alignment.Center) {
                        PlayPauseGlyph(playing, XmlyColors.AccentDeep, 19.dp)
                    }
                }
            }
        }
    }
}

/** 推荐卡按可见中心定位页点，信息区用渐变压暗封面。 */
@Composable
private fun HeroCarousel(
    albums: List<Album>,
    onOpenAlbum: (Album) -> Unit,
    onPlayAlbum: (Album) -> Unit,
) {
    val state = rememberLazyListState()
    val current by remember(state) {
        derivedStateOf {
            val layout = state.layoutInfo
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull {
                kotlin.math.abs(it.offset + it.size / 2 - center)
            }?.index ?: 0
        }
    }
    Column {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val cardWidth = (maxWidth * 0.88f).coerceAtMost(400.dp)
            LazyRow(
                state = state,
                flingBehavior = rememberSnapFlingBehavior(state),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(albums) { _, album ->
                    Box(
                        Modifier.width(cardWidth).aspectRatio(1.15f)
                            .clip(RoundedCornerShape(XmlyRadius.Card))
                            .pressClickable(scale = 0.985f) { onOpenAlbum(album) }
                    ) {
                        CoverImage(album.coverUrl, Modifier.fillMaxSize(),
                            corner = XmlyRadius.Card, placeholderIconSize = 54.dp)
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                            0f to Color.Transparent, 0.36f to Color.Transparent,
                            0.76f to Color.Black.copy(alpha = 0.68f), 1f to Color.Black.copy(alpha = 0.88f)
                        )))
                        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(album.title, style = XmlyType.Section, lineHeight = 25.sp,
                                    color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    listOfNotNull(
                                        album.anchorName,
                                        if (album.playCount > 0) "${formatCount(album.playCount)}播放" else null,
                                    ).joinToString(" · "),
                                    style = XmlyType.Caption, color = Color.White.copy(alpha = 0.89f),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Box(
                                Modifier.size(48.dp).clip(CircleShape).background(XmlyColors.Accent)
                                    .semantics { contentDescription = "播放${album.title}" }
                                    .pressClickable(scale = 0.92f) { onPlayAlbum(album) },
                                contentAlignment = Alignment.Center,
                            ) { PlayPauseGlyph(playing = false, color = Color.White, size = 19.dp) }
                        }
                    }
                }
            }
        }
        if (albums.size > 1) {
            Spacer(Modifier.height(12.dp))
            val page by animateFloatAsState(current.toFloat(), XmlyMotion.tab(), label = "heroPage")
            Canvas(Modifier.fillMaxWidth().height(5.dp)) {
                val step = 16.dp.toPx()
                val start = (size.width - albums.lastIndex * step) / 2f
                albums.indices.forEach { i ->
                    drawCircle(XmlyColors.TextTertiary.copy(alpha = 0.28f),
                        size.height / 2, Offset(start + i * step, size.height / 2))
                }
                drawRoundRect(XmlyColors.Accent, Offset(start + (page - 0.5f) * step, 0f),
                    Size(step, size.height), CornerRadius(size.height / 2))
            }
        }
    }
}

/** 热播榜（v3）：一张白卡收名次行，第一名橙色名次。 */
@Composable
private fun RankCard(albums: List<Album>, onOpenAlbum: (Album) -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .shadow(6.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                ambientColor = XmlyColors.Shadow.copy(alpha = 0.05f),
                spotColor = XmlyColors.Shadow.copy(alpha = 0.08f))
            .clip(RoundedCornerShape(XmlyRadius.Card))
            .background(XmlyColors.Card)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
            .padding(vertical = 6.dp)
    ) {
        albums.forEachIndexed { i, album ->
            Row(
                Modifier.fillMaxWidth()
                    .pressClickable(scale = 0.99f) { onOpenAlbum(album) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "${i + 1}",
                    style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                    color = when (i) {
                        0 -> XmlyColors.AccentDeep
                        1 -> XmlyColors.Accent
                        2 -> if (XmlyColors.dark) Color(0xFFFFC36C) else Color(0xFFAC690F)
                        else -> XmlyColors.TextTertiary
                    },
                    modifier = Modifier.width(30.dp),
                )
                CoverImage(album.coverUrl, Modifier.size(48.dp), corner = XmlyRadius.CoverSmall)
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f)) {
                    Text(album.title, style = XmlyType.BodyRegular,
                        fontWeight = FontWeight.SemiBold, color = XmlyColors.TextPrimary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        listOfNotNull(
                            if (album.playCount > 0) "${formatCount(album.playCount)}播放" else null,
                            album.anchorName,
                        ).joinToString(" · "),
                        style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (i < albums.lastIndex) {
                Box(Modifier.fillMaxWidth().padding(start = 76.dp, end = 16.dp)
                    .height(0.5.dp).background(XmlyColors.Divider))
            }
        }
    }
}


@Composable
fun AlbumScreen(
    album: Album,
    tracks: List<Track>,
    loading: Boolean,
    message: String?,
    currentTrackId: Long?,
    isPlaying: Boolean = false,
    onBack: () -> Unit,
    onPlayTrack: (Int) -> Unit,
    onLoadMore: (() -> Unit)? = null,
    canLoadMore: Boolean = false,
    cachedIds: Set<Long> = emptySet(),
    downloadProgress: Map<Long, Float> = emptyMap(),
    onToggleDownload: ((Track) -> Unit)? = null,
    onBatchDownload: ((Set<Long>) -> Unit)? = null,
    batchDownloadBusy: Boolean = false,
    onOpenComments: (() -> Unit)? = null,
    onAddToPlaylist: ((Track) -> Unit)? = null,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
    // 曲目加载失败/为空时的重试入口，供 MainActivity 接重新拉曲目；
    // 未传则不显示重试按钮（不放点了没反应的假入口）。
    onRetryTracks: (() -> Unit)? = null,
    subscribed: Boolean = false,
    checkingSubscription: Boolean = false,
    onSubscription: (() -> Unit)? = null,
) {
    // 上滑曲目列表时头部收缩（封面变小、简介/标签收起），给列表让高度
    val trackListState = rememberLazyListState()
    var reversed by rememberSaveable(album.id) { mutableStateOf(false) }
    var picker by remember(album.id) { mutableStateOf<EpisodeMode?>(null) }
    var locatedId by remember(album.id) { mutableStateOf<Long?>(null) }
    LaunchedEffect(locatedId) {
        if (locatedId != null) {
            delay(1600)
            locatedId = null
        }
    }
    val scope = rememberCoroutineScope()
    val current = remember(tracks, currentTrackId) { tracks.indexOfFirst { it.id == currentTrackId } }
    fun locate(index: Int) {
        val row = episodeIndex(index, tracks.size, reversed)
        scope.launch {
            trackListState.scrollToItem(row)
            locatedId = tracks[index].id
        }
    }
    if (tracks.isNotEmpty()) picker?.let { mode ->
        EpisodePicker(mode, tracks, reversed, currentTrackId, cachedIds, downloadProgress.keys.toSet(),
            loading, onLoadMore.takeIf { canLoadMore },
            onJump = { index -> picker = null; locate(index) },
            onDownload = { ids ->
                picker = null
                if (!batchDownloadBusy) onBatchDownload?.invoke(ids)
            },
            onDismiss = { picker = null })
    }
    val windowHeight = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp
    val compact = windowHeight - bottomInset < 460.dp
    val tiny = windowHeight - bottomInset < 330.dp
    val collapse by remember(compact, trackListState) {
        derivedStateOf {
            val first = trackListState.firstVisibleItemIndex
            if (compact || first >= 3) 1f else {
                // 按当前行的实际高度累计，越过第一行时不直接从半展开跳到全收起。
                val rowPx = trackListState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == first }?.size ?: 0
                albumHeaderCollapse(first, trackListState.firstVisibleItemScrollOffset, rowPx)
            }
        }
    }
    Column(
        modifier = Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = XmlySpace.Page)
    ) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GlassCircleButton(onClick = onBack) {
                Icon(MiuixIcons.Regular.Back, "返回", Modifier.size(20.dp), tint = XmlyColors.TextPrimary)
            }
            if (tiny) {
                Text(album.title, Modifier.weight(1f).padding(horizontal = 8.dp), style = XmlyType.Body,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = XmlyColors.TextPrimary)
            } else Spacer(Modifier.weight(1f))
            if (onSubscription != null && album.id > 0) TextAction(
                when {
                    checkingSubscription -> "核对中"
                    subscribed -> "已订阅"
                    else -> "订阅"
                },
                enabled = !checkingSubscription, accent = !subscribed, action = onSubscription,
            )
            if (onOpenComments != null) TextAction("评论", action = onOpenComments)
            if (onBatchDownload != null && tracks.isNotEmpty()) {
                TextAction(if (batchDownloadBusy) "缓存中…" else "批量缓存", !batchDownloadBusy) {
                    picker = EpisodeMode.Download
                }
            }
        }
        if (!tiny) {
            Spacer(Modifier.height((18 - 10 * collapse).dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CoverImage(
                    album.coverUrl,
                    Modifier.size((112 - 60 * collapse).dp).shadow(16.dp, RoundedCornerShape(XmlyRadius.CoverMedium),
                        clip = false,
                        ambientColor = XmlyColors.Accent.copy(alpha = 0.22f),
                        spotColor = XmlyColors.Accent.copy(alpha = 0.28f)),
                    corner = XmlyRadius.CoverMedium,
                )
                Spacer(Modifier.width((18 - 6 * collapse).dp))
                Column(Modifier.weight(1f)) {
                    Text(album.title, style = XmlyType.Title,
                        color = XmlyColors.TextPrimary, maxLines = if (collapse > 0.6f) 1 else 2, overflow = TextOverflow.Ellipsis)
                    album.anchorName?.let {
                        Spacer(Modifier.height(5.dp))
                        Text(it, style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (collapse < 1f) {
                    Spacer(Modifier.height((10 * (1 - collapse)).dp))
                    Row(
                        Modifier.height((30 * (1 - collapse)).dp)
                            .graphicsLayer { alpha = 1 - collapse }
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (album.playCount > 0) MetaChip("${formatCount(album.playCount)} 播放")
                        if (album.trackCount > 0) MetaChip("${album.trackCount} 集")
                        if (album.isPaid) MetaChip("付费", accent = true)
                    }
                    }
                }
            }
            if (collapse < 1f) album.intro?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height((16 * (1 - collapse)).dp))
                Text(it, style = XmlyType.BodyRegular.copy(fontSize = 14.sp),
                    color = XmlyColors.TextSecondary,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 21.sp,
                    modifier = Modifier.heightIn(max = (63 * (1 - collapse)).dp)
                        .graphicsLayer { alpha = 1 - collapse })
            }
        }
        Spacer(Modifier.height((18 - 8 * collapse).dp))
        if (tracks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(CircleShape).background(XmlyColors.Accent)
                    .pressClickable(0.96f) { onPlayTrack(0) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PlayPauseGlyph(false, Color.White, 15.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("播放全部", style = XmlyType.BodyRegular, color = Color.White, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.width(8.dp))
                TextAction("选集") { picker = EpisodeMode.Jump }
                TextAction(if (reversed) "倒序" else "正序") {
                    reversed = !reversed
                    trackListState.requestScrollToItem(0)
                }
                if (current >= 0) TextAction("定位", accent = true) { locate(current) }
            }
            Spacer(Modifier.height(8.dp))
            Text(if (canLoadMore) "已加载 ${tracks.size} 集" else "共 ${tracks.size} 集",
                style = XmlyType.Meta, color = XmlyColors.TextSecondary)
        }
        // 空/错状态不挂满高空白卡：曲目为空时只显示一张紧凑状态卡
        // （加载中/失败原因 + 重试入口），有曲目时错误信息在列表上方
        // 带重试（加载更多失败也能重试）。
        if (loading && tracks.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("加载曲目中…", style = XmlyType.Meta, color = XmlyColors.TextSecondary)
        }
        if (tracks.isNotEmpty()) message?.let {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, style = XmlyType.Meta, color = XmlyColors.Accent,
                    lineHeight = 19.sp, modifier = Modifier.weight(1f))
                if (onRetryTracks != null && !loading) {
                    Spacer(Modifier.width(10.dp))
                    GlassPill("重试") { onRetryTracks() }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        if (tracks.isEmpty()) {
            Column(
                Modifier.fillMaxWidth()
                    .shadow(6.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                        ambientColor = XmlyColors.Shadow.copy(alpha = 0.05f),
                        spotColor = XmlyColors.Shadow.copy(alpha = 0.08f))
                    .clip(RoundedCornerShape(XmlyRadius.Card))
                    .background(XmlyColors.Card)
                    .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                    .padding(20.dp)
            ) {
                Text(
                    when {
                        loading -> "加载曲目中…"
                        message != null -> message
                        else -> "暂无曲目，这个专辑可能已下架或需要登录后查看"
                    },
                    style = XmlyType.BodyRegular,
                    color = if (loading) XmlyColors.TextSecondary else XmlyColors.Accent,
                    lineHeight = 21.sp,
                )
                if (!loading && onRetryTracks != null) {
                    Spacer(Modifier.height(14.dp))
                    GlassPill("重新加载") { onRetryTracks() }
                }
            }
        } else {
        // 曲目收进一张白卡，发丝分隔线，正在播放行橙底 + 均衡器
        LazyColumn(
            state = trackListState,
            modifier = Modifier.fillMaxSize()
                .shadow(6.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                    ambientColor = XmlyColors.Shadow.copy(alpha = 0.05f),
                    spotColor = XmlyColors.Shadow.copy(alpha = 0.08f))
                .clip(RoundedCornerShape(XmlyRadius.Card))
                .background(XmlyColors.Card)
                .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                .padding(vertical = 6.dp),
        ) {
            items(tracks.size, key = { tracks[episodeIndex(it, tracks.size, reversed)].id }) { row ->
                val index = episodeIndex(row, tracks.size, reversed)
                val track = tracks[index]
                val active = track.id == currentTrackId
                val located = track.id == locatedId
                val rowBg by animateColorAsState(
                    targetValue = when {
                        located -> XmlyColors.Accent.copy(alpha = 0.22f)
                        active -> XmlyColors.AccentSoft
                        else -> Color.Transparent
                    },
                    animationSpec = XmlyMotion.fadeInSpec(260), label = "trackActiveBg",
                )
                Column {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(rowBg)
                            .pressClickable(scale = 0.99f) { onPlayTrack(index) }
                            .padding(start = 10.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(34.dp), contentAlignment = Alignment.CenterStart) {
                            if (active) {
                                EqualizerBars(XmlyColors.Accent, playing = isPlaying)
                            } else {
                                Text(
                                    "${index + 1}",
                                    style = XmlyType.BodyRegular,
                                    fontWeight = FontWeight.Medium,
                                    color = XmlyColors.TextTertiary,
                                )
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Text(track.title, style = XmlyType.BodyRegular,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (active) XmlyColors.AccentDeep else XmlyColors.TextPrimary)
                            Spacer(Modifier.height(2.dp))
                            Text(
                                listOfNotNull(
                                    if (active) (if (isPlaying) "播放中" else "已暂停") else null,
                                    formatDuration(track.durationSec),
                                    if (track.playCount > 0) "${formatCount(track.playCount)} 播放" else null,
                                    if (track.isPaid) "付费" else null,
                                ).joinToString(" · "),
                                style = XmlyType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (active) XmlyColors.AccentDeep else XmlyColors.TextSecondary,
                            )
                        }
                        if (onAddToPlaylist != null) {
                            Box(Modifier.size(44.dp).clip(CircleShape).pressClickable { onAddToPlaylist(track) },
                                contentAlignment = Alignment.Center) {
                                Icon(MiuixIcons.Regular.AddCircle, "加入播放列表", Modifier.size(21.dp),
                                    tint = XmlyColors.TextSecondary)
                            }
                        }
                        if (onToggleDownload != null) {
                            val cached = track.id in cachedIds
                            val prog = downloadProgress[track.id]
                            Box(Modifier.heightIn(min = 44.dp).widthIn(min = 44.dp).clip(CircleShape)
                                .pressClickable { onToggleDownload(track) },
                                contentAlignment = Alignment.Center) {
                                if (prog == null && !cached) {
                                    Icon(MiuixIcons.Regular.Download, "缓存本集", Modifier.size(21.dp),
                                        tint = XmlyColors.TextSecondary)
                                } else {
                                    Text(when {
                                        prog == null -> "已缓存"
                                        prog < 0f -> "排队中"
                                        else -> "${(prog * 100).toInt()}%"
                                    }, style = XmlyType.Caption, color = XmlyColors.AccentDeep)
                                }
                            }
                        }
                    }
                    if (row < tracks.lastIndex && !active) {
                        Box(
                            Modifier.fillMaxWidth()
                                .padding(start = 54.dp, end = 20.dp)
                                .height(0.5.dp)
                                .background(XmlyColors.Divider)
                        )
                    }
                }
            }
            if (canLoadMore && onLoadMore != null) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(16.dp)
                            .clip(CircleShape).background(XmlyColors.ChipBg)
                            .pressClickable { onLoadMore() }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("加载更多曲目", style = XmlyType.BodyRegular, color = XmlyColors.TextPrimary) }
                }
            }
            item { Spacer(Modifier.height(bottomInset)) }
        }
        }
    }
}

@Composable
fun PlayerScreen(
    player: PlayerController,
    onBack: () -> Unit,
    onOpenComments: (() -> Unit)? = null,
    currentCached: Boolean = false,
    currentDownloadProgress: Float? = null,
    onToggleCacheCurrent: (() -> Unit)? = null,
    onOpenAlbum: (() -> Unit)? = null,
    onAddCurrentToPlaylist: (() -> Unit)? = null,
    // 跳过片头/片尾每本专辑独立：值是当前专辑的，保存只写当前专辑
    skipIntroSec: Int = 0,
    onSkipIntroSec: ((Int) -> Unit)? = null,
    skipOutroSec: Int = 0,
    onSkipOutroSec: ((Int) -> Unit)? = null,
    skipInitiallyExpanded: Boolean = false,
    downloads: com.lin.xmly.data.DownloadStore? = null,
    resolveReadingUrl: (suspend (com.lin.xmly.api.Track) -> String)? = null,
) {
    val track = player.currentTrack
    val canRead = track != null && downloads != null && resolveReadingUrl != null
    val modes = rememberPagerState { if (canRead) 2 else 1 }
    val scope = rememberCoroutineScope()
    var reading by remember { mutableStateOf(false) }
    LaunchedEffect(canRead) { if (!canRead) reading = false }
    var panel by remember(track?.albumId) {
        mutableStateOf<ToolPanel?>(if (skipInitiallyExpanded) ToolPanel.More else null)
    }
    var editingSkip by remember(panel, track?.albumId) { mutableStateOf<String?>(null) }
    val sizes = rememberTranscriptSizes()
    var artwork by remember(player.currentCoverUrl) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var screen by remember { mutableStateOf(IntSize.Zero) }
    val base = XmlyColors.Bg
    val backdrop = remember(artwork, screen, base) { PlayerBackdrop(artwork, screen, base) }
    val coverPage: @Composable () -> Unit = {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compactCover = maxHeight < 350.dp
            val reserve = if (compactCover) 170.dp else 204.dp
            val side = minOf(264.dp, (maxWidth - 64.dp).coerceAtLeast(0.dp),
                (maxHeight - reserve).coerceAtLeast(84.dp))
            val titleWidth = (maxWidth - 154.dp).coerceIn(0.dp, 190.dp)
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    GlassCircleButton(onClick = onBack) {
                        val ink = XmlyColors.TextPrimary
                        Canvas(Modifier.size(22.dp).semantics { contentDescription = "收起" }) {
                            val mid = Offset(center.x, size.height * 0.66f)
                            for (x in listOf(0.14f, 0.86f)) {
                                drawLine(ink, Offset(size.width * x, size.height * 0.34f), mid,
                                    2.2.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    // 专辑名玻璃药丸（无专辑名不显示空药丸）
                    if (player.currentAlbumTitle.isNotBlank()) Box(
                        // 长专辑名封顶宽度省略，不把返回钮/右侧留白挤没
                        modifier = Modifier.widthIn(max = titleWidth).clip(CircleShape)
                            .background(XmlyColors.GlassFallback)
                            .border(0.8.dp, XmlyColors.GlassBorder, CircleShape)
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text(player.currentAlbumTitle, style = XmlyType.Meta,
                            fontWeight = FontWeight.Medium, color = XmlyColors.TextSecondary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.weight(1f))
                    GlassCircleButton(onClick = { panel = ToolPanel.More }) {
                        Icon(MiuixIcons.Regular.More, "更多", Modifier.size(23.dp), tint = XmlyColors.TextPrimary)
                    }
                }
                Spacer(Modifier.weight(0.65f))
                Spacer(Modifier.height(if (compactCover) 10.dp else 20.dp))
                val coverScale by animateFloatAsState(
                    targetValue = if (player.playWhenReady) 1f else 0.94f,
                    animationSpec = XmlyMotion.playerExpand(), label = "playerCoverScale",
                )
                Box(
                    Modifier.size(side).graphicsLayer {
                        scaleX = coverScale; scaleY = coverScale
                    },
                ) {
                    key(player.artworkRetry) {
                        CoverImage(
                            player.currentCoverUrl,
                            Modifier.fillMaxSize().shadow(
                                32.dp, RoundedCornerShape(XmlyRadius.CoverLarge),
                                clip = false,
                                ambientColor = XmlyColors.Accent.copy(alpha = 0.30f),
                                spotColor = XmlyColors.Accent.copy(alpha = 0.38f),
                            ),
                            corner = XmlyRadius.CoverLarge,
                        )
                    }
                }
                Spacer(Modifier.height(if (compactCover) 12.dp else 26.dp))
                var titleY by remember { mutableStateOf(0.5f) }
                val titleInk = backdrop.ink(titleY)
                Text(track?.title ?: "未在播放", style = if (compactCover) XmlyType.Body else XmlyType.Title,
                    modifier = Modifier.onGloballyPositioned {
                        titleY = (it.positionInRoot().y + it.size.height / 2f) / screen.height.coerceAtLeast(1)
                    },
                    color = titleInk, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center)
                Spacer(Modifier.height(7.dp))
                Text(player.currentAlbumTitle, style = XmlyType.BodyRegular,
                    color = titleInk.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // 加载/失败状态必须看得见：旧版失败时只有 --:--，不知道发生了什么
                when {
                    player.errorMessage != null -> {
                        Spacer(Modifier.height(12.dp))
                        Box(
                            modifier = Modifier.clip(CircleShape)
                                .background(XmlyColors.AccentSoft)
                                .pressClickable(scale = 0.96f) { player.retry() }
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text("${player.errorMessage} · 点这里重试",
                                style = XmlyType.Meta, fontWeight = FontWeight.Medium,
                                color = XmlyColors.AccentDeep, textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    player.isLoading -> {
                        Spacer(Modifier.height(12.dp))
                        Text(player.recoveryMessage ?: "正在加载…", style = XmlyType.Meta, color = XmlyColors.TextSecondary)
                        Spacer(Modifier.height(14.dp))
                    }
                    else -> Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.weight(0.65f))
            }
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { screen = it }) {
        key(player.artworkRetry) {
            CoverImage(
                player.currentCoverUrl, Modifier.fillMaxSize().blur(80.dp),
                corner = 0.dp, placeholderIconSize = 0.dp, onBitmap = { artwork = it },
            )
        }
        Box(Modifier.fillMaxSize().background(playerGradient(base)))
        // 仅上半屏参与翻页，拖动进度条时不会触发封面与跟读页切换。
        BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            val playerMargin = if (maxWidth < 360.dp) 16.dp else 24.dp
            val minHeight = if (reading) 480.dp else 520.dp
            val fit = if (maxHeight < minHeight) Modifier.verticalScroll(rememberScrollState()).height(minHeight)
                else Modifier.fillMaxHeight()
            Column(Modifier.fillMaxWidth().then(fit)) {
                HorizontalPager(
                    state = modes, modifier = Modifier.fillMaxWidth().weight(1f),
                    userScrollEnabled = canRead && !reading,
                ) { page ->
                    Box(Modifier.fillMaxSize().graphicsLayer {
                        val distance = kotlin.math.abs(modes.currentPage - page + modes.currentPageOffsetFraction)
                            .coerceIn(0f, 1f)
                        alpha = 1f - 0.36f * distance
                        scaleX = 1f - 0.035f * distance
                        scaleY = scaleX
                    }) {
                        if (page == 0) {
                            coverPage()
                        } else if (track != null && downloads != null && resolveReadingUrl != null) {
                            TranscriptReader(
                                player, track, downloads, resolveReadingUrl, reading,
                                active = modes.settledPage == 1,
                                onFull = { reading = true },
                                back = {
                                    if (reading) reading = false
                                    else scope.launch { modes.animateScrollToPage(0) }
                                },
                                onAlbum = onOpenAlbum, backdrop = backdrop,
                                sizes = sizes, onPanel = { panel = it },
                            )
                        }
                    }
                }
                if (!reading) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = playerMargin)) {
                        if (canRead) {
                            PageIndicator(modes) { page -> scope.launch { modes.animateScrollToPage(page) } }
                        }
                        key(track?.id) { PlayerProgressSection(player, backdrop) }
                        Spacer(Modifier.height(8.dp))
                        TransportKeys(player)
                        Spacer(Modifier.height(8.dp))
                        PlayerShortcuts(player, onOpenAlbum, onOpenComments) { panel = it }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        var shown by remember { mutableStateOf(ToolPanel.More) }
        LaunchedEffect(panel) { panel?.let { shown = it } }
        val displayedPanel = panel ?: shown
        PlayerSheet(displayedPanel, visible = panel != null, onDismiss = { panel = null }) {
            if (displayedPanel == ToolPanel.Timer) {
                TimerOptions(player) { panel = null }
            } else if (displayedPanel == ToolPanel.Speed) {
                SpeedOptions(player) { panel = null }
            } else if (displayedPanel == ToolPanel.Font) {
                TranscriptSizeRows(sizes)
                downloads?.let { ReadingStyle(it.transcripts.options) }
            } else {
                if (onToggleCacheCurrent != null) {
                    val cacheLabel = when {
                        currentCached -> "删除本集缓存"
                        currentDownloadProgress == null -> "缓存本集"
                        currentDownloadProgress < 0f -> "取消缓存"
                        else -> "取消缓存  ${(currentDownloadProgress * 100).toInt()}%"
                    }
                    SheetAction(MiuixIcons.Regular.Download, cacheLabel) {
                        panel = null
                        onToggleCacheCurrent()
                    }
                }
                if (onAddCurrentToPlaylist != null) {
                    SheetAction(MiuixIcons.Regular.AddCircle, "加入播放列表") {
                        panel = null
                        onAddCurrentToPlaylist()
                    }
                }
                if (onSkipIntroSec != null) SkipSecondsRow(
                    "跳过片头", "仅对此专辑生效", skipIntroSec, editingSkip == "intro",
                    { editingSkip = if (editingSkip == "intro") null else "intro" },
                    { onSkipIntroSec(it); editingSkip = null },
                )
                if (onSkipOutroSec != null) SkipSecondsRow(
                    "跳过片尾", "仅对此专辑生效", skipOutroSec, editingSkip == "outro",
                    { editingSkip = if (editingSkip == "outro") null else "outro" },
                    { onSkipOutroSec(it); editingSkip = null },
                )
                if (canRead) SheetAction(MiuixIcons.Regular.MoreCircle, "文稿字号") {
                    panel = ToolPanel.Font
                }
            }
        }
    }
}

@Composable
internal fun PlayerProgressSection(player: PlayerController, backdrop: PlayerBackdrop) {
    var progressY by remember { mutableStateOf(0.7f) }
    val ink = backdrop.ink(progressY)
    val fraction = if (player.durationMs > 0) {
        (player.positionMs.toFloat() / player.durationMs).coerceIn(0f, 1f)
    } else 0f
    var preview by remember { mutableStateOf<Float?>(null) }
    WaveformProgress(fraction, ink.copy(alpha = 0.35f), onPreview = { preview = it }) { f ->
        if (player.durationMs > 0) player.seekTo((player.durationMs * f).toLong())
    }
    Spacer(Modifier.height(6.dp))
    Row(Modifier.fillMaxWidth().onGloballyPositioned {
        progressY = it.positionInRoot().y / backdrop.size.height.coerceAtLeast(1)
    }) {
        val time = preview?.let { (player.durationMs * it).toLong() } ?: player.positionMs
        Text(formatMs(time), style = XmlyType.Caption, color = ink)
        Spacer(Modifier.weight(1f))
        Text(
            if (player.durationMs > 0) formatMs(player.durationMs) else "--:--",
            style = XmlyType.Caption, color = ink.copy(alpha = 0.85f),
        )
    }
}



@Composable
private fun GlassPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .shadow(10.dp, CircleShape, clip = false,
                ambientColor = XmlyColors.Shadow.copy(alpha = 0.08f),
                spotColor = XmlyColors.Shadow.copy(alpha = 0.12f))
            .clip(CircleShape)
            .background(XmlyColors.GlassFallback)
            .border(0.8.dp, XmlyColors.GlassBorder, CircleShape)
            .pressClickable(scale = 0.94f, onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 11.dp)
    ) {
        Text(text, style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium,
            color = XmlyColors.TextPrimary)
    }
}

@Composable
fun SubscriptionScreen(
    loggedIn: Boolean,
    albums: List<Album>,
    loading: Boolean,
    message: String?,
    onRefresh: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onGoMine: () -> Unit,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding().padding(horizontal = XmlySpace.Page),
        verticalArrangement = Arrangement.spacedBy(XmlySpace.Gap),
    ) {
        item {
            PageHeader("订阅") {
                if (loggedIn) GlassPill(if (loading) "同步中…" else "刷新同步") { if (!loading) onRefresh() }
            }
            if (loggedIn && message == null) Text(
                if (loading) "正在同步喜马拉雅订阅…" else "在专辑详情页点「订阅」即可管理云端订阅",
                style = XmlyType.Meta, color = XmlyColors.TextSecondary)
            message?.let {
                Spacer(Modifier.height(12.dp))
                Text(it, style = XmlyType.Meta, color = XmlyColors.Accent, lineHeight = 19.sp)
            }
            Spacer(Modifier.height(8.dp))
            if (!loggedIn) {
                EmptyCard("还没有登录", "到「我的」登录喜马拉雅账号，即可同步订阅。", "去登录", onGoMine)
            } else if (!loading && albums.isEmpty() && message == null) {
                EmptyCard("暂无订阅", "账号里订阅的专辑会显示在这里。", "重新同步", onRefresh)
            }
        }
        itemsIndexed(albums) { _, album -> AlbumRow(album) { onOpenAlbum(album) } }
        item { Spacer(Modifier.height(bottomInset)) }
    }
}

@Composable
private fun EmptyCard(title: String, body: String, action: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XmlyRadius.Card))
            .background(XmlyColors.Card).border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
            .padding(20.dp)
    ) {
        Text(title, style = XmlyType.Body, color = XmlyColors.TextPrimary)
        Spacer(Modifier.height(6.dp))
        Text(body, style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary, lineHeight = 21.sp)
        Spacer(Modifier.height(14.dp))
        PrimaryPill(action, onClick)
    }
}

@Composable
fun MineScreen(
    loggedIn: Boolean,
    profile: UserProfile?,
    uid: String?,
    qrImageBase64: String?,
    qrMessage: String?,
    qrExpired: Boolean = false,
    onRefreshQr: () -> Unit,
    cookieDraft: String,
    onCookieDraftChange: (String) -> Unit,
    onSaveCookie: () -> Unit,
    onClearCookie: () -> Unit,
    onSync: () -> Unit,
    syncing: Boolean,
    subscriptions: List<Album>,
    likedTracks: List<Track>,
    following: List<Anchor>,
    history: List<HistoryItem>,
    cloudHistory: List<CloudHistoryItem> = emptyList(),
    cloudHistoryMessage: String? = null,
    onOpenAlbum: (Album) -> Unit,
    onPlayTrack: (Track, String, String?, Long) -> Unit,
    onClearHistory: () -> Unit,
    message: String?,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeMode: ((ThemeMode) -> Unit)? = null,
    downloads: List<CachedTrack> = emptyList(),
    downloadsTotalBytes: Long = 0,
    downloadError: String? = null,
    onPlayCached: ((CachedTrack) -> Unit)? = null,
    onDeleteCached: ((CachedTrack) -> Unit)? = null,
    onClearDownloads: (() -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    keepText: Boolean = true,
    onOpenSubscriptions: (() -> Unit)? = null,
    onSearchAnchor: ((Anchor) -> Unit)? = null,
    playlists: List<Playlist> = emptyList(),
    onOpenPlaylist: ((Playlist) -> Unit)? = null,
    onCreatePlaylist: ((String) -> Unit)? = null,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
    onWebLogin: (WebLoginMethod) -> Unit = {},
    onCloseQr: () -> Unit = {},
) {
    var section by rememberSaveable { mutableStateOf(LibraryTab.History) }
    var showLogin by remember(loggedIn) { mutableStateOf(false) }
    var showCookie by remember(loggedIn) { mutableStateOf(false) }
    var showQr by remember(loggedIn) { mutableStateOf(false) }
    if (showQr && showLogin && !loggedIn) {
        androidx.compose.runtime.DisposableEffect(Unit) {
            onRefreshQr()
            onDispose { onCloseQr() }
        }
    }
    var deleteItem by remember { mutableStateOf<CachedTrack?>(null) }
    var downloadLimit by rememberSaveable { mutableIntStateOf(20) }
    val hasPlaylists = onOpenPlaylist != null && onCreatePlaylist != null
    val activeSection = if (!hasPlaylists && section == LibraryTab.Playlists) LibraryTab.History else section
    var showAllHistory by remember { mutableStateOf(false) }
    var showAllFollowing by remember { mutableStateOf(false) }
    var showAllLiked by remember { mutableStateOf(false) }
    var showAllLocalHistory by remember { mutableStateOf(false) }
    var confirmLogout by remember { mutableStateOf(false) }
    var confirmClearDownloads by remember { mutableStateOf(false) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    // 两段确认复位：登录态变化（退出后又登录/登录后退出）全部清掉，
    // 避免回来时按钮还停在「确认退出」一点就真退；进入确认态 4 秒
    // 不点自动取消，下方另有显式「取消」路径。
    LaunchedEffect(loggedIn) {
        confirmLogout = false
        confirmClearDownloads = false
        confirmClearHistory = false
    }
    LaunchedEffect(confirmLogout) {
        if (confirmLogout) { delay(4_000); confirmLogout = false }
    }
    if (confirmClearDownloads && onClearDownloads != null) {
        PreferenceDialog("清空离线缓存？", { confirmClearDownloads = false },
            onConfirm = { confirmClearDownloads = false; onClearDownloads() }) {
            Text(clearCacheMessage(keepText), Modifier.padding(20.dp), style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
        }
    }
    if (confirmClearHistory) {
        PreferenceDialog("清空本机收听历史？", { confirmClearHistory = false },
            onConfirm = { confirmClearHistory = false; onClearHistory() }) {
            Text("未播放时还会清空播放队列，云端历史不受影响。", Modifier.padding(20.dp),
                style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
        }
    }
    deleteItem?.let { item ->
        PreferenceDialog("删除本集缓存？", { deleteItem = null }, onConfirm = {
            deleteItem = null
            onDeleteCached?.invoke(item)
        }, confirmLabel = "删除") {
            Text("将删除《${item.track.title}》的本机音频" + if (keepText) "，保留文稿。" else "和文稿。", Modifier.padding(20.dp),
                style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
        }
    }
    val localByTrack = remember(history) { history.associateBy { it.track.id } }
    @Composable
    fun MineHeader() {
        PageHeader("我的") {
            if (onOpenSettings != null) GlassPill("设置", onOpenSettings)
        }
        Spacer(Modifier.height(8.dp))

        if (loggedIn) {
            VipAccountCard(
                profile = profile, uid = uid, syncing = syncing, onSync = onSync,
                stats = listOf(
                    subscriptions.size to "订阅",
                    likedTracks.size to "喜欢",
                    following.size to "关注",
                    (if (cloudHistory.isNotEmpty()) cloudHistory.size else history.size) to "历史",
                ),
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                message?.let {
                    Text(it, style = XmlyType.Meta, color = XmlyColors.Accent,
                        lineHeight = 19.sp, modifier = Modifier.weight(1f))
                } ?: Spacer(Modifier.weight(1f))
                if (confirmLogout) {
                    Text(
                        "取消",
                        style = XmlyType.Meta, fontWeight = FontWeight.Medium,
                        color = XmlyColors.TextSecondary,
                        modifier = Modifier.pressClickable(scale = 0.94f) {
                            confirmLogout = false
                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                Text(
                    if (confirmLogout) "确认退出" else "退出登录",
                    style = XmlyType.Meta, fontWeight = FontWeight.Medium,
                    color = if (confirmLogout) XmlyColors.AccentDeep
                        else XmlyColors.TextSecondary,
                    modifier = Modifier.pressClickable(scale = 0.94f) {
                        if (confirmLogout) {
                            // 执行前先复位：退出后重新登录不残留确认态
                            confirmLogout = false
                            onClearCookie()
                        } else confirmLogout = true
                    }.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        } else {
            // 在用户选择扫码后才加载二维码和轮询。
            Column(
                modifier = Modifier.fillMaxWidth()
                    .shadow(8.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                        ambientColor = XmlyColors.Shadow.copy(alpha = 0.06f),
                        spotColor = XmlyColors.Shadow.copy(alpha = 0.09f))
                    .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
                    .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier.size(56.dp).clip(CircleShape)
                            .background(Brush.linearGradient(listOf(Color(0xFFFFB59A), XmlyColors.AccentDeep))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(MiuixIcons.Regular.ContactsCircle, null, tint = Color.White,
                            modifier = Modifier.size(32.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("未登录", style = XmlyType.Body, color = XmlyColors.TextPrimary)
                        Spacer(Modifier.height(3.dp))
                        Text("登录后同步订阅和历史",
                            style = XmlyType.Meta, color = XmlyColors.TextSecondary)
                    }
                    TextAction(if (showLogin) "收起" else "登录", accent = true) {
                        showLogin = !showLogin
                        showQr = false
                        showCookie = false
                        onCookieDraftChange("")
                    }
                }
                if (showLogin) {
                    Spacer(Modifier.height(10.dp))
                    if (!showCookie && !showQr) {
                        Text("通过喜马拉雅官方页面登录，登录状态仅保存在本机。",
                            style = XmlyType.Meta, color = XmlyColors.TextSecondary)
                        Spacer(Modifier.height(10.dp))
                        WebLoginMethod.entries.forEach { method ->
                            val sms = method == WebLoginMethod.Sms
                            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (sms) XmlyColors.AccentDeep else XmlyColors.ChipBg)
                                .pressClickable { onWebLogin(method) }.padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center) {
                                Text(method.label, style = XmlyType.Body, color = if (sms && !XmlyColors.dark)
                                    Color.White else if (sms) Color.Black else XmlyColors.TextPrimary)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            TextAction("喜马拉雅扫码") { showQr = true }
                            TextAction("Cookie 登录") { showCookie = true }
                        }
                    } else if (showQr) {
                        Spacer(Modifier.height(6.dp))
                        Text("用喜马拉雅 App 扫一扫确认。登录信息只保存在这台手机上。",
                            style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary, lineHeight = 21.sp)
                        Spacer(Modifier.height(16.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (qrImageBase64 != null) {
                                QrImage(qrImageBase64, Modifier.size(168.dp))
                            } else {
                                Box(
                                    Modifier.size(168.dp).clip(RoundedCornerShape(16.dp)).background(XmlyColors.Bg),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (qrExpired) "二维码已过期" else "二维码生成中…",
                                        style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                                    )
                                }
                            }
                        }
                        qrMessage?.let {
                            Spacer(Modifier.height(12.dp))
                            Text(it, style = XmlyType.Meta, color = XmlyColors.Accent,
                                modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                        }
                        Spacer(Modifier.height(14.dp))
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            GlassPill("刷新二维码", onRefreshQr)
                        }
                    } else {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier.fillMaxWidth().height(76.dp)
                                .clip(RoundedCornerShape(XmlyRadius.NestedInput)).background(XmlyColors.Bg)
                                .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.NestedInput)).padding(14.dp)
                        ) {
                            if (cookieDraft.isEmpty()) {
                                Text("粘贴 Cookie…", style = XmlyType.BodyRegular, color = XmlyColors.TextTertiary)
                            }
                            BasicTextField(
                                value = cookieDraft,
                                onValueChange = onCookieDraftChange,
                                textStyle = TextStyle(fontSize = 13.sp, color = XmlyColors.TextPrimary),
                                cursorBrush = SolidColor(XmlyColors.Accent),
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        PrimaryPill("验证并登录", onSaveCookie)
                    }
                    if (showCookie || showQr) TextAction("其他登录方式") {
                        showQr = false
                        showCookie = false
                        onCookieDraftChange("")
                    }
                }
                message?.let {
                    Spacer(Modifier.height(12.dp))
                    Text(it, style = XmlyType.Meta, color = XmlyColors.Accent, lineHeight = 19.sp)
                }
            }
        }

        // 外观：跟随系统 / 浅色 / 深色
        if (onOpenSettings == null && onThemeMode != null) {
            Spacer(Modifier.height(24.dp))
            SectionTitle("外观", if (XmlyColors.dark) "当前深色" else "当前浅色")
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier.fillMaxWidth().clip(CircleShape).background(XmlyColors.ChipBg).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                listOf(
                    ThemeMode.SYSTEM to "跟随系统",
                    ThemeMode.LIGHT to "浅色",
                    ThemeMode.DARK to "深色",
                ).forEach { (mode, label) ->
                    val selected = themeMode == mode
                    Box(
                        Modifier.weight(1f).clip(CircleShape)
                            .background(if (selected) XmlyColors.Card else Color.Transparent)
                            .pressClickable(scale = 0.96f) { onThemeMode(mode) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = XmlyType.BodyRegular,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) XmlyColors.TextPrimary else XmlyColors.TextSecondary)
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        LibraryTabs(activeSection, hasPlaylists) { section = it }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = XmlySpace.Page).imePadding(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = bottomInset),
    ) {
        item(key = "account") { MineHeader() }
        when (activeSection) {
            LibraryTab.History -> {
                // 云端行显示/起播断点要与本机合并结果一致：本机记录更新时
                // 用本机断点，不能拿云端原始 breakSecond 把进度倒退。
                fun mergedCloudPosition(item: CloudHistoryItem): Long {
                    val local = localByTrack[item.track.id]
                    return if (local != null && local.updatedAtMs >= item.startedAtMs) {
                        local.positionMs
                    } else item.breakSecond * 1000L
                }
                item(key = "recent") {
                    val cloudFirst = cloudHistory.firstOrNull()
                    val localFirst = history.firstOrNull()
                    // 本机刚听的比云端新时继续收听显示本机，不能被旧云端盖掉。
                    val continueLocal = if (
                        localFirst != null &&
                        (cloudFirst == null || localFirst.updatedAtMs > cloudFirst.startedAtMs)
                    ) localFirst else null
                    val continueCloud = if (continueLocal == null) cloudFirst else null
                    if (continueCloud != null || continueLocal != null) {
                        Spacer(Modifier.height(24.dp))
                        SectionTitle("继续收听", if (continueCloud != null) "云端同步" else "本机记录")
                        Spacer(Modifier.height(12.dp))
                        if (continueCloud != null) {
                            val continuePos = mergedCloudPosition(continueCloud)
                            ContinueCard(
                                title = continueCloud.track.title,
                                subtitle = "${continueCloud.group} · 上次听到 " +
                                    formatMs(continuePos) +
                                    if (continueCloud.track.durationSec > 0)
                                        " / ${formatDuration(continueCloud.track.durationSec)}" else "",
                                coverUrl = continueCloud.coverUrl,
                                fraction = if (continueCloud.track.durationSec > 0)
                                    continuePos / 1000f / continueCloud.track.durationSec else 0f,
                            ) {
                                onPlayTrack(continueCloud.track, continueCloud.albumTitle,
                                    continueCloud.coverUrl, continuePos)
                            }
                        } else if (continueLocal != null) {
                            ContinueCard(
                                title = continueLocal.track.title,
                                subtitle = continueLocal.albumTitle +
                                    if (continueLocal.positionMs > 5000)
                                        " · 上次听到 ${formatMs(continueLocal.positionMs)}" else "",
                                coverUrl = continueLocal.coverUrl,
                                fraction = if (continueLocal.track.durationSec > 0)
                                    continueLocal.positionMs / 1000f / continueLocal.track.durationSec else 0f,
                            ) { onPlayTrack(continueLocal.track, continueLocal.albumTitle, continueLocal.coverUrl, 0L) }
                        }
                    }
                    if (loggedIn) {
                        // 收听历史封面墙（v3）+ 全部展开
                        Spacer(Modifier.height(24.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("云端历史", style = XmlyType.Section, color = XmlyColors.TextPrimary)
                            Spacer(Modifier.weight(1f))
                            if (loggedIn && cloudHistory.isNotEmpty()) {
                                Text(
                                    if (showAllHistory) "收起" else "全部 ${cloudHistory.size} 条 ›",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        showAllHistory = !showAllHistory
                                    }.padding(horizontal = 4.dp, vertical = 4.dp),
                                )
                            } else {
                                Text(if (loggedIn) "账号云端同步" else "登录后同步官方历史",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary)
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        when {
                            cloudHistory.isNotEmpty() -> {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(minOf(12, cloudHistory.size)) { index ->
                                        val item = cloudHistory[index]
                                        Column(
                                            Modifier.width(84.dp)
                                                .pressClickable(scale = 0.96f) {
                                                    onPlayTrack(item.track, item.albumTitle, item.coverUrl,
                                                        mergedCloudPosition(item))
                                                }
                                        ) {
                                            CoverImage(item.coverUrl, Modifier.size(84.dp), corner = 18.dp)
                                            Spacer(Modifier.height(8.dp))
                                            Text(item.track.title, style = XmlyType.Meta,
                                                fontWeight = FontWeight.SemiBold, color = XmlyColors.TextPrimary,
                                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Spacer(Modifier.height(2.dp))
                                            Text(item.group, style = XmlyType.Caption, color = XmlyColors.TextTertiary)
                                        }
                                    }
                                }
                            }
                            cloudHistoryMessage != null -> Text(cloudHistoryMessage,
                                style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                            syncing -> Text("正在同步云端历史…",
                                style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                            else -> Text("云端还没有收听记录。在官方 App 听一集，回来点同步就能看到。",
                                style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                        }
                    } else if (history.isEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 36.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(MiuixIcons.Regular.Playlist, null, Modifier.size(34.dp), tint = XmlyColors.TextTertiary)
                            Spacer(Modifier.height(12.dp))
                            Text("听过的节目会显示在这里", style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                        }
                    }
                }
                if (loggedIn && showAllHistory && cloudHistory.isNotEmpty()) {
                    item { Spacer(Modifier.height(16.dp)) }
                    itemsIndexed(cloudHistory, contentType = { _, _ -> "cloud" }) { index, item ->
                        if (index == 0 || item.group != cloudHistory[index - 1].group) {
                            Text(item.group, style = XmlyType.Meta, color = XmlyColors.TextTertiary)
                            Spacer(Modifier.height(8.dp))
                        }
                        val position = mergedCloudPosition(item)
                        TrackMiniRow(
                            item.track.title,
                            item.albumTitle + if (position > 5_000) " · 上次听到 ${formatMs(position)}" else "",
                            item.coverUrl,
                        ) { onPlayTrack(item.track, item.albumTitle, item.coverUrl, position) }
                        Spacer(Modifier.height(10.dp))
                    }
                }
                // 本机历史（听屿里播过的 + 断点）
                if (history.isNotEmpty()) {
                    item(key = "local-header") {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("本机记录", style = XmlyType.Section, color = XmlyColors.TextPrimary)
                                Spacer(Modifier.height(3.dp))
                                Text("听屿里播放过的节目与断点",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary)
                            }
                            if (history.size > 20) {
                                Text(
                                    if (showAllLocalHistory) "收起" else "全部 ${history.size} 条",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        showAllLocalHistory = !showAllLocalHistory
                                    }.padding(horizontal = 6.dp, vertical = 6.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            TextAction("清空") { confirmClearHistory = true }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    items(
                        count = if (showAllLocalHistory) history.size else minOf(20, history.size),
                        key = { "local-${history[it].track.id}" }, contentType = { "local" },
                    ) { index ->
                        val item = history[index]
                        TrackMiniRow(
                            item.track.title,
                            item.albumTitle + if (item.positionMs > 5000) " · 续播 ${formatMs(item.positionMs)}" else "",
                            item.coverUrl,
                        ) { onPlayTrack(item.track, item.albumTitle, item.coverUrl, 0L) }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
            LibraryTab.Favorites -> {
                item(key = "favorites") {
                    if (!loggedIn || (subscriptions.isEmpty() && likedTracks.isEmpty() && following.isEmpty())) {
                        Spacer(Modifier.height(20.dp))
                        Text(when {
                            !loggedIn -> "登录后可查看订阅、喜欢的声音和关注的主播"
                            syncing -> "正在同步收藏…"
                            else -> "暂无订阅、喜欢或关注的内容"
                        }, style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary)
                    }
                    // 关注的主播（v3 单卡行）
                    if (loggedIn && following.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            SectionTitle("关注的主播", "账号云端同步")
                            Spacer(Modifier.weight(1f))
                            if (following.size > 10) {
                                Text(
                                    if (showAllFollowing) "收起" else "全部 ${following.size} 位 ›",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        showAllFollowing = !showAllFollowing
                                    }.padding(horizontal = 4.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Column(
                            Modifier.fillMaxWidth()
                                .shadow(6.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                                    ambientColor = XmlyColors.Shadow.copy(alpha = 0.05f),
                                    spotColor = XmlyColors.Shadow.copy(alpha = 0.08f))
                                .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
                                .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                                .padding(vertical = 4.dp)
                        ) {
                            val visibleFollowing =
                                if (showAllFollowing) following else following.take(10)
                            visibleFollowing.forEachIndexed { i, anchor ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .then(
                                            if (onSearchAnchor != null) {
                                                Modifier.pressClickable(scale = 0.99f) {
                                                    onSearchAnchor(anchor)
                                                }
                                            } else Modifier
                                        )
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CoverImage(anchor.coverUrl, Modifier.size(46.dp), corner = XmlyRadius.CoverSmall)
                                    Spacer(Modifier.width(13.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(anchor.nickname, style = XmlyType.BodyRegular,
                                            fontWeight = FontWeight.SemiBold, color = XmlyColors.TextPrimary,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            listOfNotNull(
                                                if (anchor.albumCount > 0) "${anchor.albumCount}个专辑" else null,
                                                if (anchor.fansCount > 0) "${formatCount(anchor.fansCount)} 粉丝" else null,
                                                if (onSearchAnchor != null) "点看专辑" else null,
                                            ).joinToString(" · "),
                                            style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                                        )
                                    }
                                }
                                if (i < visibleFollowing.lastIndex) {
                                    Box(Modifier.fillMaxWidth().padding(start = 73.dp, end = 14.dp)
                                        .height(0.5.dp).background(XmlyColors.Divider))
                                }
                            }
                        }
                    }

                    if (loggedIn && subscriptions.isNotEmpty()) {
                        Spacer(Modifier.height(24.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            SectionTitle("我的订阅", "账号云端同步")
                            Spacer(Modifier.weight(1f))
                            if (subscriptions.size > 5 && onOpenSubscriptions != null) {
                                Text(
                                    "全部 ${subscriptions.size} 本 ›",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        onOpenSubscriptions()
                                    }.padding(horizontal = 4.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        subscriptions.take(5).forEach { album ->
                            AlbumRow(album) { onOpenAlbum(album) }
                            Spacer(Modifier.height(10.dp))
                        }
                    }

                    if (loggedIn && likedTracks.isNotEmpty()) {
                        Spacer(Modifier.height(18.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            SectionTitle("我喜欢的声音", "账号云端同步")
                            Spacer(Modifier.weight(1f))
                            if (likedTracks.size > 10) {
                                Text(
                                    if (showAllLiked) "收起" else "全部 ${likedTracks.size} 集 ›",
                                    style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                                    modifier = Modifier.pressClickable(scale = 0.94f) {
                                        showAllLiked = !showAllLiked
                                    }.padding(horizontal = 4.dp, vertical = 4.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
                if (loggedIn && likedTracks.isNotEmpty()) {
                    items(if (showAllLiked) likedTracks.size else minOf(10, likedTracks.size),
                        contentType = { "liked" }) { index ->
                        val track = likedTracks[index]
                        TrackMiniRow(track.title, track.albumTitle ?: track.anchorName ?: "", track.coverUrl) {
                            onPlayTrack(track, track.albumTitle.orEmpty(), track.coverUrl, 0L)
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }
            LibraryTab.Downloads -> {
                item(key = "downloads-header") {
                    // 离线缓存：单集缓存列表，断网可播
                    Spacer(Modifier.height(24.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("离线缓存", style = XmlyType.Section, color = XmlyColors.TextPrimary)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                if (downloads.isEmpty()) "在专辑页点「缓存」，节目就能断网听"
                                else "${downloads.size} 集 · 共 ${formatBytes(downloadsTotalBytes)}",
                                style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                            )
                        }
                        if (downloads.isNotEmpty() && onClearDownloads != null) {
                            TextAction("清空") { confirmClearDownloads = true }
                        }
                    }
                    downloadError?.let {
                        Spacer(Modifier.height(10.dp))
                        Text(it, style = XmlyType.Meta, color = XmlyColors.Accent, lineHeight = 19.sp)
                    }
                }
                if (downloads.isNotEmpty()) {
                    item { Spacer(Modifier.height(12.dp)) }
                    items(minOf(downloads.size, downloadLimit),
                        key = { "download-${downloads[it].track.id}" }, contentType = { "download" }) { index ->
                        val item = downloads[index]
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(XmlyRadius.Row))
                                .background(XmlyColors.Card)
                                .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Row))
                                .pressClickable(scale = 0.985f) { onPlayCached?.invoke(item) }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CoverImage(item.coverUrl, Modifier.size(52.dp), corner = XmlyRadius.CoverSmall)
                            Spacer(Modifier.width(13.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.track.title, style = XmlyType.BodyRegular,
                                    fontWeight = FontWeight.Medium, color = XmlyColors.TextPrimary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(3.dp))
                                Text(
                                    listOfNotNull(
                                        item.albumTitle.ifBlank { null },
                                        formatBytes(item.sizeBytes),
                                        if (item.track.durationSec > 0) formatDuration(item.track.durationSec) else null,
                                    ).joinToString(" · "),
                                    style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (onDeleteCached != null) TextAction("删除") { deleteItem = item }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    if (downloads.size > downloadLimit) item {
                        TextAction("显示更多下载", accent = true) { downloadLimit += 20 }
                    }
                }
            }
            LibraryTab.Playlists -> item(key = "playlists") {
                // 播放列表：本机自建多列表，跨专辑连播（未登录也能用）
                if (onOpenPlaylist != null && onCreatePlaylist != null) {
                    Spacer(Modifier.height(24.dp))
                    PlaylistSection(
                        playlists = playlists,
                        onOpen = onOpenPlaylist,
                        onCreate = onCreatePlaylist,
                    )
                }
            }
        }
    }
}

/** VIP 渐变账号卡（v3）：深棕→橙红、装饰光圈、金徽章、四数统计。 */
@Composable
private fun VipAccountCard(
    profile: UserProfile?,
    uid: String?,
    syncing: Boolean,
    onSync: () -> Unit,
    stats: List<Pair<Int, String>>,
) {
    Box(
        Modifier.fillMaxWidth()
            .shadow(16.dp, RoundedCornerShape(28.dp), clip = false,
                ambientColor = Color(0xFFB83A1B).copy(alpha = 0.28f),
                spotColor = Color(0xFFB83A1B).copy(alpha = 0.34f))
            .clip(RoundedCornerShape(28.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF3A1E14), Color(0xFF8A3418), Color(0xFFD94F22))
                )
            )
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            drawCircle(Color.White.copy(alpha = 0.10f), radius = size.width * 0.34f,
                center = androidx.compose.ui.geometry.Offset(size.width * 0.92f, size.height * 0.05f))
            drawCircle(Color.White.copy(alpha = 0.06f), radius = size.width * 0.22f,
                center = androidx.compose.ui.geometry.Offset(size.width * 0.98f, size.height * 0.72f))
        }
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(62.dp).clip(CircleShape)
                        .border(2.dp, Color.White.copy(alpha = 0.75f), CircleShape)
                ) {
                    if (profile?.avatarUrl != null) {
                        CoverImage(profile.avatarUrl, Modifier.fillMaxSize(), corner = 31.dp)
                    } else {
                        Box(
                            Modifier.fillMaxSize()
                                .background(Brush.linearGradient(
                                    listOf(Color(0xFFFFC4A8), Color(0xFFF26430)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(MiuixIcons.Regular.ContactsCircle, null, tint = Color.White,
                                modifier = Modifier.size(36.dp))
                        }
                    }
                }
                Spacer(Modifier.width(15.dp))
                Column(Modifier.weight(1f)) {
                    Text(profile?.nickname ?: "已登录",
                        style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold),
                        color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(7.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.clip(CircleShape)
                                .background(if (profile?.isVip == true) Color(0xFFF7B733)
                                    else Color.White.copy(alpha = 0.22f))
                                .padding(horizontal = 11.dp, vertical = 3.dp)
                        ) {
                            Text(if (profile?.isVip == true) "VIP" else "普通账号",
                                style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold),
                                color = if (profile?.isVip == true) Color(0xFF5A3200) else Color.White)
                        }
                        Spacer(Modifier.width(9.dp))
                        Text(
                            when {
                                profile?.isVip == true ->
                                    vipRemainingText(profile.vipExpireTime, isVip = profile.isVip) ?: "畅听全站"
                                profile != null -> "uid ${profile.uid}"
                                uid != null -> "uid $uid · 同步中"
                                else -> "正在同步账号…"
                            },
                            style = XmlyType.Meta, color = Color.White.copy(alpha = 0.82f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box(
                    Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.18f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                        .pressClickable(scale = 0.94f) { if (!syncing) onSync() }
                        .padding(horizontal = 15.dp, vertical = 8.dp)
                ) {
                    Text(if (syncing) "同步中" else "同步", style = XmlyType.Meta,
                        fontWeight = FontWeight.SemiBold, color = Color.White)
                }
            }
            Spacer(Modifier.height(22.dp))
            Row(Modifier.fillMaxWidth()) {
                stats.forEach { (count, label) ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$count",
                            style = TextStyle(fontSize = 21.sp, fontWeight = FontWeight.Bold),
                            color = Color.White)
                        Spacer(Modifier.height(3.dp))
                        Text(label, style = XmlyType.Caption,
                            color = Color.White.copy(alpha = 0.72f))
                    }
                }
            }
        }
    }
}

/** 继续收听大卡（v3）。 */
@Composable
private fun ContinueCard(
    title: String,
    subtitle: String,
    coverUrl: String?,
    fraction: Float,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                ambientColor = XmlyColors.Shadow.copy(alpha = 0.06f),
                spotColor = XmlyColors.Shadow.copy(alpha = 0.09f))
            .clip(RoundedCornerShape(XmlyRadius.Card)).background(XmlyColors.Card)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
            .pressClickable(scale = 0.985f, onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(coverUrl, Modifier.size(72.dp), corner = XmlyRadius.ContinueCover)
        Spacer(Modifier.width(15.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = XmlyType.Body, color = XmlyColors.TextPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                .background(XmlyColors.ChipBg)) {
                Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(5.dp)
                    .clip(CircleShape)
                    .background(Brush.horizontalGradient(
                        listOf(Color(0xFFF97B4A), XmlyColors.AccentDeep))))
            }
        }
        Spacer(Modifier.width(14.dp))
        Box(
            Modifier.size(46.dp)
                .shadow(10.dp, CircleShape, clip = false,
                    ambientColor = XmlyColors.Shadow.copy(alpha = 0.22f),
                    spotColor = XmlyColors.Shadow.copy(alpha = 0.28f))
                .clip(CircleShape).background(XmlyColors.InverseBg),
            contentAlignment = Alignment.Center,
        ) { PlayPauseGlyph(playing = false, color = XmlyColors.InverseFg, size = 19.dp) }
    }
}

@Composable
private fun SectionTitle(title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(title, style = XmlyType.Section, color = XmlyColors.TextPrimary)
        Spacer(Modifier.width(8.dp))
        Text(subtitle, style = XmlyType.Caption, color = XmlyColors.TextTertiary)
    }
}

@Composable
private fun TrackMiniRow(title: String, subtitle: String, coverUrl: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(XmlyRadius.Row)).background(XmlyColors.Card)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Row))
            .pressClickable(scale = 0.985f, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(coverUrl, Modifier.size(52.dp), corner = XmlyRadius.CoverSmall)
        Spacer(Modifier.width(13.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = XmlyType.BodyRegular, fontWeight = FontWeight.Medium,
                color = XmlyColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(subtitle, style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun PrimaryPill(text: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier.shadow(12.dp, CircleShape, clip = false,
                ambientColor = XmlyColors.Accent.copy(alpha = 0.28f),
                spotColor = XmlyColors.Accent.copy(alpha = 0.34f))
            .clip(CircleShape)
            .background(Brush.horizontalGradient(listOf(Color(0xFFF97B4A), XmlyColors.AccentDeep)))
            .pressClickable(scale = 0.95f, onClick = onClick)
            .padding(horizontal = 26.dp, vertical = 12.dp)
    ) {
        Text(text, color = Color.White, style = XmlyType.BodyRegular, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun QrImage(base64: String, modifier: Modifier = Modifier) {
    val bitmap = remember(base64) {
        runCatching {
            val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color.White)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(16.dp)).padding(14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = "喜马拉雅扫码登录二维码",
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
        } else {
            Text("二维码解析失败，请刷新", style = XmlyType.Meta, color = XmlyColors.Accent)
        }
    }
}

/** 评论页（只读）：专辑评论或单集评论，头像/昵称/内容/点赞/回复数。 */
@Composable
fun CommentsScreen(
    title: String,
    comments: List<CommentItem>,
    total: Int,
    loading: Boolean,
    message: String?,
    canLoadMore: Boolean,
    onBack: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: (() -> Unit)? = null,
    bottomInset: androidx.compose.ui.unit.Dp = 190.dp,
) {
    Column(
        Modifier.fillMaxSize().statusBarsPadding()
            .padding(horizontal = XmlySpace.Page)
    ) {
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassCircleButton(onClick = onBack) {
                Icon(MiuixIcons.Regular.Back, contentDescription = "返回",
                    tint = XmlyColors.TextPrimary, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("评论", style = XmlyType.Title, color = XmlyColors.TextPrimary)
                Spacer(Modifier.height(2.dp))
                Text(
                    if (total > 0) "$title · ${formatCount(total.toLong())} 条" else title,
                    style = XmlyType.Meta, color = XmlyColors.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        when {
            loading && comments.isEmpty() ->
                Text("加载评论中…", style = XmlyType.Meta, color = XmlyColors.TextSecondary)
            message != null && comments.isEmpty() -> {
                Text(message, style = XmlyType.BodyRegular, color = XmlyColors.Accent, lineHeight = 21.sp)
                if (onRetry != null) {
                    Spacer(Modifier.height(12.dp))
                    GlassPill("重新加载") { onRetry() }
                }
            }
            comments.isEmpty() ->
                Text("还没有评论，来听听大家怎么说——这里暂时是空的。",
                    style = XmlyType.BodyRegular, color = XmlyColors.TextSecondary, lineHeight = 21.sp)
            message != null -> {
                // 加载更多失败也要看得见，不能只剩一个无反应的按钮。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(message, style = XmlyType.Meta, color = XmlyColors.Accent,
                        lineHeight = 19.sp, modifier = Modifier.weight(1f))
                    if (onRetry != null) {
                        Spacer(Modifier.width(10.dp))
                        GlassPill("重试") { onRetry() }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        // 空/加载/失败状态上面已有文案，不再挂一张满高空白白卡
        if (comments.isNotEmpty() || canLoadMore) LazyColumn(
            Modifier.fillMaxSize()
                .shadow(6.dp, RoundedCornerShape(XmlyRadius.Card), clip = false,
                    ambientColor = XmlyColors.Shadow.copy(alpha = 0.05f),
                    spotColor = XmlyColors.Shadow.copy(alpha = 0.08f))
                .clip(RoundedCornerShape(XmlyRadius.Card))
                .background(XmlyColors.Card)
                .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Card))
                .padding(vertical = 6.dp),
        ) {
            itemsIndexed(comments) { index, comment ->
                Column(Modifier.fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CoverImage(comment.avatarUrl, Modifier.size(38.dp), corner = 19.dp,
                            placeholderIconSize = 16.dp)
                        Spacer(Modifier.width(11.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // 作者名 weight(fill=false)：长名省略让位，
                                // 「优质」徽章不被挤出/压扁；短名徽章紧跟。
                                Text(comment.author, style = XmlyType.BodyRegular,
                                    fontWeight = FontWeight.SemiBold, color = XmlyColors.TextPrimary,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false))
                                if (comment.isHighQuality) {
                                    Spacer(Modifier.width(7.dp))
                                    MetaChip("优质", accent = true)
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                listOfNotNull(
                                    formatCommentTime(comment.createdAtMs),
                                    comment.region,
                                ).joinToString(" · "),
                                style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                            )
                        }
                    }
                    Spacer(Modifier.height(9.dp))
                    Text(comment.content, style = XmlyType.BodyRegular,
                        color = XmlyColors.TextPrimary, lineHeight = 22.sp)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        listOfNotNull(
                            if (comment.likes > 0) "♥ ${formatCount(comment.likes.toLong())}" else null,
                            if (comment.replyCount > 0) "${formatCount(comment.replyCount.toLong())} 回复" else null,
                        ).joinToString("  ·  ").ifBlank { " " },
                        style = XmlyType.Caption, color = XmlyColors.TextTertiary,
                    )
                }
                if (index < comments.lastIndex) {
                    Box(Modifier.fillMaxWidth().padding(start = 65.dp, end = 16.dp)
                        .height(0.5.dp).background(XmlyColors.Divider))
                }
            }
            if (canLoadMore) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(16.dp)
                            .clip(CircleShape).background(XmlyColors.ChipBg)
                            .pressClickable { onLoadMore() }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(if (loading) "加载中…" else "加载更多评论",
                            style = XmlyType.BodyRegular, color = XmlyColors.TextPrimary)
                    }
                }
            }
            item { Spacer(Modifier.height(bottomInset)) }
        }
    }
}

private fun formatCommentTime(ms: Long): String? {
    if (ms <= 0) return null
    val diff = System.currentTimeMillis() - ms
    val day = 24L * 60 * 60 * 1000
    return when {
        diff < 60_000 -> "刚刚"
        diff < 60 * 60_000 -> "${diff / 60_000} 分钟前"
        diff < day -> "${diff / 3_600_000} 小时前"
        diff < 30 * day -> "${diff / day} 天前"
        else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
            .format(java.util.Date(ms))
    }
}
