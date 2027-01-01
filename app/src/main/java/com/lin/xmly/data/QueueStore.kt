package com.lin.xmly.data

import com.lin.xmly.player.ListeningPolicy

import android.content.Context
import com.lin.xmly.api.Track
import org.json.JSONArray
import org.json.JSONObject

/** 队列来源：决定恢复后要不要补专辑队列/分页，播放列表不能按专辑补。 */
enum class QueueKind {
    ALBUM, PLAYLIST, SINGLE;

    companion object {
        /**
         * 旧快照没有 queueKind 字段时的推断：有专辑 id 是专辑队列；
         * 无专辑 id 且多集只能是跨专辑播放列表；单集是单集入口。
         * 播放列表只有 1 集时推断成 SINGLE，靠显式 setter/参数纠正。
         */
        fun infer(albumId: Long, queueSize: Int): QueueKind = when {
            albumId > 0 -> ALBUM
            queueSize > 1 -> PLAYLIST
            else -> SINGLE
        }

        fun fromName(name: String?, albumId: Long, queueSize: Int): QueueKind =
            entries.firstOrNull { it.name == name } ?: infer(albumId, queueSize)
    }
}

/**
 * 播放队列快照：队列此前只活在 UI 层的 PlayerController 内存里，
 * 进程被杀/覆盖更新后冷启动迷你播放器为空（「没法延续上次播放」），
 * Activity 被回收后后台播完一集也没人接下一集（「无法下一曲」）。
 * 队列每次变化落盘，冷启动先恢复当前集+队列（暂停态，点播放按
 * 历史断点续播），服务在 UI 不在时也能按快照自动下一集。
 */
data class QueueSnapshot(
    val tracks: List<Track>,
    val index: Int,
    val albumId: Long,
    val albumTitle: String,
    val coverUrl: String?,
    /** 队列后面还有未加载的专辑分页。 */
    val hasMore: Boolean,
    /** 下一页页码（albumId>0 且 hasMore 时有效）。 */
    val nextPage: Int,
    /** 快照是否截断了当前集之前的队列（恢复后需后台补齐）。 */
    val truncatedBefore: Boolean = false,
    /** 队列来源；旧快照无此字段时按 albumId/集数推断。 */
    val queueKind: QueueKind = QueueKind.infer(albumId, tracks.size),
    /** 播放列表 id（queueKind=PLAYLIST 时有效，恢复后可据此重建队列）。 */
    val playlistId: Long = 0,
    /**
     * tracks[0] 在专辑中的绝对下标（0 起）。窗口截断后恢复的队列
     * 不是从专辑第 1 集开始，算窗口末尾对应的分页必须带这个偏移，
     * 否则补页会跳过窗口末尾与下一页之间的集。
     */
    val queueStartAbsIndex: Int = 0,
) {
    val current: Track? get() = tracks.getOrNull(index)
}

/** 窗口末尾（绝对集数，exclusive）对应的下一页页码：每页 30 集。 */
internal fun nextPageForWindowEnd(absEndExclusive: Int, pageSize: Int = 30): Int {
    if (absEndExclusive <= 0) return 1
    // 窗口末尾落在某页中间时要重拉这一页（distinct 合并去重），
    // 才能把窗口外、该页内的集接回来；正好整页时拉下一页。
    return absEndExclusive / pageSize + 1
}

class QueueStore(context: Context) {
    private val prefs = context.getSharedPreferences("xmly_queue", Context.MODE_PRIVATE)

    /**
     * durable=true 时同步 commit：切集/队列结构变化后进程可能立刻
     * 被杀（覆盖更新、划掉任务），只 apply 的异步写会丢，恢复的
     * 还是上一集。窗口最多 121 集，commit 开销可接受。
     */
    fun save(snapshot: QueueSnapshot, durable: Boolean = false) = synchronized(LOCK) {
        if (snapshot.tracks.isEmpty() || snapshot.current == null) {
            val edit = prefs.edit().remove(KEY)
            if (durable) edit.commit() else edit.apply()
            return@synchronized
        }
        // 只存当前集前后窗口：长篇专辑队列可达数千集，全存 JSON
        // 又大又慢；窗口外靠恢复后后台补齐/分页接续。
        // 播放列表没有分页可补，截断就真丢集：整表存（上限
        // PLAYLIST_FULL_LIMIT，超限截断后靠 playlistId 重建）。
        val fullLimit = if (snapshot.queueKind == QueueKind.PLAYLIST) {
            PLAYLIST_FULL_LIMIT
        } else FULL_LIMIT
        val from = if (snapshot.tracks.size <= fullLimit) 0
            else (snapshot.index - WINDOW_BEFORE).coerceAtLeast(0)
        val to = if (snapshot.tracks.size <= fullLimit) snapshot.tracks.size
            else (snapshot.index + WINDOW_AFTER + 1).coerceAtMost(snapshot.tracks.size)
        val window = snapshot.tracks.subList(from, to)
        val arr = JSONArray()
        window.forEach { t ->
            arr.put(
                JSONObject()
                    .put("id", t.id).put("albumId", t.albumId)
                    .put("title", t.title).put("durationSec", t.durationSec)
                    .put("isPaid", t.isPaid)
                    .put("coverUrl", t.coverUrl ?: "")
                    .put("albumTitle", t.albumTitle ?: "")
                    .put("anchorName", t.anchorName ?: "")
            )
        }
        // 尾部被截断时 nextPage 必须改指窗口末尾所在的页：旧版原样
        // 存「已加载队列之后」的页码，恢复后服务补页直接跳过窗口
        // 末尾到该页之间的集（服务补页跳集）。
        val tailTruncated = to < snapshot.tracks.size
        val absWindowEnd = snapshot.queueStartAbsIndex + to
        val storedNextPage = if (tailTruncated &&
            snapshot.queueKind == QueueKind.ALBUM
        ) {
            nextPageForWindowEnd(absWindowEnd)
        } else snapshot.nextPage
        val obj = JSONObject()
            .put("tracks", arr)
            .put("index", snapshot.index - from)
            .put("albumId", snapshot.albumId)
            .put("albumTitle", snapshot.albumTitle)
            .put("coverUrl", snapshot.coverUrl ?: "")
            .put("hasMore", snapshot.hasMore || tailTruncated)
            .put("nextPage", storedNextPage)
            .put("truncatedBefore", from > 0 || snapshot.truncatedBefore)
            .put("queueKind", snapshot.queueKind.name)
            .put("playlistId", snapshot.playlistId)
            .put("queueStartAbsIndex", snapshot.queueStartAbsIndex + from)
        val edit = prefs.edit().putString(KEY, obj.toString())
        if (durable) edit.commit() else edit.apply()
    }

    fun load(): QueueSnapshot? = synchronized(LOCK) {
        val raw = prefs.getString(KEY, null) ?: return@synchronized null
        runCatching {
            val obj = JSONObject(raw)
            val arr = obj.optJSONArray("tracks") ?: return@runCatching null
            val tracks = buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        Track(
                            id = o.optLong("id"),
                            albumId = o.optLong("albumId"),
                            title = o.optString("title"),
                            durationSec = o.optInt("durationSec"),
                            playCount = 0,
                            isPaid = o.optBoolean("isPaid", false),
                            coverUrl = o.optString("coverUrl").ifBlank { null },
                            albumTitle = o.optString("albumTitle").ifBlank { null },
                            anchorName = o.optString("anchorName").ifBlank { null },
                        )
                    )
                }
            }.filter { it.id > 0 }
            val index = obj.optInt("index", -1)
            if (tracks.isEmpty() || index !in tracks.indices) return@runCatching null
            val albumId = obj.optLong("albumId")
            QueueSnapshot(
                tracks = tracks,
                index = index,
                albumId = albumId,
                albumTitle = obj.optString("albumTitle"),
                coverUrl = obj.optString("coverUrl").ifBlank { null },
                hasMore = obj.optBoolean("hasMore", false),
                nextPage = obj.optInt("nextPage", 2).coerceAtLeast(1),
                truncatedBefore = obj.optBoolean("truncatedBefore", false),
                queueKind = QueueKind.fromName(
                    obj.optString("queueKind").ifBlank { null }, albumId, tracks.size,
                ),
                playlistId = obj.optLong("playlistId", 0),
                queueStartAbsIndex = obj.optInt("queueStartAbsIndex", 0)
                    .coerceAtLeast(0),
            )
        }.getOrNull()
    }

    fun clear() = synchronized(LOCK) { prefs.edit().remove(KEY).apply() }

    private companion object {
        const val KEY = "queue_snapshot_json"
        const val FULL_LIMIT = 300
        const val PLAYLIST_FULL_LIMIT = 2000
        const val WINDOW_BEFORE = 30
        const val WINDOW_AFTER = 90
        private val LOCK = Any()
    }
}

/**
 * 倍速与睡眠定时截止时间的持久化：UI 销毁/进程被杀后服务也要能
 * 执行睡眠暂停，冷启动倍速不能回到 1.0。放这里与队列快照同属
 * 播放基础状态，PlayerController 与 PlaybackService 共用一份。
 */
object PlaybackPrefs {
    private const val PREFS = "xmly_playback_prefs"
    private const val KEY_SPEED = "speed"
    private const val KEY_SLEEP_ENDS_AT = "sleep_ends_at_ms"
    private const val KEY_EPISODES = "sleep_episodes"
    private const val KEY_REWIND = "smart_rewind"

    val SPEEDS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

    /** 只认档位内的倍速，脏数据回 1.0。 */
    fun normalizeSpeed(speed: Float): Float =
        SPEEDS.firstOrNull { kotlin.math.abs(it - speed) < 0.01f } ?: 1.0f

    fun loadSpeed(context: Context, albumId: Long = 0): Float {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return normalizeSpeed(prefs.getFloat(ListeningPolicy.speedKey(albumId), prefs.getFloat(KEY_SPEED, 1f)))
    }

    fun saveSpeed(context: Context, speed: Float, albumId: Long = 0) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putFloat(ListeningPolicy.speedKey(albumId), normalizeSpeed(speed)).apply()
    }

    fun smartRewind(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_REWIND, true)

    fun setSmartRewind(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_REWIND, enabled).apply()
    }

    fun sleepEpisodes(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_EPISODES, 0).coerceIn(0, 99)

    fun saveSleepEpisodes(context: Context, count: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_SLEEP_ENDS_AT).putInt(KEY_EPISODES, count.coerceIn(0, 99)).commit()
    }

    /** 睡眠截止时间（epoch ms），0=未设定。 */
    fun loadSleepEndsAtMs(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_SLEEP_ENDS_AT, 0L)

    /** commit 落盘：设定后立刻杀进程也不能丢，服务重启要接着执行。 */
    fun saveSleepEndsAtMs(context: Context, endsAtMs: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_EPISODES).putLong(KEY_SLEEP_ENDS_AT, endsAtMs).commit()
    }

    /** 截止时间是否已到（0=未设定，不算到期）。 */
    fun sleepExpired(endsAtMs: Long, nowMs: Long): Boolean =
        endsAtMs > 0 && nowMs >= endsAtMs
}
