package com.lin.xmly.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lin.xmly.api.Album
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.blendColors
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.ChevronForward
import top.yukonga.miuix.kmp.icon.extended.Music
import java.net.HttpURLConnection
import java.net.URL

/**
 * 渲染测试降级开关：Robolectric 的 RuntimeShader 编译 miuix-blur
 * 着色器会失败，真机正常。测试时置 true 走半透明降级玻璃，
 * 布局/文字/底栏亮度照常可查；生产默认 false 用真 backdrop。
 */
// 官方模拟器的图形后端可能将模糊层渲染为横向亮条，遮住底栏文字。
internal var forceGlassFallback = android.os.Build.HARDWARE == "ranchu" ||
    android.os.Build.HARDWARE == "goldfish"

/**
 * 按压回弹：HyperOS 式轻缩放（0.97）+ 弹簧，不用系统水波纹。
 * 同一组件实例约 300ms 防抖：双击返回不连退两页、缓存键连点不误取消；
 * 防抖只认本实例，播放页上下集等不同格子连点互不影响。
 */
@Composable
fun Modifier.pressClickable(scale: Float = 0.97f, onClick: () -> Unit): Modifier {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(
        targetValue = if (pressed) scale else 1f,
        animationSpec = if (pressed) XmlyMotion.fadeInSpec(80) else XmlyMotion.press(),
        label = "pressScale",
    )
    val lastClickAtMs = remember { mutableLongStateOf(0L) }
    val currentOnClick by rememberUpdatedState(onClick)
    return this
        .graphicsLayer { scaleX = s; scaleY = s }
        .clickable(interactionSource = interaction, indication = null) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastClickAtMs.longValue != 0L && now - lastClickAtMs.longValue < 300L) return@clickable
            lastClickAtMs.longValue = now
            currentOnClick()
        }
}

/** 极简图片加载（轻量，不引 Coil）：字节上限 LRU + 失败负缓存。 */
private val bitmapCache = object : LinkedHashMap<String, Bitmap>(64, 0.75f, true) {}
private var bitmapCacheBytes = 0L
private const val BITMAP_CACHE_MAX_BYTES = 48L * 1024 * 1024
private val coverNegativeCache = mutableMapOf<String, Long>()
// A fixed pool keeps coordination bounded even after browsing thousands of URLs.
private val coverLocks = Array(64) { Mutex() }
private val coverIO = Dispatchers.IO.limitedParallelism(4)
private val coverBuckets = intArrayOf(1024, 768, 384, 192)

/**
 * 封面按显示尺寸分档解码（2026-12-29 修复划走回来重加载）：
 * 旧版所有封面统一解到 1400px，一张约 7.8MB，48MB 缓存只装得下
 * 约 6 张，列表划走几屏就被 LRU 挤掉、划回来重新走网络。
 * 小图（行/迷你播放器）解 192 档约 0.15MB，缓存能装几百张。
 */
internal fun coverBucketPx(displayPx: Int): Int = when {
    displayPx <= 192 -> 192
    displayPx <= 384 -> 384
    displayPx <= 768 -> 768
    else -> 1024
}

internal fun coverSampleSize(srcW: Int, srcH: Int, targetPx: Int): Int {
    var sample = 1
    while (maxOf(srcW, srcH) / (sample * 2) >= targetPx) sample *= 2
    return sample
}

private fun cacheKey(url: String, bucketPx: Int) = "$url@$bucketPx"

/** 取缓存：优先不小于目标档的（大图缩小显示不糊），没有再拿小档垫底。 */
private fun cachedBitmap(url: String, bucketPx: Int): Bitmap? = synchronized(bitmapCache) {
    for (b in coverBuckets) {
        if (b >= bucketPx) bitmapCache[cacheKey(url, b)]?.let { return it }
    }
    for (b in coverBuckets) {
        if (b < bucketPx) bitmapCache[cacheKey(url, b)]?.let { return it }
    }
    null
}

private fun hasCachedAtLeast(url: String, bucketPx: Int): Boolean = synchronized(bitmapCache) {
    coverBuckets.any { it >= bucketPx && bitmapCache.containsKey(cacheKey(url, it)) }
}

internal fun trimCoverCache(limit: Long) = synchronized(bitmapCache) {
    val iterator = bitmapCache.entries.iterator()
    while (bitmapCacheBytes > limit && iterator.hasNext()) {
        bitmapCacheBytes -= iterator.next().value.allocationByteCount
        iterator.remove()
    }
}

private fun putBitmap(url: String, bucketPx: Int, bmp: Bitmap) = synchronized(bitmapCache) {
    for (size in coverBuckets) {
        if (size <= bucketPx) bitmapCache.remove(cacheKey(url, size))?.let {
            bitmapCacheBytes -= it.allocationByteCount
        }
    }
    bitmapCache[cacheKey(url, bucketPx)] = bmp
    bitmapCacheBytes += bmp.allocationByteCount
    trimCoverCache(BITMAP_CACHE_MAX_BYTES)
}

private suspend fun loadCoverBitmap(url: String, bucketPx: Int): Bitmap? {
    if (hasCachedAtLeast(url, bucketPx)) return cachedBitmap(url, bucketPx)
    val lock = coverLocks[url.hashCode().and(coverLocks.lastIndex)]
    return lock.withLock {
        if (hasCachedAtLeast(url, bucketPx)) return cachedBitmap(url, bucketPx)
        val failedAt = synchronized(coverNegativeCache) { coverNegativeCache[url] }
        if (failedAt != null && System.currentTimeMillis() - failedAt < 5 * 60_000) {
            return cachedBitmap(url, bucketPx)
        }
        val bmp = fetchCoverBitmap(url, bucketPx)
        if (bmp == null) {
            synchronized(coverNegativeCache) {
                if (coverNegativeCache.size > 200) coverNegativeCache.clear()
                coverNegativeCache[url] = System.currentTimeMillis()
            }
            return cachedBitmap(url, bucketPx)
        }
        putBitmap(url, bucketPx, bmp)
        bmp
    }
}

// Decode directly from the download buffer. Power-of-two sampling alone can
// leave an almost 2x oversized bitmap on both axes.
private class CoverBytes(initial: Int) : java.io.ByteArrayOutputStream(initial) {
    fun decode(bucket: Int) = decodeCoverBitmap(buf, count, bucket)
}

internal fun decodeCoverBitmap(bytes: ByteArray, count: Int, bucketPx: Int): Bitmap? {
    if (count == 0) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, count, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val sample = coverSampleSize(bounds.outWidth, bounds.outHeight, bucketPx)
    val side = maxOf(bounds.outWidth, bounds.outHeight) / sample
    return BitmapFactory.decodeByteArray(bytes, 0, count, BitmapFactory.Options().apply {
        inSampleSize = sample
        if (side > bucketPx) {
            inDensity = side
            inTargetDensity = bucketPx
            inScaled = true
        }
    })?.apply { density = Bitmap.DENSITY_NONE }
}

private fun fetchCoverBitmap(url: String, bucketPx: Int): Bitmap? {
    val conn = URL(url).openConnection() as HttpURLConnection
    conn.connectTimeout = 8000; conn.readTimeout = 10000
    conn.instanceFollowRedirects = true
    // xmcdn 对无 UA/Referer 的请求偶尔 403，带上网页端同款头
    conn.setRequestProperty("User-Agent",
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
    conn.setRequestProperty("Referer", "https://www.ximalaya.com/")
    conn.setRequestProperty("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*")
    try {
        if (conn.responseCode !in 200..299) return null
        if (conn.contentLengthLong > 8L * 1024 * 1024) return null
        return conn.inputStream.use { input ->
            val out = CoverBytes(conn.contentLength.coerceIn(32 * 1024, 512 * 1024))
            val buf = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > 8 * 1024 * 1024) return null
                out.write(buf, 0, n)
            }
            out.decode(bucketPx)
        }
    } finally {
        conn.disconnect()
    }
}

@Composable
fun CoverImage(
    url: String?, modifier: Modifier = Modifier, corner: Dp = XmlyRadius.CoverSmall,
    placeholderIconSize: Dp = 26.dp, onBitmap: ((Bitmap?) -> Unit)? = null,
) {
    val cleanUrl = url?.trim()?.takeIf { it.startsWith("http") }
    // 先量到真实显示尺寸再定解码档；划走回来时 remember 重建，
    // 同步命中缓存直接显示，不闪占位、不重走网络。
    var bucketPx by remember(cleanUrl) { mutableStateOf(0) }
    // 同步垫底：缓存里有任一档先显示，尺寸定档后再按需补大档
    var bitmap by remember(cleanUrl) { mutableStateOf(cleanUrl?.let { cachedBitmap(it, 192) }) }
    val wasCached = remember(cleanUrl) { bitmap != null }
    if (onBitmap != null) LaunchedEffect(cleanUrl, bitmap) { onBitmap(bitmap) }
    LaunchedEffect(cleanUrl, bucketPx) {
        if (cleanUrl != null && bucketPx > 0) {
            cachedBitmap(cleanUrl, bucketPx)?.let { bitmap = it }
            if (!hasCachedAtLeast(cleanUrl, bucketPx)) {
                val loaded = try {
                    withContext(coverIO) { loadCoverBitmap(cleanUrl, bucketPx) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (loaded != null) bitmap = loaded
            }
        }
    }
    Box(
        modifier = modifier
            .onSizeChanged { size ->
                val bucket = coverBucketPx(maxOf(size.width, size.height))
                if (bucket != bucketPx) bucketPx = bucket
            }
            .clip(RoundedCornerShape(corner))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFFFFB59A), Color(0xFFF26430), Color(0xFFB83A1B))
                )
            ),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            // 真封面首次到达时淡入；缓存命中（划走回来）直接满透明度，
            // 不重播淡入装成重新加载
            val reveal = if (!wasCached) {
                val opacity = remember(cleanUrl) { Animatable(0f) }
                LaunchedEffect(cleanUrl) { opacity.animateTo(1f, XmlyMotion.fadeInSpec(160)) }
                Modifier.graphicsLayer { alpha = opacity.value }
            } else Modifier
            Image(
                bitmap = remember(bmp) { bmp.asImageBitmap() },
                contentDescription = null,
                modifier = Modifier.fillMaxSize().then(reveal),
                contentScale = ContentScale.Crop,
            )
        } else {
            // 占位也要有层次：斜光圆 + 音符，而不是一块纯色
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color.White.copy(alpha = 0.16f), radius = size.minDimension * 0.55f,
                    center = Offset(size.width * 0.85f, size.height * 0.08f))
                drawCircle(Color.Black.copy(alpha = 0.10f), radius = size.minDimension * 0.48f,
                    center = Offset(size.width * 0.05f, size.height * 0.95f))
            }
            if (placeholderIconSize > 0.dp) Icon(
                imageVector = MiuixIcons.Regular.Music,
                contentDescription = null,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(placeholderIconSize),
            )
        }
        // 封面发丝内描边，深色封面压在白卡上不糊边
        Box(
            Modifier.fillMaxSize()
                .border(0.5.dp, Color.Black.copy(alpha = 0.06f), RoundedCornerShape(corner))
        )
    }
}

/** 玻璃圆钮（返回/收起等浮在内容上的小按钮）。 */
@Composable
fun GlassCircleButton(
    backdrop: LayerBackdrop? = null,
    size: Dp = 44.dp,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val density = LocalDensity.current.density
    val colors = BlurDefaults.blurColors(
        blendColors = listOf(BlendColorEntry(XmlyColors.GlassTint)),
        brightness = 0.04f,
        saturation = 1.18f,
    )
    val glassModifier = if (backdrop != null && !forceGlassFallback) {
        Modifier.drawBackdrop(
            backdrop = backdrop,
            shape = { CircleShape },
            effects = {
                blur(18f * density)
                blendColors(colors)
            },
            highlight = { Highlight.GlassStrokeSmallLight },
        )
    } else {
        Modifier.clip(CircleShape)
            .background(XmlyColors.GlassFallback)
            .border(0.8.dp, XmlyColors.GlassBorder, CircleShape)
    }
    Box(
        modifier = Modifier
            .size(size)
            .shadow(10.dp, CircleShape, clip = false,
                ambientColor = XmlyColors.Shadow.copy(alpha = 0.14f),
                spotColor = XmlyColors.Shadow.copy(alpha = 0.18f))
            .then(glassModifier)
            .background(XmlyColors.GlassSafety.copy(alpha = 0.30f), CircleShape)
            .pressClickable(scale = 0.92f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
fun AlbumRow(album: Album, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(XmlyRadius.Row))
            .background(XmlyColors.Card)
            .border(0.5.dp, XmlyColors.CardBorder, RoundedCornerShape(XmlyRadius.Row))
            .pressClickable(scale = 0.985f, onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverImage(album.coverUrl, Modifier.size(60.dp), corner = XmlyRadius.CoverSmall)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                album.title, style = XmlyType.Body,
                color = XmlyColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                listOfNotNull(
                    album.anchorName,
                    if (album.playCount > 0) "${formatCount(album.playCount)} 播放" else null,
                    if (album.trackCount > 0) "${album.trackCount} 集" else null,
                    if (album.isPaid) "付费" else null,
                ).joinToString(" · "),
                style = XmlyType.Meta, color = XmlyColors.TextSecondary, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            album.intro?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(3.dp))
                Text(it, style = XmlyType.Meta, color = XmlyColors.TextTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = MiuixIcons.Regular.ChevronForward,
            contentDescription = null,
            tint = XmlyColors.TextTertiary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
fun ChannelPill(text: String, selected: Boolean, iconKind: Int = -1, onClick: () -> Unit) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) XmlyColors.TextPrimary else XmlyColors.ChipBg,
        animationSpec = XmlyMotion.fadeInSpec(220), label = "channelBg",
    )
    val fgColor by animateColorAsState(
        targetValue = if (selected) XmlyColors.InverseFg else XmlyColors.TextPrimary,
        animationSpec = XmlyMotion.fadeInSpec(220), label = "channelFg",
    )
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(bgColor)
            .pressClickable(scale = 0.94f, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (iconKind >= 0) {
            ChannelGlyph(iconKind, if (selected) fgColor else XmlyColors.Accent)
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text, style = XmlyType.BodyRegular,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fgColor,
        )
    }
}

/** 频道小图标（自绘：星/书/麦克风/音符/月亮/柱/声波），选中反白、未选橙。 */
@Composable
private fun ChannelGlyph(kind: Int, color: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width; val h = size.height
        when (kind % 7) {
            0 -> { // 星
                val path = Path()
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) w * 0.48f else w * 0.20f
                    val a = -Math.PI / 2 + i * Math.PI / 5
                    val x = w / 2 + (r * kotlin.math.cos(a)).toFloat()
                    val y = h / 2 + (r * kotlin.math.sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close(); drawPath(path, color)
            }
            1 -> { // 书：两页
                drawRoundRect(color, Offset(w*0.08f, h*0.14f), androidx.compose.ui.geometry.Size(w*0.38f, h*0.72f),
                    androidx.compose.ui.geometry.CornerRadius(w*0.08f, w*0.08f))
                drawRoundRect(color.copy(alpha=0.55f), Offset(w*0.54f, h*0.14f), androidx.compose.ui.geometry.Size(w*0.38f, h*0.72f),
                    androidx.compose.ui.geometry.CornerRadius(w*0.08f, w*0.08f))
            }
            2 -> { // 麦克风
                drawRoundRect(color, Offset(w*0.36f, h*0.06f), androidx.compose.ui.geometry.Size(w*0.28f, h*0.52f),
                    androidx.compose.ui.geometry.CornerRadius(w*0.14f, w*0.14f))
                drawArc(color, 0f, 180f, false, Offset(w*0.16f, h*0.30f),
                    androidx.compose.ui.geometry.Size(w*0.68f, h*0.52f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = w*0.11f))
                drawLine(color, Offset(w/2, h*0.82f), Offset(w/2, h*0.96f), strokeWidth = w*0.11f)
            }
            3 -> { // 音符
                drawCircle(color, w*0.17f, Offset(w*0.30f, h*0.78f))
                drawLine(color, Offset(w*0.46f, h*0.78f), Offset(w*0.46f, h*0.16f), strokeWidth = w*0.12f)
                val path = Path().apply {
                    moveTo(w*0.46f, h*0.16f); quadraticTo(w*0.82f, h*0.22f, w*0.86f, h*0.46f)
                    quadraticTo(w*0.66f, h*0.34f, w*0.46f, h*0.34f); close()
                }
                drawPath(path, color)
            }
            4 -> { // 月亮（儿童睡前）
                drawCircle(color, w*0.42f, Offset(w*0.44f, h*0.52f))
                drawCircle(XmlyColors.ChipBg, w*0.36f, Offset(w*0.66f, h*0.36f))
            }
            5 -> { // 柱（历史）
                listOf(0.14f, 0.42f, 0.70f).forEach { x ->
                    drawRoundRect(color, Offset(w*x, h*0.26f), androidx.compose.ui.geometry.Size(w*0.16f, h*0.56f),
                        androidx.compose.ui.geometry.CornerRadius(w*0.05f, w*0.05f))
                }
                drawRoundRect(color, Offset(w*0.06f, h*0.12f), androidx.compose.ui.geometry.Size(w*0.88f, h*0.11f),
                    androidx.compose.ui.geometry.CornerRadius(w*0.05f, w*0.05f))
                drawRoundRect(color, Offset(w*0.06f, h*0.84f), androidx.compose.ui.geometry.Size(w*0.88f, h*0.11f),
                    androidx.compose.ui.geometry.CornerRadius(w*0.05f, w*0.05f))
            }
            else -> { // 声波（播客）
                listOf(0.35f, 0.75f, 1f, 0.6f).forEachIndexed { i, f ->
                    val bh = h * f
                    drawRoundRect(color, Offset(w*(0.08f+i*0.24f), (h-bh)/2),
                        androidx.compose.ui.geometry.Size(w*0.13f, bh),
                        androidx.compose.ui.geometry.CornerRadius(w*0.06f, w*0.06f))
                }
            }
        }
    }
}

/**
 * 声波形进度（v3 播放页）：确定性伪波形柱，已播橙、未播浅；
 * 点按/横拖都 seek。波形只是进度可视化，不冒充真实音频波形数据。
 */
@Composable
fun WaveformProgress(
    fraction: Float,
    unplayed: Color,
    onPreview: (Float?) -> Unit,
    onSeekFraction: (Float) -> Unit,
) {
    // Only the number of colored bars is visible. Avoid drawing 950 ms of
    // identical frames between ticks. Drag previews still update immediately.
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val bars = 56
    val playedThrough = ((dragFraction ?: fraction) * bars).toInt()
    val amplitudes = remember {
        FloatArray(bars) { i ->
            0.22f + 0.78f * kotlin.math.abs(
                kotlin.math.sin(i * 1.7f) * 0.6f + kotlin.math.sin(i * 0.53f + 1.3f) * 0.4f
            ).coerceIn(0f, 1f)
        }
    }
    Canvas(
        Modifier.fillMaxWidth().height(44.dp)
            .pointerInputSeek(
                onPreview = { dragFraction = it; onPreview(it) },
                onCommit = { f ->
                    dragFraction = null
                    onPreview(null)
                    onSeekFraction(f)
                },
                onCancel = { dragFraction = null; onPreview(null) },
            )
    ) {
        val slot = size.width / bars
        val barW = slot * 0.52f
        for (i in 0 until bars) {
            val bh = size.height * amplitudes[i]
            val played = i <= playedThrough
            drawRoundRect(
                color = if (played) XmlyColors.Accent else unplayed,
                topLeft = Offset(i * slot + (slot - barW) / 2, (size.height - bh) / 2),
                size = androidx.compose.ui.geometry.Size(barW, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2, barW / 2),
            )
        }
    }
}

@Composable
private fun Modifier.pointerInputSeek(
    onPreview: (Float) -> Unit,
    onCommit: (Float) -> Unit,
    onCancel: () -> Unit,
): Modifier {
    // seek lambda 每次重组都换：用 updatedState + 稳定 pointerInput key，
    // 否则播放进度每秒刷新会重启手势检测，横拖中途断掉。
    val preview by rememberUpdatedState(onPreview)
    val commit by rememberUpdatedState(onCommit)
    val cancel by rememberUpdatedState(onCancel)
    return this.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (size.width <= 0) continue
                down.consume()
                // 点按 seek：旧实现靠 drag()，抬手前没拖过 touchSlop 时
                // drag 返回 false 只走 cancel，点按永远不生效。改为自己
                // 跟事件：未拖动（位移 < touchSlop）抬手用 down 位置
                // commit；拖动过用抬手位置 commit；手势被取消才 cancel。
                val downFraction = (down.position.x / size.width).coerceIn(0f, 1f)
                var fraction = downFraction
                var dragged = false
                preview(fraction)
                var committed = false
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id }
                            ?: break
                        // 按下后 pressed 变 false = 抬手或手势被取消，
                        // 再用 event.type 区分：Release 才 commit
                        if (!change.pressed) {
                            if (event.type == PointerEventType.Release) {
                                commit(
                                    if (dragged) {
                                        (change.position.x / size.width).coerceIn(0f, 1f)
                                    } else downFraction
                                )
                                committed = true
                            }
                            break
                        }
                        if (change.pressed) {
                            if (kotlin.math.abs(change.position.x - down.position.x) >
                                viewConfiguration.touchSlop
                            ) dragged = true
                            fraction = (change.position.x / size.width).coerceIn(0f, 1f)
                            preview(fraction)
                            change.consume()
                        }
                    }
                } finally {
                    if (!committed) cancel()
                }
            }
        }
    }
}

/** 元信息小药丸（集数/播放量/连载状态）。 */
@Composable
fun MetaChip(text: String, accent: Boolean = false) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (accent) XmlyColors.AccentSoft else XmlyColors.ChipBg)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text, style = XmlyType.Caption,
            fontWeight = FontWeight.Medium,
            color = if (accent) XmlyColors.AccentDeep else XmlyColors.TextSecondary,
        )
    }
}

/** 自绘播放/暂停字形（miuix Play/Pause 偏细，主按钮要实心分量）。 */
@Composable
fun PlayPauseGlyph(playing: Boolean, color: Color, size: Dp = 26.dp) {
    // 初次显示（包括每张推荐卡）无需触发播放状态切换动画。
    val glyphScale by animateFloatAsState(if (playing) 1f else 0.95f,
        animationSpec = XmlyMotion.press(), label = "playPause")
    Canvas(Modifier.size(size).graphicsLayer {
        scaleX = glyphScale; scaleY = glyphScale
    }) {
        if (playing) {
            val w = this.size.width * 0.26f
            val gap = this.size.width * 0.16f
            val top = this.size.height * 0.16f
            val h = this.size.height * 0.68f
            val r = androidx.compose.ui.geometry.CornerRadius(w * 0.35f, w * 0.35f)
            drawRoundRect(color, Offset(this.size.width / 2 - gap / 2 - w, top),
                androidx.compose.ui.geometry.Size(w, h), r)
            drawRoundRect(color, Offset(this.size.width / 2 + gap / 2, top),
                androidx.compose.ui.geometry.Size(w, h), r)
        } else {
            val path = Path().apply {
                moveTo(this@Canvas.size.width * 0.30f, this@Canvas.size.height * 0.18f)
                lineTo(this@Canvas.size.width * 0.82f, this@Canvas.size.height * 0.50f)
                lineTo(this@Canvas.size.width * 0.30f, this@Canvas.size.height * 0.82f)
                close()
            }
            drawPath(path, color)
        }
    }
}

/** 自绘上一集/下一集字形。 */
@Composable
fun SkipGlyph(next: Boolean, color: Color, size: Dp = 30.dp) {
    Canvas(Modifier.size(size)) {
        val w = size.toPx(); val h = size.toPx()
        val barW = w * 0.11f
        val tri = Path().apply {
            if (next) {
                moveTo(w * 0.18f, h * 0.22f); lineTo(w * 0.68f, h * 0.50f)
                lineTo(w * 0.18f, h * 0.78f); close()
            } else {
                moveTo(w * 0.82f, h * 0.22f); lineTo(w * 0.32f, h * 0.50f)
                lineTo(w * 0.82f, h * 0.78f); close()
            }
        }
        drawPath(tri, color)
        drawRoundRect(
            color,
            topLeft = Offset(if (next) w * 0.74f else w * 0.15f, h * 0.22f),
            size = androidx.compose.ui.geometry.Size(barW, h * 0.56f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2, barW / 2),
        )
    }
}

/** 正在播放的三柱均衡器：三柱错峰上下跳动（替代 ♪ 文本符号）。 */
@Composable
fun EqualizerBars(color: Color, modifier: Modifier = Modifier, playing: Boolean = true) {
    // 暂停时停无限动画：当前集行在专辑/列表页常驻，暂停还跳柱子
    // 是纯耗电（2026-12-26 性能审计）。
    val motionEnabled = rememberMotionEnabled() && playing
    // 关动画时不建无限过渡：省电，也避免渲染测试 looper 永不 idle
    val phases = if (motionEnabled) {
        val transition = rememberInfiniteTransition(label = "equalizer")
        listOf(0, 180, 360).map { offset ->
            transition.animateFloat(
                initialValue = 0.35f, targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(520, delayMillis = offset, easing = top.yukonga.miuix.kmp.anim.SinOutEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
                label = "eqBar$offset",
            ).value
        }
    } else listOf(0.45f, 1f, 0.65f)
    Canvas(modifier.size(width = 18.dp, height = 16.dp)) {
        val heights = phases
        val barW = size.width * 0.20f
        heights.forEachIndexed { i, frac ->
            val bh = size.height * frac
            drawRoundRect(
                color,
                topLeft = Offset(size.width * (0.08f + i * 0.34f), size.height - bh),
                size = androidx.compose.ui.geometry.Size(barW, bh),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(barW / 2, barW / 2),
            )
        }
    }
}
