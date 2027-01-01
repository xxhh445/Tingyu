package com.lin.xmly.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lin.xmly.api.Track
import com.lin.xmly.data.DownloadStore
import com.lin.xmly.player.PlayerController
import com.lin.xmly.transcript.Paragraph
import com.lin.xmly.transcript.ReadingOptions
import com.lin.xmly.transcript.blockAt
import com.lin.xmly.transcript.hasNearbySpeech
import com.lin.xmly.transcript.highlightDelay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.*

private val ink get() = XmlyColors.TextPrimary
private val lit get() = if (XmlyColors.dark) Color(0xFFFFE2BD) else Color(0xFF882F12)

@Composable
internal fun TranscriptReader(
    player: PlayerController, track: Track, downloads: DownloadStore,
    resolveUrl: suspend (Track) -> String, full: Boolean, active: Boolean, onFull: () -> Unit, back: () -> Unit,
    onAlbum: (() -> Unit)?, backdrop: PlayerBackdrop,
    sizes: TranscriptSizes, onPanel: (ToolPanel) -> Unit,
) {
    var hidden by remember(track.id, full) { mutableStateOf(false) }
    BackHandler(enabled = active) { if (hidden) hidden = false else back() }
    val store = downloads.transcripts
    val options = store.options
    val font = if (full) sizes.book else sizes.focus
    val header = backdrop.ink(0.12f)
    // Keep manual pages stable while recognition fills earlier gaps in the book.
    var heldRows by remember(track.id, full) { mutableStateOf<List<Paragraph>?>(null) }
    val follow = heldRows == null
    fun open(generate: Boolean) {
        val file = if (downloads.isCached(track.id)) downloads.fileFor(track.id) else null
        store.open(track, file, player.transcriptPosition(), generate) { resolveUrl(track) }
    }
    // 只在实际进入文稿页后读取，滑动预览不触发音频请求。
    LaunchedEffect(track.id, active) {
        if (!active) return@LaunchedEffect
        var opened = false
        try {
            player.uiVisible.collect { visible ->
                if (visible) store.readerShown(track.id) else store.readerHidden(track.id)
                if ((!opened && (visible || !options.savePower)) || (visible && store.needsResume(track.id))) {
                    open(false)
                    opened = true
                }
            }
        } finally {
            store.readerHidden(track.id)
        }
    }
    LaunchedEffect(track.id, active, store.running) {
        if (active && store.running) {
            snapshotFlow { player.positionMs to options.offsetMs }.collect { store.follow(track.id, it.first) }
        }
    }
    val ready = store.trackId == track.id
    val next = player.nextForReading
    LaunchedEffect(active, ready, store.complete, options.prepareNext, options.savePower, next?.id) {
        if (active && ready && store.complete && options.prepareNext && next != null) {
            val file = if (downloads.isCached(next.id)) downloads.fileFor(next.id) else null
            store.preload(next, file) { resolveUrl(next) }
        }
    }
    val rows = if (ready) heldRows ?: store.rows else emptyList()
    val missing by remember(ready, rows, follow, store, player) {
        derivedStateOf {
            if (!ready || store.complete || rows.isEmpty() || !follow) false
            else {
                val position = (player.positionMs - options.offsetMs).coerceAtLeast(0)
                blockAt(position) !in store.covered && !rows.hasNearbySpeech(position)
            }
        }
    }
    val canRetry = ready && !store.running && !store.complete
    Column(Modifier.fillMaxSize()
        .padding(horizontal = if (full) 20.dp else 24.dp)) {
        if (!hidden) Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.clickable(onClick = back).height(48.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(MiuixIcons.Regular.Back, "返回", Modifier.size(22.dp), tint = header)
                Spacer(Modifier.width(6.dp))
                Label(if (full) "退出全屏阅读" else "封面", 15, header)
            }
            Spacer(Modifier.weight(1f))
            Action("字号", header) { onPanel(ToolPanel.Font) }
            if (full && rows.isNotEmpty()) Action("隐藏", header) { hidden = true }
            if (!full) {
                Action("全屏阅读", header) { onFull() }
                Box(Modifier.size(44.dp).clip(CircleShape).clickable { onPanel(ToolPanel.More) },
                    contentAlignment = Alignment.Center) {
                    Icon(MiuixIcons.Regular.More, "更多", Modifier.size(22.dp), tint = header)
                }
            }
        }
        if (!full) {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CoverImage(player.currentCoverUrl, Modifier.size(54.dp), 6.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Label(track.title, 17, header, FontWeight.SemiBold)
                    Spacer(Modifier.height(6.dp))
                    Label(player.currentAlbumTitle, 14, header.copy(alpha = 0.82f))
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()
            .then(if (hidden) Modifier.clickable { hidden = false } else Modifier),
            contentAlignment = Alignment.Center) {
            if (rows.isEmpty() || missing) {
                val bodyInk = backdrop.ink(0.42f)
                Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Label(if (!ready || store.running) "正在准备文稿" else "边听边读", 22, bodyInk)
                    Spacer(Modifier.height(12.dp))
                    BasicText(when {
                        !ready -> "正在读取文稿"
                        missing && store.running -> "正在定位当前段落"
                        else -> store.status.ifBlank { "在本机识别" } +
                            if (canRetry && !downloads.isCached(track.id)) "。在线识别会额外使用流量。" else ""
                    }, style = TextStyle(color = bodyInk.copy(alpha = 0.9f), fontSize = 15.sp, lineHeight = 24.sp))
                    if (canRetry) {
                        Spacer(Modifier.height(12.dp))
                        Box(Modifier.clip(CircleShape).background(bodyInk.copy(alpha = 0.14f))) {
                            Action(if (store.covered.isEmpty()) "生成文稿" else "继续识别", bodyInk) { open(true) }
                        }
                    }
                }
            } else key(track.id, full) {
                ReadingPages(rows, player, full, font, follow, active, backdrop, options,
                    onReveal = if (hidden) ({ hidden = false }) else null) { heldRows = if (it) null else rows }
            }
        }
        if (!hidden && ready && (store.running || canRetry && rows.isNotEmpty() && !missing)) {
            val color = backdrop.ink(if (full) 0.71f else 0.62f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (rows.isNotEmpty() || missing) Label(store.status, 13, color)
                }
                if (store.running) Action("停止", color) { store.cancel() }
                else Action("继续识别", color) { open(true) }
            }
        }
        player.errorMessage?.let { Label(it, 13, lit) }
        if (full && !hidden) {
            Row(Modifier.fillMaxWidth().height(48.dp), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Action(if (follow) "跟随中" else "回到当前") { heldRows = if (follow) rows else null }
                Label("左右滑动翻页", 13, ink.copy(alpha = 0.7f))
                Action("${player.speed}×") { onPanel(ToolPanel.Speed) }
            }
        }
        if (full && !hidden) ReaderTransport(player, onAlbum, onPanel) { heldRows = null }
    }
}

@Composable
private fun Label(value: String, size: Int, color: Color = ink, weight: FontWeight = FontWeight.Normal) {
    BasicText(value, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = TextStyle(color = color, fontSize = size.sp, fontWeight = weight))
}

@Composable
private fun Action(label: String, color: Color = ink, click: () -> Unit) {
    Box(Modifier.height(44.dp).widthIn(min = 42.dp).clip(CircleShape).clickable(onClick = click)
        .padding(horizontal = 6.dp), contentAlignment = Alignment.Center) { Label(label, 14, color) }
}

@Composable
private fun ReaderTransport(player: PlayerController, onAlbum: (() -> Unit)?, onPanel: (ToolPanel) -> Unit, follow: () -> Unit) {
    val duration = player.durationMs.coerceAtLeast(0)
    var preview by remember(player.currentTrack?.id) { mutableStateOf<Float?>(null) }
    val fraction = preview ?: (player.positionMs.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
    fun seek(f: Float) {
        if (duration > 0) player.seekTo((f.coerceIn(0f, 1f) * duration).toLong())
        follow()
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Action("−15") { player.seekBy(-15000); follow() }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Canvas(Modifier.fillMaxWidth().height(32.dp)
                .pointerInput(duration) { detectTapGestures { seek(it.x / size.width) } }
                .pointerInput(duration) {
                    detectDragGestures(onDragStart = { preview = (it.x / size.width).coerceIn(0f, 1f) },
                        onDragEnd = { preview?.let { seek(it) }; preview = null },
                        onDragCancel = { preview = null }) { change, _ ->
                        change.consume()
                        preview = (change.position.x / size.width).coerceIn(0f, 1f)
                    }
                }) {
                val y = size.height / 2
                val dot = Offset(size.width * fraction, y)
                drawLine(ink.copy(alpha = 0.22f), Offset(0f,y), Offset(size.width,y), 3.dp.toPx(), StrokeCap.Round)
                drawLine(ink, Offset(0f,y), dot, 3.dp.toPx(), StrokeCap.Round)
                drawCircle(ink, 4.dp.toPx(), dot)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Label(formatMs((duration * fraction).toLong()), 12, ink.copy(alpha = 0.68f))
                Label(formatMs(duration), 12, ink.copy(alpha = 0.68f))
            }
        }
        Action("+15") { player.seekBy(15000); follow() }
    }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clickable(enabled = onAlbum != null) { onAlbum?.invoke() },
            contentAlignment = Alignment.Center) {
            Icon(MiuixIcons.Regular.Playlist, "节目列表", Modifier.size(26.dp), tint = ink)
        }
        Box(Modifier.size(48.dp).clickable { player.playPrev() }, contentAlignment = Alignment.Center) {
            SkipGlyph(false, ink, 25.dp)
        }
        Box(Modifier.size(66.dp).clip(CircleShape).background(ink.copy(alpha = 0.15f))
            .clickable { player.toggle() }, contentAlignment = Alignment.Center) {
            PlayPauseGlyph(player.playWhenReady, ink, 28.dp)
        }
        Box(Modifier.size(48.dp).clickable { player.playNext() }, contentAlignment = Alignment.Center) {
            SkipGlyph(true, ink, 25.dp)
        }
        Action(player.timerLabel() ?: "定时") {
            onPanel(ToolPanel.Timer)
        }
    }
}

// Each page retains absolute offsets so font changes, seeking and word highlighting
// address the same text even if a paragraph continues on the next page.
private data class Book(val text: String, val starts: List<Int>, val stops: List<Int>)

internal fun readingParagraphs(rows: List<Paragraph>): List<String> =
    if (rows.isEmpty()) emptyList() else makeBook(rows, true).text.split("\n\n")

private fun makeBook(rows: List<Paragraph>, full: Boolean): Book {
    val text = StringBuilder()
    val starts = mutableListOf<Int>()
    val stops = mutableListOf<Int>()
    var length = 0
    rows.forEachIndexed { i, row ->
        if (length > 0 && (row.start - rows[i - 1].end > 1800 ||
                length + row.text.length > (if (full) 84 else 46) &&
                (!full || length >= 120 || text.last() in "。？！?!"))) {
            if (full) text.append("\n\n") else stops.add(text.length)
            length = 0
        }
        if (length == 0 && full) text.append("　　")
        starts.add(text.length)
        text.append(row.text)
        length += row.text.length
    }
    stops.add(text.length)
    return Book(text.toString(), starts, stops)
}

private fun ReadingPagination.paginate(
    book: Book, measurer: TextMeasurer, width: Int, height: Int, style: TextStyle,
): List<IntRange> {
    val bounds = Constraints(maxWidth = width)
    return layout(book.text, book.stops) { chunk ->
        val measured = measurer.measure(chunk, style, constraints = bounds)
        var last = 0
        while (last + 1 < measured.lineCount && measured.getLineBottom(last + 1) <= height) last++
        measured.getLineEnd(last)
    }
}

@Composable
private fun ReadingPages(
    rows: List<Paragraph>, player: PlayerController, full: Boolean, font: Int, follow: Boolean, active: Boolean,
    backdrop: PlayerBackdrop, options: ReadingOptions, onReveal: (() -> Unit)?, onFollow: (Boolean) -> Unit,
) {
    // 跟读页只排当前附近的文字，避免每次收到新句都重排一整集。
    val measurer = rememberTextMeasurer(cacheSize = 20)
    val ticking = active && follow && player.isPlaying
    val time by produceState(player.positionMs, player.positionMs, ticking, rows, options.offsetMs, player.speed) {
        value = player.positionMs
        if (ticking) player.uiVisible.collectLatest { visible ->
            if (visible) while (true) {
                val now = player.transcriptPosition()
                value = now
                delay(rows.highlightDelay((now - options.offsetMs).coerceAtLeast(0L), player.speed))
            }
        }
    }
    val adjusted = (time - options.offsetMs).coerceAtLeast(0)
    val match = rows.binarySearchBy(adjusted) { it.start }
    val absolute = if (match >= 0) match else (-match - 2).coerceAtLeast(0)
    val base = if (full) 0 else absolute / 24 * 24
    val window = remember(rows, base, full) {
        if (full) rows else rows.subList(base, minOf(rows.size, base + 24))
    }
    val index = absolute - base
    val book = remember(window, full) { makeBook(window, full) }
    val head = book.starts[index] + window[index].highlighted(adjusted)
    val cursor = maxOf(book.starts[index], head - 1)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val size = font
        val style = TextStyle(
            fontSize = size.sp, lineHeight = (size * options.spacing / 10f).sp,
            fontFamily = readingFont(options.font),
            fontWeight = if (full) FontWeight.Normal else FontWeight.SemiBold,
            letterSpacing = options.tracking.sp,
            color = if (full) ink.copy(alpha = 0.92f) else ink.copy(alpha = 0.5f),
        )
        val width = constraints.maxWidth.coerceAtLeast(1)
        val height = constraints.maxHeight.coerceAtLeast(1)
        val pagination = remember(width, height, style, measurer) { ReadingPagination() }
        val pages = remember(book, pagination) {
            pagination.paginate(book, measurer, width, height, style)
        }
        val found = pages.binarySearch { it.first.compareTo(cursor) }
        val target = if (found >= 0) found else (-found - 2).coerceAtLeast(0)
        val pager = rememberPagerState(initialPage = target) { pages.size }
        val dragged by pager.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragged) { if (dragged) onFollow(false) }
        LaunchedEffect(target, follow, base, dragged) {
            if (follow && !dragged && target != pager.currentPage) {
                if (kotlin.math.abs(target - pager.currentPage) > 1) pager.scrollToPage(target)
                else pager.animateScrollToPage(target)
            }
        }
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(), userScrollEnabled = full,
            verticalAlignment = if (full) Alignment.Top else Alignment.CenterVertically) { page ->
            val range = pages[page]
            val content = remember(book.text, range) { book.text.substring(range).trimEnd('\n') }
            var layout by remember(range, width, style) { mutableStateOf<TextLayoutResult?>(null) }
            var textTop by remember { mutableFloatStateOf(0f) }
            val marked = buildAnnotatedString {
                append(content)
                val begin = if (full) (book.starts[index] - range.first).coerceAtLeast(0) else 0
                val end = (head - range.first).coerceIn(0, content.length)
                val lines = layout ?: return@buildAnnotatedString
                // Use the background under each line, not the system theme alone.
                for (line in 0 until lines.lineCount) {
                    val y = textTop + (lines.getLineTop(line) + lines.getLineBottom(line)) / 2
                    val color = backdrop.ink(y / backdrop.size.height.coerceAtLeast(1))
                    val a = lines.getLineStart(line).coerceAtMost(content.length)
                    val b = lines.getLineEnd(line).coerceAtMost(content.length)
                    if (a >= b) continue
                    val edge = if (color == Color.White) Color.Black else Color.White
                    addStyle(SpanStyle(
                        color = color.copy(alpha = if (full) 0.94f else 0.65f),
                        shadow = Shadow(edge.copy(alpha = 0.5f), Offset.Zero, 5f),
                    ), a, b)
                    val from = maxOf(begin, a)
                    val to = minOf(end, b)
                    if (from < to) addStyle(SpanStyle(color = color,
                        background = if (full) color.copy(alpha = 0.10f) else Color.Transparent), from, to)
                }
            }
            BasicText(marked, style = style, onTextLayout = { layout = it },
                modifier = Modifier.fillMaxWidth().onGloballyPositioned { textTop = it.positionInRoot().y }
                    .pointerInput(range, book, onReveal != null, window) {
                    detectTapGestures { point ->
                        if (onReveal != null) {
                            onReveal()
                            return@detectTapGestures
                        }
                        layout?.let {
                            val offset = range.first + it.getOffsetForPosition(point)
                            val result = book.starts.binarySearch(offset)
                            val row = if (result >= 0) result else (-result - 2).coerceAtLeast(0)
                            val from = window[row].timeAt(offset - book.starts[row])
                            player.seekTo((from + options.offsetMs).coerceAtLeast(0))
                            onFollow(true)
                        }
                    }
                })
        }

    }
}
