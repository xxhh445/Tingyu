package com.lin.xmly.data

import android.content.Context
import com.lin.xmly.api.CloudHistoryItem
import com.lin.xmly.api.Track
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(
    val track: Track,
    val albumTitle: String,
    val coverUrl: String?,
    val positionMs: Long,
    val updatedAtMs: Long,
    /** 断点来自云端合并且本机此后没听过：云端同会话进度推进时要跟上。 */
    val fromCloud: Boolean = false,
)

/**
 * 本机收听历史与断点。账号云端历史另走 XimalayaApi.myCloudHistory 只读同步，
 * 点云端记录播放时把云端断点种进这里续播。
 */
class HistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("xmly_history", Context.MODE_PRIVATE)

    // Activity and service use different HistoryStore instances. Reuse only the
    // snapshot matching the current preference, including on an external clear.
    fun list(): List<HistoryItem> = synchronized(LOCK) {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        cached?.takeIf { it.raw == raw }?.let { return it.items }
        val items = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val item = decode(arr.optJSONObject(i) ?: continue)
                    if (item.track.id > 0) add(item)
                }
            }
        }.getOrDefault(emptyList())
        cached = Snapshot(raw, items, emptyMap())
        items
    }

    private fun decode(o: JSONObject): HistoryItem {
        val title = o.optString("albumTitle")
        val cover = o.optString("coverUrl").ifBlank { null }
        return HistoryItem(
            track = Track(
                id = o.optLong("trackId"),
                albumId = o.optLong("albumId"),
                title = o.optString("title"),
                durationSec = o.optInt("durationSec"),
                playCount = 0,
                coverUrl = cover,
                albumTitle = title.ifBlank { null },
            ),
            albumTitle = title,
            coverUrl = cover,
            positionMs = o.optLong("positionMs"),
            updatedAtMs = o.optLong("updatedAtMs"),
            fromCloud = o.optBoolean("fromCloud", false),
        )
    }

    /**
     * touchUpdatedAt=false 时已有记录只补元数据、不刷 updatedAt、
     * 不挪到列表最前：快速切集还没真起播就被切走的集不能把历史
     * 顺序顶乱（调用方确认起播后再用默认参数记录）。
     */
    fun record(
        track: Track, albumTitle: String, coverUrl: String?,
        positionMs: Long = 0, touchUpdatedAt: Boolean = true,
    ) = synchronized(LOCK) {
        recordLocked(track, albumTitle, coverUrl, positionMs, touchUpdatedAt)
    }

    private fun recordLocked(
        track: Track, albumTitle: String, coverUrl: String?,
        positionMs: Long = 0, touchUpdatedAt: Boolean = true, durable: Boolean = false,
    ) {
        val items = list()
        val existing = items.firstOrNull { it.track.id == track.id }
        val item = HistoryItem(
            // 恢复/云端曲目时长可能为 0，不能把已知的真时长覆盖没，
            // 否则断点归一化失去参照、续播判断跟着错。
            track = if (track.durationSec > 0) track
                else track.copy(durationSec = existing?.track?.durationSec ?: 0),
            albumTitle = albumTitle.ifBlank { track.albumTitle.orEmpty() },
            coverUrl = coverUrl ?: track.coverUrl,
            positionMs = if (positionMs > 0) positionMs else existing?.positionMs ?: 0,
            updatedAtMs = if (touchUpdatedAt || existing == null) {
                System.currentTimeMillis()
            } else existing.updatedAtMs,
            // 真起播记录后这条就是本机记录，云端旧断点不能再覆盖；
            // 不刷时间的补记保留原来源标记。
            fromCloud = if (touchUpdatedAt) false else existing?.fromCloud ?: false,
        )
        save(
            if (touchUpdatedAt || existing == null) {
                listOf(item) + items.filterNot { it.track.id == track.id }
            } else {
                items.map { if (it.track.id == track.id) item else it }
            }, durable = durable,
        )
    }

    /**
     * 云端断点种入本机（用户点云端卡片时）：卡片显示的就是这个断点，
     * 种入后起播位置与显示一致。按时间覆盖、不取较远者（旧版取
     * max，官方 App 倒回去重听后点卡片仍续到旧的更远位置）。
     * startedAtMs 为云端记录开始时间（0=未知，按用户刚点击处理
     * 直接覆盖）；给了时间且本机记录更新时保留本机断点。
     * mergeCloud 的自动合并另按时间新旧取舍，见下。
     */
    fun recordCloud(
        track: Track, albumTitle: String, coverUrl: String?,
        positionMs: Long, startedAtMs: Long = 0,
    ) = synchronized(LOCK) {
        recordCloudLocked(track, albumTitle, coverUrl, positionMs, startedAtMs)
    }

    private fun recordCloudLocked(
        track: Track, albumTitle: String, coverUrl: String?,
        positionMs: Long, startedAtMs: Long,
    ) {
        val items = list()
        val existing = items.firstOrNull { it.track.id == track.id }
        // 本机这条更新（且不是上次云端合并的副本）：云端旧断点
        // 不能把本机新进度覆盖回去。
        if (existing != null && startedAtMs > 0 && !existing.fromCloud &&
            existing.updatedAtMs > startedAtMs
        ) return
        val item = HistoryItem(
            track = if (track.durationSec > 0) track
                else track.copy(durationSec = existing?.track?.durationSec ?: 0),
            albumTitle = albumTitle.ifBlank { track.albumTitle.orEmpty() },
            coverUrl = coverUrl ?: track.coverUrl,
            // 直接覆盖（含 0）：不能走 recordLocked 的「0 保留旧断点」。
            positionMs = positionMs.coerceAtLeast(0),
            updatedAtMs = if (startedAtMs > 0) startedAtMs
                else System.currentTimeMillis(),
            fromCloud = startedAtMs > 0,
        )
        save(
            (listOf(item) + items.filterNot { it.track.id == track.id })
                .sortedByDescending { it.updatedAtMs }
        )
    }

    fun updatePosition(trackId: Long, positionMs: Long, durable: Boolean = false) =
        synchronized(LOCK) { updatePositionLocked(trackId, positionMs, durable) }

    private fun updatePositionLocked(trackId: Long, positionMs: Long, durable: Boolean = false) {
        if (positionMs < 0) return
        val items = list()
        if (items.none { it.track.id == trackId }) return
        // 显式拖回 0 / 重播开头也要落盘，旧版 <=0 直接返回会续播旧断点。
        save(items.map {
            if (it.track.id == trackId) it.copy(
                positionMs = positionMs,
                updatedAtMs = System.currentTimeMillis(),
                fromCloud = false,
            ) else it
        }, durable = durable)
    }

    /**
     * 断点落盘（不存在则建记录）：解析地址期间暂停/seek 的 flush
     * 发生在 onTrackStarted 建记录之前，旧版 updatePosition 找不到
     * 记录直接丢弃，进程被杀后断点就没了。
     */
    fun upsertPosition(
        track: Track, albumTitle: String, coverUrl: String?,
        positionMs: Long, durable: Boolean = true,
    ) = synchronized(LOCK) {
        if (positionMs < 0) return@synchronized
        if (list().any { it.track.id == track.id }) {
            updatePositionLocked(track.id, positionMs, durable)
        } else {
            recordLocked(track, albumTitle, coverUrl, positionMs, durable = durable)
        }
    }

    fun positionFor(trackId: Long): Long {
        val item = list().firstOrNull { it.track.id == trackId } ?: return 0
        val durationMs = item.track.durationSec * 1000L
        // 已听完的断点不再续播；只留 3 秒容差，暂停在结尾前几秒
        // 也要能续上听完，不能一律打回开头（2026-12-28 反馈）。
        if (durationMs > 0 && item.positionMs >= durationMs - 3_000) return 0
        return item.positionMs
    }

    fun clear() = synchronized(LOCK) {
        cached = null
        prefs.edit().remove(KEY).apply()
    }

    /**
     * 云端历史同步成功后合并进本机断点：更新后/重开 App 时即使云端
     * 还没拉回来、或从专辑页直接点这一集，也能按云端断点续播，
     * 不再只在点「继续收听」卡片时才种入。
     *
     * 取舍按时间新旧而不是取较远者（2026-12-28 修正）：旧版取
     * max(本机, 云端)，用户在官方 App 倒回去重听、或在听屿听完
     * 一集后云端旧断点仍更远时，续播会跳到早已听过的位置，
     * 表现为「播放记录没法延续上次播放」。哪边的时间新用哪边；
     * updatedAtMs 也记所选来源的时间，首页/我的页排序才一致。
     */
    fun mergeCloud(items: List<CloudHistoryItem>) = synchronized(LOCK) { mergeCloudLocked(items) }

    private fun mergeCloudLocked(items: List<CloudHistoryItem>) {
        if (items.isEmpty()) return
        val merged = list().associateBy { it.track.id }.toMutableMap()
        for (cloud in items) {
            val local = merged[cloud.track.id]
            val cloudPos = cloud.breakSecond * 1000L
            // 本机记录时间 >= 云端开始时间：本机这次收听更新，用本机
            // 断点（含显式拖回 0 的重听意图）；反之官方 App 的记录
            // 更新，用云端断点，哪怕它比本机旧断点更靠前。
            // 本机断点若只是上次云端合并的副本（fromCloud），云端同一
            // 会话 breakSecond 推进后必须跟上，不能因 updatedAt 与
            // startedAt 相等就把旧位置当本机新记录守住。
            val useLocal = local != null && !local.fromCloud &&
                local.updatedAtMs >= cloud.startedAtMs
            val position = if (useLocal) local.positionMs else cloudPos
            val baseTrack = if (useLocal) local.track else cloud.track
            merged[cloud.track.id] = HistoryItem(
                track = if (baseTrack.durationSec > 0) baseTrack else baseTrack.copy(
                    durationSec = maxOf(
                        local?.track?.durationSec ?: 0, cloud.track.durationSec,
                    ),
                ),
                albumTitle = cloud.albumTitle.ifBlank { local?.albumTitle.orEmpty() },
                coverUrl = cloud.coverUrl ?: local?.coverUrl,
                positionMs = position,
                updatedAtMs = if (useLocal) local.updatedAtMs else cloud.startedAtMs,
                fromCloud = !useLocal,
            )
        }
        save(merged.values.sortedByDescending { it.updatedAtMs })
    }

    /** 云端历史本机缓存：更新/重开后先显示上次同步结果，不等网络。 */
    fun saveCloudHistory(items: List<CloudHistoryItem>) =
        synchronized(LOCK) { saveCloudHistoryLocked(items) }

    private fun saveCloudHistoryLocked(items: List<CloudHistoryItem>) {
        val arr = JSONArray()
        items.take(90).forEach { item ->
            arr.put(
                JSONObject()
                    .put("trackId", item.track.id)
                    .put("albumId", item.track.albumId)
                    .put("title", item.track.title)
                    .put("durationSec", item.track.durationSec)
                    .put("isPaid", item.track.isPaid)
                    .put("albumTitle", item.albumTitle)
                    .put("coverUrl", item.coverUrl ?: "")
                    .put("breakSecond", item.breakSecond)
                    .put("startedAtMs", item.startedAtMs)
                    .put("group", item.group)
            )
        }
        prefs.edit().putString(CLOUD_KEY, arr.toString()).apply()
    }

    @Synchronized
    fun cloudHistoryCache(): List<CloudHistoryItem> {
        val raw = prefs.getString(CLOUD_KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val albumTitle = o.optString("albumTitle")
                    val cover = o.optString("coverUrl").ifBlank { null }
                    add(
                        CloudHistoryItem(
                            track = Track(
                                id = o.optLong("trackId"),
                                albumId = o.optLong("albumId"),
                                title = o.optString("title"),
                                durationSec = o.optInt("durationSec"),
                                playCount = 0,
                                isPaid = o.optBoolean("isPaid", false),
                                coverUrl = cover,
                                albumTitle = albumTitle.ifBlank { null },
                            ),
                            albumTitle = albumTitle,
                            coverUrl = cover,
                            breakSecond = o.optInt("breakSecond").coerceAtLeast(0),
                            startedAtMs = o.optLong("startedAtMs"),
                            group = o.optString("group").ifBlank { "更早" },
                        )
                    )
                }
            }.filter { it.track.id > 0 }
        }.getOrDefault(emptyList())
    }

    fun clearCloudHistory() = synchronized(LOCK) { prefs.edit().remove(CLOUD_KEY).apply() }

    private data class Entry(val item: HistoryItem, val json: String)
    private data class Snapshot(val raw: String, val items: List<HistoryItem>, val entries: Map<Long, Entry>)

    private fun encode(item: HistoryItem): Entry {
        val obj = JSONObject()
            .put("trackId", item.track.id)
            .put("albumId", item.track.albumId)
            .put("title", item.track.title)
            .put("durationSec", item.track.durationSec)
            .put("albumTitle", item.albumTitle)
            .put("coverUrl", item.coverUrl ?: "")
            .put("positionMs", item.positionMs)
            .put("updatedAtMs", item.updatedAtMs)
            .put("fromCloud", item.fromCloud)
        // Keep only fields that survive a restart, never a temporary playback URL.
        return Entry(decode(obj), obj.toString())
    }

    private fun save(items: List<HistoryItem>, durable: Boolean = false) {
        val previous = cached?.entries
        val entries = HashMap<Long, Entry>(items.size.coerceAtMost(100))
        val out = StringBuilder(cached?.raw?.length ?: 256).append('[')
        val stored = buildList {
            for (index in 0 until minOf(100, items.size)) {
                val item = items[index]
                val id = item.track.id
                val entry = previous?.get(id)?.takeIf { it.item === item } ?: encode(item)
                if (index > 0) out.append(',')
                out.append(entry.json)
                if (id > 0) {
                    entries[id] = entry
                    add(entry.item)
                }
            }
        }
        val raw = out.append(']').toString()
        val edit = prefs.edit().putString(KEY, raw)
        if (durable) edit.commit() else edit.apply()
        cached = Snapshot(raw, stored, entries)
    }

    private companion object {
        const val KEY = "history_json"
        const val CLOUD_KEY = "cloud_history_json"
        // Activity 与 PlaybackService 各持一个 HistoryStore 实例，
        // 读-改-写必须跨实例互斥，否则后台存进度会盖掉界面刚写的断点。
        private val LOCK = Any()
        private var cached: Snapshot? = null
    }
}
