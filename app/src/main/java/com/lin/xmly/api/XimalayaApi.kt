package com.lin.xmly.api

import com.lin.xmly.feedback.DiagnosticsLog
import com.lin.xmly.data.AccountSession
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest

/**
 * 喜马拉雅网页端接口层（个人学习测试，只访问用户账号有权使用的内容）。
 *
 * 2026-12-26 实测修正：
 * - 搜索必须走 /revision/search?device=web；旧 /search/main 会被风控。
 * - 曲目走网页播放器 /revision/play/v1/show?ptype=0，并带现行 xm-sign；
 *   旧 /revision/play/album 未登录返回空数组。
 * - 播放地址走 baseInfo（device=web、不带 xm-sign；带签名或 device=www2
 *   会换一套加密/直接报繁忙）。playUrlList[].url 是 AES-128-ECB 加密串，
 *   不是明文地址，必须解密后才是带 sign 的 CDN 地址；服务端按账号权限
 *   决定 isAuthorized 与是否只给 _preview_ 试听片段，解密不绕过付费墙。
 *   免费集另有 m.ximalaya.com/tracks/{id}.json 明文地址作兜底。
 * - 扫码登录、当前用户、订阅、喜欢、关注均走网页端同款接口。
 * - 云端收听历史走 /revision/track/history/listen（2026-12-26 实测：
 *   未登录 ret=401 need login，带扫码 Cookie 可读今天/昨天/更早分组
 *   与 breakSecond 云端断点；只读）。
 *   回写调查（2026-12-26）：网页端无历史上报接口，同路径 POST/PUT
 *   及 update/report 等变体均 404，历史由官方 App 私有签名接口写入。
 *   2026-12-28 lin 知道风控风险后拍板做回写、默认开：开关打开时走
 *   官方历史合并接口 /nyx/v1/history/merge/android（表单 mergeRecords
 *   + signature，服务端回 syncPoint 才算成功），关时只存本机断点。
 *   接口事实参考公开第三方项目 XMPlus 的历史同步实现（AGPL，只借
 *   接口方式，代码自写）。
 */
class XimalayaApi(
    private val cookieProvider: () -> String?,
    /** 设置页音质偏好：只决定下发地址的挑选顺序，不绕过账号权限。 */
    private val qualityProvider: () -> com.lin.xmly.data.AudioQuality =
        { com.lin.xmly.data.AudioQuality.HIGH },
    /** 进度回写用的本机设备标识（Cookie 里没有原设备 ID 时用）。 */
    private val deviceIdProvider: () -> String = { "" },
) {

    suspend fun searchAlbums(keyword: String, page: Int = 1, rows: Int = 30): List<Album> =
        searchAlbumsPage(keyword, page, rows).items

    /** 搜索一页 + 分页信息（total 取响应 numFound/totalCount，缺失按原始条数满页判）。 */
    suspend fun searchAlbumsPage(keyword: String, page: Int = 1, rows: Int = 30): AlbumPage {
        val kw = URLEncoder.encode(keyword.trim(), "UTF-8")
        val json = getJson(
            "$BASE/revision/search?core=album&kw=$kw&page=$page&rows=$rows" +
                "&spellchecker=true&condition=relation&device=web",
            referer = "$BASE/search/$kw",
        )
        checkRet(json, "搜索")
        val data = json.optJSONObject("data")
        if (data?.optString("reason") == "risk invalid") {
            throw ApiException("搜索被平台风控拦住了。先登录，或稍后再试", 429)
        }
        val response = data?.optJSONObject("result")?.optJSONObject("response")
        val docs = response?.optJSONArray("docs")
            ?: data?.optJSONObject("album")?.optJSONArray("docs")
            ?: data?.optJSONArray("docs")
            ?: throw ApiException("搜索结果异常，平台接口可能已变更。稍后再试")
        val albums = buildList {
            for (i in 0 until docs.length()) {
                val o = docs.optJSONObject(i) ?: continue
                add(
                    Album(
                        id = o.optLong("id", o.optLong("albumId")),
                        title = cleanText(firstNonBlank(o, "title", "albumTitle").orEmpty()),
                        coverUrl = extractCoverUrl(o),
                        anchorName = firstNonBlank(o, "nickname", "anchorName"),
                        intro = stripHtml(firstNonBlank(o, "intro", "shortIntro").orEmpty()),
                        playCount = o.optLong("play", o.optLong("playCount")),
                        trackCount = o.optInt("tracks", o.optInt("trackCount")),
                        isPaid = firstBooleanLenient(o, false, "is_paid", "isPaid"),
                        anchorUid = o.optLong("uid", o.optLong("anchorId")),
                    )
                )
            }
        }.filter { it.id > 0 && it.title.isNotBlank() }
        val (hasMore, total) = pagingInfo(
            rawCount = docs.length(), page = page, pageSize = rows,
            containers = listOf(response, data?.optJSONObject("result"), data),
        )
        return AlbumPage(albums, hasMore, total, docs.length(), page, rows)
    }

    // ---- 首页真推荐流 / 真分类（2026-12-26 实测匿名可通）----
    // 旧首页是写死示例专辑 + 频道词搜索；现在走官网同款接口：
    // guessYouLike（带登录 Cookie 时按账号口味推）、allCategory、
    // category/v2/albums（sort=1 官网默认排序）。

    /** 猜你喜欢推荐流。登录后带 Cookie，服务端按账号历史个性化。 */
    suspend fun recommendedAlbums(page: Int = 1, pageSize: Int = 30): List<Album> =
        recommendedAlbumsPage(page, pageSize).items

    /** 推荐流一页 + 分页信息（响应带 hasMore/total 时用之，缺失按原始条数满页判）。 */
    suspend fun recommendedAlbumsPage(page: Int = 1, pageSize: Int = 30): AlbumPage {
        val json = getJson(
            "$BASE/revision/explore/guessYouLike?page=$page&pageSize=$pageSize",
            referer = "$BASE/",
        )
        checkRet(json, "加载推荐")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("recommendInfoList")
            ?: throw ApiException("推荐加载异常，平台接口可能已变更。稍后再试")
        val (hasMore, total) = pagingInfo(arr.length(), page, pageSize, listOf(data))
        return AlbumPage(parseExploreAlbums(arr), hasMore, total, arr.length(), page, pageSize)
    }

    /** 官网首页分类推荐卡（getRecommend）：guessYouLike 空/失败时的真数据兜底。 */
    suspend fun exploreRecommendAlbums(): List<Album> {
        val json = getJson("$BASE/revision/explore/v2/getRecommend", referer = "$BASE/")
        checkRet(json, "加载推荐")
        val cards = json.optJSONObject("data")?.optJSONArray("cards")
            ?: throw ApiException("推荐加载异常，平台接口可能已变更。稍后再试")
        val all = mutableListOf<Album>()
        for (i in 0 until cards.length()) {
            val list = cards.optJSONObject(i)?.optJSONArray("albumList") ?: continue
            all += parseExploreAlbums(list)
        }
        return all.distinctBy { it.id }
    }

    /** 官网全部一级分类，按 orderNum 排，只留 isDisplay 的。 */
    suspend fun categories(): List<Category> {
        val json = getJson("$BASE/revision/category/v2/allCategory", referer = "$BASE/category/")
        checkRet(json, "加载分类")
        val arr = json.optJSONObject("data")?.optJSONArray("categories")
            ?: throw ApiException("分类加载异常，平台接口可能已变更。稍后再试")
        return parseCategories(arr)
    }

    /** 真分类专辑列表（官网分类页同款，sort=1 默认排序）。 */
    suspend fun categoryAlbums(
        categoryId: Long,
        page: Int = 1,
        pageSize: Int = 30,
        sort: Int = 1,
    ): List<Album> = categoryAlbumsPage(categoryId, page, pageSize, sort).items

    /** 分类专辑一页 + 分页信息（响应带 hasMore/total 时用之，缺失按原始条数满页判）。 */
    suspend fun categoryAlbumsPage(
        categoryId: Long,
        page: Int = 1,
        pageSize: Int = 30,
        sort: Int = 1,
    ): AlbumPage {
        val json = getJson(
            "$BASE/revision/category/v2/albums?pageNum=$page&pageSize=$pageSize" +
                "&sort=$sort&categoryId=$categoryId",
            referer = "$BASE/category/",
        )
        checkRet(json, "加载分类专辑")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("albums")
            ?: throw ApiException("分类专辑加载异常，平台接口可能已变更。稍后再试")
        val (hasMore, total) = pagingInfo(arr.length(), page, pageSize, listOf(data))
        return AlbumPage(parseExploreAlbums(arr), hasMore, total, arr.length(), page, pageSize)
    }

    internal fun parseCategories(arr: JSONArray): List<Category> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (!optBooleanLenient(o, "isDisplay", true)) continue
            val title = cleanText(o.optString("title"))
            val id = o.optLong("id")
            if (id <= 0 || title.isBlank()) continue
            add(Category(id, title, o.optString("name"), o.optInt("orderNum", Int.MAX_VALUE)))
        }
    }.distinctBy { it.id }.sortedBy { it.orderNum }

    /** guessYouLike / getRecommend / category albums 三处专辑字段同构。 */
    internal fun parseExploreAlbums(arr: JSONArray): List<Album> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (optBooleanLenient(o, "isDeleted", false)) continue
            add(
                Album(
                    id = o.optLong("albumId", o.optLong("id")),
                    title = cleanText(firstNonBlank(o, "albumTitle", "title").orEmpty()),
                    coverUrl = extractCoverUrl(o),
                    anchorName = firstNonBlank(o, "albumUserNickName", "anchorName", "nickname"),
                    intro = stripHtml(o.optString("intro")),
                    playCount = o.optLong("albumPlayCount", o.optLong("playCount")),
                    trackCount = o.optInt("albumTrackCount", o.optInt("trackCount")),
                    isPaid = optBooleanLenient(o, "isPaid", false),
                    anchorUid = o.optLong("anchorId"),
                )
            )
        }
    }.filter { it.id > 0 && it.title.isNotBlank() }.distinctBy { it.id }

    suspend fun albumDetail(albumId: Long): Album {
        val json = getJson("$BASE/revision/album?albumId=$albumId", referer = "$BASE/album/$albumId")
        checkRet(json, "打开专辑")
        val data = json.optJSONObject("data") ?: throw ApiException("专辑详情为空，可能已下架")
        val main = data.optJSONObject("mainInfo") ?: throw ApiException("专辑详情为空，可能已下架")
        val anchor = data.optJSONObject("anchorInfo")
        return Album(
            id = albumId,
            title = cleanText(main.optString("albumTitle")),
            coverUrl = extractCoverUrl(main),
            anchorName = anchor?.optString("anchorName")?.ifBlank { null },
            intro = stripHtml(main.optString("shortIntro").ifBlank { main.optString("richIntro") }),
            playCount = main.optLong("playCount"),
            trackCount = main.optInt("trackCount"),
            isPaid = optBooleanLenient(main, "isPaid", false),
            anchorUid = anchor?.optLong("anchorId", anchor.optLong("uid")) ?: 0,
        )
    }

    /**
     * 专辑曲目分页。2026-12-28 实测：size 传 100 服务端也只回 30 集，
     * data.pageSize=30 且自带 hasMore。旧版按「满 100 集才有下一页」
     * 判断，hasMore 永远为假——专辑页只显示前 30 集、队列播到第 30 集
     * 下一曲必断、历史里第 30 集之后补队列必失败（lin 真机反馈
     * 「有些书无法下一曲」）。必须用服务端 hasMore，缺失时按 30 兜底。
     */
    suspend fun albumTracksPage(
        albumId: Long,
        page: Int = 1,
        pageSize: Int = ALBUM_TRACK_PAGE_SIZE,
        sortAsc: Boolean = true,
    ): AlbumTracksPage {
        val sort = if (sortAsc) 0 else 1
        val json = getJson(
            "$BASE/revision/play/v1/show?id=$albumId&num=$page&sort=$sort&size=$pageSize&ptype=0",
            referer = "$BASE/album/$albumId",
            signed = true,
        )
        checkRet(json, "加载曲目")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("tracksAudioPlay")
            ?: throw ApiException("曲目列表异常，平台接口可能已变更。稍后再试")
        val tracks = parseShowTracks(arr, albumId)
        val serverPageSize = data.optInt("pageSize").takeIf { it > 0 }
            ?: ALBUM_TRACK_PAGE_SIZE
        // hasMore 缺失时按原始条数满页判：过滤掉的无标题/下架集
        // 不能让分页提前判到底（与账号同步同一教训）。
        val (hasMore, _) = pagingInfo(
            rawCount = arr.length(), page = page, pageSize = serverPageSize,
            containers = listOf(data),
        )
        return AlbumTracksPage(tracks, hasMore, serverPageSize)
    }

    suspend fun albumTracks(
        albumId: Long,
        page: Int = 1,
        pageSize: Int = ALBUM_TRACK_PAGE_SIZE,
        sortAsc: Boolean = true,
    ): List<Track> = albumTracksPage(albumId, page, pageSize, sortAsc).tracks

    suspend fun resolvePlayUrl(track: Track): String {
        // 列表自带 src 码率未知，不能抢在音质挑选前面（省流量档会被绕过）；
        // 只在 baseInfo 与 m 站都失败时作最后兜底，见函数末尾。

        var baseInfoError: ApiException? = null
        try {
            return resolveFromBaseInfo(track)
        } catch (e: ApiException) {
            baseInfoError = e
            // 试听/地区/下架是明确结论，不再拿免费接口碰运气掩盖原因。
            if (e.ret == RET_PREVIEW_ONLY || e.ret == 927 || e.ret == 924) throw e
        }

        // 免费集兜底：m 站明文地址。
        try {
            val json = getJson(
                "https://m.ximalaya.com/tracks/${track.id}.json",
                referer = "https://m.ximalaya.com/sound/${track.id}",
                sendCookie = false,
            )
            val ret = json.optInt("ret", 0)
            if (ret != 0 && ret != 200) throw humanError(ret, json.optString("msg"), "播放")
            when (qualityProvider()) {
                com.lin.xmly.data.AudioQuality.DATA_SAVER ->
                    listOf("play_path_32", "play_path_64", "play_path")
                else -> listOf("play_path_64", "play_path_32", "play_path")
            }
                // m 站兜底同样要查试听标记：付费集 m 站可能只给
                // _preview_ 片段，拿它当正片播 30 秒就断、还掩盖无权限原因。
                .firstNotNullOfOrNull { key ->
                    json.optString(key).trim()
                        .takeIf { isPlainAudioUrl(it) && !isPreviewUrl(it) }
                }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }?.let { return it }

        track.playUrl?.trim()
            ?.takeIf { isPlainAudioUrl(it) && !isPreviewUrl(it) }
            ?.let { return it }
        throw baseInfoError
    }

    private suspend fun resolveFromBaseInfo(track: Track): String {
        val now = System.currentTimeMillis()
        // device=web 且不带 xm-sign：网页播放器同款。带签名会 ret=1001，
        // device=www2 给的是另一套加密，公开的网页端密钥解不开。
        val json = getJson(
            "$BASE/mobile-playpage/track/v3/baseInfo/$now?device=web&trackId=${track.id}&trackQualityLevel=1",
            referer = "$BASE/sound/${track.id}",
        )
        val ret = json.optInt("ret", -1)
        if (ret != 0) throw humanError(ret, json.optString("msg"), "播放")
        val info = json.optJSONObject("trackInfo")
            ?: throw ApiException("这一集没有可播放地址，可能已下架")
        val list = info.optJSONArray("playUrlList")
        if (list == null || list.length() == 0) {
            throw ApiException(
                if (cookieProvider().isNullOrBlank()) {
                    "这一集需要登录后播放。去「我的」登录再试"
                } else {
                    "这一集没有可播放地址，可能是付费/VIP 内容且当前账号未购买，或已下架"
                }
            )
        }
        val items = buildList {
            for (i in 0 until list.length()) list.optJSONObject(i)?.let { add(it) }
        }
        // 按 type 里的数字码率排序（M4A_128/MP3_64…）；type 里没有
        // 数字的未知码率一律排最后——旧版当 0 处理，省流量档会把
        // 未知（可能最高）码率当最低档先选。
        val sorted = sortByQuality(items, qualityProvider()) { bitrateOf(it.optString("type")) }
        var sawPreview = false
        for (item in sorted) {
            val raw = item.optString("url").trim()
            val plain = if (isPlainAudioUrl(raw)) raw else decryptPlayUrl(raw)
            if (plain == null || !isPlainAudioUrl(plain)) continue
            if (isPreviewUrl(plain)) { sawPreview = true; continue }
            return plain
        }
        // isAuthorized 字段缺失时不臆断无权限，走下面的解密失败提示。
        if (sawPreview || optBooleanLenientOrNull(info, "isAuthorized") == false) {
            throw ApiException(
                if (cookieProvider().isNullOrBlank()) {
                    "这一集是付费/VIP 内容，先去「我的」登录再试"
                } else {
                    "这一集只能试听，当前账号未购买或 VIP 未覆盖这一集"
                },
                RET_PREVIEW_ONLY,
            )
        }
        throw ApiException("播放地址解密失败，平台接口可能已变更。稍后再试")
    }

    companion object {
        const val RET_PREVIEW_ONLY = -1001

        /** 专辑曲目接口服务端每页上限（2026-12-28 实测 size=100 只回 30）。 */
        const val ALBUM_TRACK_PAGE_SIZE = 30

        /**
         * 网页播放器对 playUrlList[].url 的解密：Base64url 密文 +
         * AES-128-ECB/PKCS7，密钥为网页端公开常量。只解服务端已按
         * 账号权限下发的地址，不改变授权结果。
         */
        /** 试听片段标记：所有播放地址来源（baseInfo/m 站/列表 src）统一查。 */
        internal fun isPreviewUrl(u: String?): Boolean =
            u?.contains("_preview_", ignoreCase = true) == true

        /**
         * 明文音频地址判据。旧版只认 .m4a/.mp3/.aac 与 xmcdn 域名，
         * 合法的 https CDN 地址（.ogg/.opus/.flac、无扩展名带签名
         * 参数）会被误杀、只能走解密路径甚至直接播不了。放宽为：
         * 已知音频扩展名 / xmcdn 域名 / https 且带签名类参数 /
         * https 且路径含 audio 段；明显的网页/图片/数据扩展名仍拒。
         */
        internal fun isPlainAudioUrl(u: String?): Boolean {
            val s = u?.trim().orEmpty()
            if (s.isEmpty() || s.any { it.isWhitespace() }) return false
            val uri = runCatching { java.net.URI(s) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return false
            val host = uri.host?.lowercase() ?: return false
            if (!host.contains('.')) return false
            val path = uri.path?.lowercase().orEmpty()
            if (path.isEmpty() || path == "/") return false
            val ext = path.substringAfterLast('.', "")
            if (ext in NON_AUDIO_EXTENSIONS) return false
            if (ext in AUDIO_EXTENSIONS) return true
            if (host == "xmcdn.com" || host.endsWith(".xmcdn.com")) return true
            if (scheme != "https") return false
            val query = uri.query?.lowercase().orEmpty()
            if (query.split('&').any {
                    it.substringBefore('=') in SIGNED_QUERY_KEYS
                }
            ) return true
            return path.split('/').any { it == "audio" || it.startsWith("audio-") }
        }

        private val AUDIO_EXTENSIONS =
            setOf("m4a", "mp3", "aac", "ogg", "oga", "opus", "flac", "wav", "m4s", "mp4")
        private val NON_AUDIO_EXTENSIONS = setOf(
            "html", "htm", "json", "xml", "txt", "jpg", "jpeg", "png",
            "gif", "webp", "svg", "css", "js",
        )
        private val SIGNED_QUERY_KEYS = setOf(
            "sign", "signature", "token", "auth_key", "authkey",
            "expires", "expire", "key-pair-id", "policy",
        )

        /**
         * type 里的码率数字（M4A_128→128、MP3_32→32）；未知返回 null。
         * 不能取第一个数字：MP3 的 3、M4A 的 4 是格式名不是码率，
         * 旧版按它排序等于按格式名乱排。
         */
        internal fun bitrateOf(type: String?): Int? {
            val t = type?.trim().orEmpty()
            val raw = Regex("[_\\-](\\d+)").find(t)?.groupValues?.get(1)
                ?: Regex("^(\\d+)$").find(t)?.groupValues?.get(1)
                ?: Regex("(\\d+)\\s*(?:k|kbps)$", RegexOption.IGNORE_CASE)
                    .find(t)?.groupValues?.get(1)
            return raw?.toIntOrNull()?.takeIf { it > 0 }
        }

        /** 按音质档排序，未知码率（null）永远排最后，三档都一样。 */
        internal fun <T> sortByQuality(
            items: List<T>,
            quality: com.lin.xmly.data.AudioQuality,
            bitrate: (T) -> Int?,
        ): List<T> {
            val known = items.filter { bitrate(it) != null }
            val unknown = items.filter { bitrate(it) == null }
            val sortedKnown = when (quality) {
                com.lin.xmly.data.AudioQuality.HIGH ->
                    known.sortedByDescending { bitrate(it) }
                com.lin.xmly.data.AudioQuality.DATA_SAVER ->
                    known.sortedBy { bitrate(it) }
                com.lin.xmly.data.AudioQuality.STANDARD ->
                    known.sortedBy { kotlin.math.abs((bitrate(it) ?: 64) - 64) }
            }
            return sortedKnown + unknown
        }

        /**
         * 布尔字段宽容解析：服务端偶尔下发 1/0、"true"/"false" 字符串，
         * optBoolean 对这些一律回默认值，isPaid/hasMore/isAuthorized
         * 判错的后果是付费集当免费、分页提前到底。无法识别返回 null。
         */
        internal fun optBooleanLenientOrNull(o: JSONObject?, key: String): Boolean? {
            if (o == null || !o.has(key) || o.isNull(key)) return null
            return when (val v = o.opt(key)) {
                null -> null
                is Boolean -> v
                is Number -> v.toDouble() != 0.0
                is String -> when (v.trim().lowercase()) {
                    "true", "1", "yes", "y" -> true
                    "false", "0", "no", "n" -> false
                    else -> null
                }
                else -> null
            }
        }

        internal fun optBooleanLenient(o: JSONObject?, key: String, default: Boolean): Boolean =
            optBooleanLenientOrNull(o, key) ?: default

        /** 按序取第一个能识别的布尔字段（如 is_paid 优先于 isPaid）。 */
        internal fun firstBooleanLenient(
            o: JSONObject?,
            default: Boolean,
            vararg keys: String,
        ): Boolean = keys.firstNotNullOfOrNull { optBooleanLenientOrNull(o, it) } ?: default

        /** 整数宽容解析：数字或数字字符串；缺失/无法识别/负数返回 null。 */
        internal fun optIntOrNull(o: JSONObject?, vararg keys: String): Int? {
            if (o == null) return null
            for (key in keys) {
                if (!o.has(key) || o.isNull(key)) continue
                val v = when (val raw = o.opt(key)) {
                    null -> null
                    is Number -> raw.toInt()
                    is String -> raw.trim().toIntOrNull()
                    else -> null
                }
                if (v != null && v >= 0) return v
            }
            return null
        }

        /**
         * 分页判据（纯函数）：服务端 hasMore 优先，其次 total，
         * 都没有才按原始条数是否满页。rawCount 是过滤前的条数——
         * 用过滤后条数判会在一页里有下架/无标题条目时提前停同步。
         * 返回 (hasMore, total)。
         */
        internal fun pageHasMore(
            rawCount: Int,
            page: Int,
            pageSize: Int,
            serverHasMore: Boolean? = null,
            total: Int? = null,
        ): Boolean {
            if (rawCount <= 0) return false
            if (serverHasMore != null) return serverHasMore
            if (total != null) return page.coerceAtLeast(1) * pageSize.coerceAtLeast(1) < total
            return pageSize > 0 && rawCount >= pageSize
        }

        /** 从若干容器对象里按序找 hasMore/total，再套 pageHasMore。 */
        internal fun pagingInfo(
            rawCount: Int,
            page: Int,
            pageSize: Int,
            containers: List<JSONObject?>,
        ): Pair<Boolean, Int?> {
            val serverHasMore = containers.firstNotNullOfOrNull { c ->
                optBooleanLenientOrNull(c, "hasMore")
                    ?: optBooleanLenientOrNull(c, "has_more")
                    ?: optBooleanLenientOrNull(c, "isHasMore")
            }
            val total = containers.firstNotNullOfOrNull { c ->
                optIntOrNull(
                    c, "totalCount", "total", "numFound", "totalNum", "totalSize",
                )
            }
            return pageHasMore(rawCount, page, pageSize, serverHasMore, total) to total
        }

        internal fun decryptPlayUrl(ciphertext: String): String? = runCatching {
            // 密文可能被换行/空格折行粘贴或下发，解码前剥掉全部空白。
            val cleaned = ciphertext.filterNot { it.isWhitespace() }
            val raw = Base64.decode(cleaned, Base64.URL_SAFE)
            val key = ByteArray(PLAY_URL_KEY_HEX.length / 2) { i ->
                PLAY_URL_KEY_HEX.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            String(cipher.doFinal(raw), Charsets.UTF_8).trim()
        }.getOrNull()?.takeIf { it.startsWith("http") }

        /**
         * 封面字段各接口叫法不一（搜索 cover_path、订阅/关注 coverPath、
         * 历史 itemCoverUrl、详情 cover…），且 optString(key, default)
         * 在字段存在但为空串时不会走 default。统一按序取第一个非空值。
         * 首页精选曾因示例数据 coverUrl=null 全是橙色占位（2026-12-26），
         * 现在首页会用 albumDetail 回填真封面，这里负责把字段认全。
         */
        internal fun extractCoverUrl(o: JSONObject): String? = fixUrl(
            firstNonBlank(
                o,
                "cover_path", "coverPath", "cover", "coverUrl", "albumCover",
                "albumCoverPath",
                "albumCoverPath", "trackCoverPath", "itemCoverUrl", "picPath",
                "imgPath", "imageUrl", "largeLogo", "middleLogo", "smallLogo",
            )
        )

        internal fun firstNonBlank(o: JSONObject, vararg keys: String): String? =
            keys.firstNotNullOfOrNull { o.optString(it).trim().ifBlank { null } }

        internal fun fixUrl(u: String?): String? {
            var s = u?.trim().orEmpty()
            if (s.isEmpty()) return null
            s = s.substringBefore("!op_type=").substringBefore("!strip=")
            return when {
                s.startsWith("//") -> "https:$s"
                s.startsWith("http://") -> "https://" + s.removePrefix("http://")
                s.startsWith("http") -> s
                else -> "https://imagev2.xmcdn.com/" + s.trimStart('/')
            }
        }

        private const val PLAY_URL_KEY_HEX = "aaad3e4fd540b0f79dca95606e72bf93"
        // 历史合并签名材料串（公开第三方实现中的接口常量，非账号凭据）。
        private const val HISTORY_SIGN_MATERIAL =
            "23627d1451047b8d257a96af5db359538f081d651df75b4aa169508547208159"
        private const val BASE = "https://www.ximalaya.com"
        private const val UA_WEB = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
        private const val UA_MOBILE = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
    }

    // ---- 登录与账号 ----

    suspend fun createQrLogin(): QrLoginSession {
        val json = getJson(
            "https://passport.ximalaya.com/web/qrCode/gen?level=L&source=ximalaya-web",
            referer = "$BASE/",
            sendCookie = false,
        )
        if (json.optInt("ret", -1) != 0 || json.optString("qrId").isBlank() || json.optString("img").isBlank()) {
            throw ApiException("登录二维码生成失败，请稍后重试")
        }
        return QrLoginSession(
            qrId = json.optString("qrId"),
            imageBase64 = json.optString("img"),
            expiresAtMs = System.currentTimeMillis() + 3 * 60 * 1000,
        )
    }

    /** 返回非空 Cookie 表示扫码确认成功；等待扫码/确认时返回 null。 */
    suspend fun checkQrLogin(qrId: String): String? {
        val response = getRaw(
            "https://passport.ximalaya.com/web/qrCode/check/${URLEncoder.encode(qrId, "UTF-8")}/${System.currentTimeMillis()}",
            referer = "$BASE/",
            sendCookie = false,
            followRedirects = false,
        )
        // 成功时可能直接 302 并在 Set-Cookie 下发登录态；跟随重定向会丢 cookie。
        val json = runCatching { parseJson(response.text) }.getOrNull()
        if (json != null && json.optInt("ret", -1) != 0) return null
        val cookies = linkedMapOf<String, String>()
        response.setCookies.forEach { raw ->
            val first = raw.substringBefore(';')
            val eq = first.indexOf('=')
            if (eq > 0) {
                val name = first.substring(0, eq).trim()
                val value = first.substring(eq + 1).trim()
                // 删除 cookie 的空值/过期标记不能拼进登录 Cookie。
                if (value.isNotBlank() && !raw.contains("expires=Thu, 01 Jan 1970", true)) {
                    cookies[name] = value
                }
            }
        }
        if (cookies["1&_token"].isNullOrBlank()) return null
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    /**
     * 当前账号三态版：401 / isNeedLogin / 无 Cookie = 未登录；
     * 空 data、uid 不合法、ret 异常、网络失败 = Error。
     * 界面据此决定「清登录态重新扫码」还是「同步失败稍后重试」，
     * 不能再把两者都当未登录。
     */
    suspend fun currentUserResult(
        cookieOverride: String? = null,
        onRenewed: (String) -> Unit = {},
    ): CurrentUserResult {
        val cookie = cookieOverride ?: cookieProvider()
        if (cookie.isNullOrBlank()) return CurrentUserResult.NotLoggedIn
        return try {
            val response = getRaw("$BASE/revision/main/getCurrentUser", referer = "$BASE/",
                cookieOverride = cookie, followRedirects = false)
            if (response.code !in 200..299) return CurrentUserResult.Error("账号验证暂时不可用，请稍后刷新")
            val result = parseCurrentUser(parseJson(response.text))
            if (result is CurrentUserResult.LoggedIn) {
                val updated = AccountSession.renewed(cookie, result.profile.uid, response.setCookies)
                if (updated != cookie) onRenewed(updated)
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.ret == 401) CurrentUserResult.NotLoggedIn
            else CurrentUserResult.Error(e.message ?: "同步账号失败，请稍后重试", e.ret)
        }
    }

    /** getCurrentUser 响应解析（纯逻辑，单测覆盖三态）。 */
    internal fun parseCurrentUser(json: JSONObject): CurrentUserResult {
        val data = json.optJSONObject("data")
        val needLogin = optBooleanLenient(json, "isNeedLogin", false) ||
            optBooleanLenient(data, "isNeedLogin", false)
        if (needLogin) return CurrentUserResult.NotLoggedIn
        if (!json.has("ret")) {
            return CurrentUserResult.Error("同步账号异常，平台接口可能已变更。稍后再试")
        }
        val ret = json.optInt("ret", -1)
        if (ret == 401) return CurrentUserResult.NotLoggedIn
        if (ret != 200) {
            val msg = json.optString("msg")
            if (msg.contains("未登录") || msg.contains("need login", true)) {
                return CurrentUserResult.NotLoggedIn
            }
            val e = humanError(ret, msg, "同步账号")
            return CurrentUserResult.Error(e.message ?: "同步账号失败，请稍后重试", ret)
        }
        val d = data ?: return CurrentUserResult.Error("同步账号异常：账号信息为空，稍后再试", malformed = true)
        val uid = d.optLong("uid")
        if (uid <= 0) {
            return CurrentUserResult.Error("同步账号异常：账号信息不完整，稍后再试", malformed = true)
        }
        return CurrentUserResult.LoggedIn(
            UserProfile(
                uid = uid,
                nickname = d.optString("nickname").ifBlank { "喜马拉雅用户" },
                avatarUrl = fixUrl(firstNonBlank(d, "avatar", "avatarUrl", "headPic", "coverPath", "largeLogo")),
                isVip = optBooleanLenient(d, "isVip", false),
                vipExpireTime = parseVipExpireTime(d),
            )
        )
    }


        /**
         * VIP 到期时间宽容解析：数字/数字字符串/日期字符串都收，
         * 字段名按序试 vipExpireTime 等常见写法，嵌套 vip 对象也看。
         * 解析不出返回 0，界面走兜底文案不编造。
         */
        internal fun parseVipExpireTime(d: JSONObject): Long {
            val keys = listOf(
                "vipExpireTime", "vipEndTime", "vipExpiredTime",
                "vipExpireDate", "expireTime", "endTime",
            )
            val sources = listOfNotNull(
                d, d.optJSONObject("vip"), d.optJSONObject("vipInfo"),
                d.optJSONObject("member"), d.optJSONObject("memberInfo"),
            )
            for (src in sources) {
                for (key in keys) {
                    if (!src.has(key) || src.isNull(key)) continue
                    when (val raw = src.opt(key)) {
                        is Number -> if (raw.toLong() > 0) return raw.toLong()
                        is String -> {
                            val t = raw.trim()
                            t.toLongOrNull()?.let { if (it > 0) return it }
                            for (pattern in listOf(
                                "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss",
                                "yyyy-MM-dd", "yyyy/MM/dd",
                            )) {
                                val parsed = runCatching {
                                    java.text.SimpleDateFormat(pattern, java.util.Locale.CHINA)
                                        .parse(t)?.time
                                }.getOrNull()
                                if (parsed != null && parsed > 0) return parsed
                            }
                        }
                        else -> Unit
                    }
                }
            }
            return 0L
        }

    /**
     * 旧签名兼容：已登录给资料，未登录给 null；服务端/网络异常仍抛
     * ApiException（与旧行为一致），空 data/uid 不合法仍给 null。
     * 新代码请用 currentUserResult() 区分未登录与异常。
     */
    suspend fun currentUser(cookieOverride: String? = null): UserProfile? =
        when (val result = currentUserResult(cookieOverride)) {
            is CurrentUserResult.LoggedIn -> result.profile
            CurrentUserResult.NotLoggedIn -> null
            is CurrentUserResult.Error ->
                if (result.malformed) null
                else throw ApiException(result.message, result.ret)
        }

    suspend fun mySubscriptions(page: Int = 1, pageSize: Int = 50): List<Album> =
        mySubscriptionsPage(page, pageSize).items

    suspend fun mySubscriptionsPage(page: Int = 1, pageSize: Int = 50): AlbumPage {
        requireCookie("查看订阅")
        val json = getJson(
            "$BASE/revision/my/getSubscriptionSynthesize?pageNum=$page&pageSize=$pageSize",
            referer = "$BASE/my/subscribed",
        )
        checkRet(json, "同步订阅")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("albumsInfo")
            ?: throw ApiException("订阅同步异常，平台接口可能已变更。稍后再试")
        val albums = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val anchor = o.optJSONObject("anchor")
                add(
                    Album(
                        id = o.optLong("id", o.optLong("albumId")),
                        title = cleanText(o.optString("title")),
                        coverUrl = extractCoverUrl(o),
                        anchorName = anchor?.optString("anchorNickName")?.ifBlank { null }
                            ?: o.optString("anchorName").ifBlank { null },
                        intro = stripHtml(firstNonBlank(o, "description", "subTitle").orEmpty()),
                        playCount = o.optLong("playCount"),
                        trackCount = o.optInt("trackCount"),
                        isPaid = optBooleanLenient(o, "isPaid", false),
                        anchorUid = anchor?.optLong("anchorUid") ?: 0,
                        lastTrackTitle = o.optString("lastUptrackTitle").ifBlank { null },
                    )
                )
            }
        }.filter { it.id > 0 && it.title.isNotBlank() }
        // 判到底用原始条数/服务端 hasMore/total，不用过滤后条数：
        // 一页里混着下架专辑时过滤后不足 50，旧版会提前停同步。
        val (hasMore, total) = pagingInfo(arr.length(), page, pageSize, listOf(data))
        return AlbumPage(albums, hasMore, total, arr.length(), page, pageSize)
    }

    /** 订阅全量：按分页信息翻到底（上限 10 页防异常）。 */
    suspend fun myAllSubscriptions(): List<Album> {
        val all = mutableListOf<Album>()
        for (page in 1..10) {
            val result = mySubscriptionsPage(page = page)
            all += result.items
            if (!result.hasMore) break
        }
        return all.distinctBy { it.id }
    }

    suspend fun myLikedTracks(page: Int = 1, pageSize: Int = 50): List<Track> =
        myLikedTracksPage(page, pageSize).items

    suspend fun myLikedTracksPage(page: Int = 1, pageSize: Int = 50): TrackPage {
        requireCookie("查看喜欢")
        val json = getJson(
            "$BASE/revision/my/getLikeTracks?pageNum=$page&pageSize=$pageSize",
            referer = "$BASE/my/like",
        )
        checkRet(json, "同步喜欢")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("tracksList")
            ?: throw ApiException("喜欢同步异常，平台接口可能已变更。稍后再试")
        val tracks = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val albumId = o.optLong("albumId").takeIf { it > 0 }
                    ?: Regex("/album/(\\d+)").find(o.optString("albumUrl"))?.groupValues?.get(1)?.toLongOrNull()
                    ?: 0
                add(
                    Track(
                        id = o.optLong("trackId", o.optLong("id")),
                        albumId = albumId,
                        title = cleanText(firstNonBlank(o, "trackTitle", "title").orEmpty()),
                        durationSec = o.optInt("length", o.optInt("trackLength")),
                        playCount = o.optLong("trackPlayCount", o.optLong("playCount")),
                        isPaid = optBooleanLenient(o, "isPaid", false),
                        coverUrl = extractCoverUrl(o),
                        albumTitle = o.optString("albumName").ifBlank { null },
                        anchorName = o.optString("anchorName").ifBlank { null },
                    )
                )
            }
        }.filter { it.id > 0 && it.title.isNotBlank() }
        val (hasMore, total) = pagingInfo(arr.length(), page, pageSize, listOf(data))
        return TrackPage(tracks, hasMore, total, arr.length(), page, pageSize)
    }

    suspend fun myAllLikedTracks(): List<Track> {
        val all = mutableListOf<Track>()
        for (page in 1..10) {
            val result = myLikedTracksPage(page = page)
            all += result.items
            if (!result.hasMore) break
        }
        return all.distinctBy { it.id }
    }

    /**
     * 账号云端收听历史：官方 App 听过的记录在这里读到（只读）。
     * 返回按 今天→昨天→更早、组内最新在前；同一集多次收听只留最新一条。
     */
    suspend fun myCloudHistory(page: Int = 1, pageSize: Int = 30): List<CloudHistoryItem> =
        myCloudHistoryPage(page, pageSize).items

    suspend fun myCloudHistoryPage(page: Int = 1, pageSize: Int = 30): CloudHistoryPage {
        requireCookie("查看收听历史")
        val json = getJson(
            "$BASE/revision/track/history/listen?includeChannel=false&includeRadio=false" +
                "&pageNum=$page&pageSize=$pageSize",
            referer = "$BASE/my/history",
        )
        if (optBooleanLenient(json, "isNeedLogin", false)) {
            throw ApiException("收听历史暂未通过账号验证，请稍后刷新", 401)
        }
        checkRet(json, "同步收听历史")
        val data = json.optJSONObject("data")
            ?: throw ApiException("云端历史为空，稍后再试")
        val groups = listOf("today" to "今天", "yesterday" to "昨天", "earlier" to "更早")
        if (groups.none { data.has(it.first) }) {
            throw ApiException("云端历史异常，平台接口可能已变更。稍后再试")
        }
        // 原始条数 = 三组之和（过滤/去重前），判到底不能用过滤后条数：
        // 一页里有已删/视频/重复集时过滤后不足 30，旧版会提前停。
        val rawCount = groups.sumOf { data.optJSONArray(it.first)?.length() ?: 0 }
        val seen = mutableSetOf<Long>()
        val items = buildList {
            for ((key, label) in groups) {
                val arr = data.optJSONArray(key) ?: continue
                val rows = buildList {
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it) }
                }.sortedByDescending { it.optLong("startedAt") }
                for (o in rows) {
                    if (optBooleanLenient(o, "isDeleted", false)) continue
                    if (optBooleanLenient(o, "childIsVideo", false)) continue
                    if (o.has("type") && o.optInt("type") != 1) continue
                    val trackId = o.optLong("childId")
                    if (trackId <= 0 || !seen.add(trackId)) continue
                    val albumTitle = cleanText(o.optString("itemTitle"))
                    val cover = extractCoverUrl(o)
                    add(
                        CloudHistoryItem(
                            track = Track(
                                id = trackId,
                                albumId = o.optLong("itemId"),
                                title = cleanText(o.optString("childTitle")),
                                durationSec = o.optInt("length"),
                                playCount = 0,
                                isPaid = optBooleanLenient(o, "isPaid", false),
                                coverUrl = cover,
                                albumTitle = albumTitle.ifBlank { null },
                                anchorName = o.optString("userName").ifBlank { null },
                            ),
                            albumTitle = albumTitle,
                            coverUrl = cover,
                            breakSecond = o.optInt("breakSecond").coerceAtLeast(0),
                            startedAtMs = normalizeEpochMs(o.optLong("startedAt")),
                            group = label,
                        )
                    )
                }
            }
        }.filter { it.track.title.isNotBlank() }
        val (hasMore, total) = pagingInfo(rawCount, page, pageSize, listOf(data, json))
        return CloudHistoryPage(items, hasMore, total, rawCount, page, pageSize)
    }

    /** startedAt 可能是秒也可能是毫秒；不归一化的话与本机
     *  updatedAtMs 比大小必输，云端进度永远被本机旧记录盖掉。 */
    internal fun normalizeEpochMs(raw: Long): Long = when {
        raw <= 0 -> 0L
        raw < 100_000_000_000L -> raw * 1000L
        else -> raw
    }

    /** 云端历史多取几页，继续收听不只剩最近 30 条。 */
    suspend fun myAllCloudHistory(): List<CloudHistoryItem> {
        val all = mutableListOf<CloudHistoryItem>()
        for (page in 1..3) {
            val result = myCloudHistoryPage(page = page)
            all += result.items
            if (!result.hasMore) break
        }
        return all.distinctBy { it.track.id }
    }

    /**
     * 把一条播放进度回写到官方云端历史（默认开，设置里关闭后不调用）。
     *
     * 走官方历史合并接口：表单 mergeRecords（endedAt/startedAt/type/
     * itemId/childId/breakSecond/direction）+ signature。签名是对
     * 「参数按 key 排序拼 k=v& + 上下文（uid/token/device/deviceId/
     * version/channel/impl）」整串 ASCII 小写后取 MD5。服务端回
     * data.syncPoint 才算确认成功；没有确认就抛错，队列保留重试，
     * 不假装同步。token 只从本机 Cookie 解析，不落日志。
     */
    suspend fun reportCloudProgress(item: com.lin.xmly.data.PendingCloudProgress) {
        val cookie = requireCookie("同步播放进度")
        val context = historyContext(cookie, deviceIdProvider())
            ?: throw ApiException("登录信息不完整，无法同步进度，请重新登录", 401)
        if (item.albumId <= 0) {
            throw ApiException("这集缺少专辑信息，无法同步进度", 400)
        }
        val endedAt = item.updatedAtMs.coerceAtLeast(1L)
        val startedAt = minOf(endedAt, maxOf(1L, endedAt - item.positionMs))
        val breakSecond = (item.positionMs / 1000).coerceIn(
            0L,
            if (item.durationSec > 0) item.durationSec.toLong() else Long.MAX_VALUE,
        )
        val mergeRecords = JSONArray().put(
            JSONObject()
                .put("endedAt", endedAt.toString())
                .put("startedAt", startedAt.toString())
                .put("type", "1")
                .put("itemId", item.albumId.toString())
                .put("childId", item.trackId.toString())
                .put("breakSecond", breakSecond.toString())
                .put("direction", 0)
        ).toString()
        val params = linkedMapOf(
            "mergeRecords" to mergeRecords,
            "signature" to historySignature(mapOf("mergeRecords" to mergeRecords) + context),
        )
        val json = postFormJson(
            url = "https://xdcs-collector.ximalaya.com/nyx/v1/history/merge/android",
            params = params,
            cookie = historyCookie(context),
            userAgent = "ting_3.4.10.3(Android,30)",
        )
        val rawData = json.opt("data")
        val data: JSONObject? = if (rawData is JSONObject) rawData
            else if (rawData is String) runCatching { JSONObject(rawData) }.getOrNull()
            else null
        val syncPoint = data?.let {
            optIntOrNull(it, "syncPoint")?.toLong()
                ?: it.optString("syncPoint").toLongOrNull()
        }
        if (syncPoint == null || syncPoint < 0) {
            throw ApiException("平台未确认进度同步，稍后自动重试")
        }
    }

    /** 从登录 Cookie 解析历史接口上下文；缺 token/uid 返回 null。 */
    internal fun historyContext(cookie: String, fallbackDeviceId: String): Map<String, String>? {
        val token = Regex("""(?:^|;\s*)1&_token=([^;\s]+)""").find(cookie)
            ?.groupValues?.get(1)?.trim().orEmpty()
        val uid = token.substringBefore('&')
        val tokenRest = token.substringAfter('&', "")
        if (!uid.matches(Regex("[1-9][0-9]*")) || tokenRest.isBlank()) return null
        val deviceField = Regex("""(?:^|;\s*)1&_device=([^;\s]+)""").find(cookie)
            ?.groupValues?.get(1).orEmpty()
        val cookieDeviceId = deviceField.split('&').getOrNull(1).orEmpty()
        val deviceId = cookieDeviceId.ifBlank { fallbackDeviceId.trim() }
        if (!deviceId.matches(Regex("[A-Za-z0-9_.:\\-]{1,128}"))) return null
        return linkedMapOf(
            "uid" to uid,
            "token" to tokenRest,
            "device" to "android",
            "deviceId" to deviceId,
            "version" to "3.4.10",
            "channel" to "and-f5",
            "impl" to "com.ximalaya.ting.lite",
        )
    }

    private fun historyCookie(context: Map<String, String>): String =
        "1&_token=${context["uid"]}&${context["token"]}; " +
            "1&_device=android&${context["deviceId"]}&3.4.10; " +
            "channel=and-f5; impl=com.ximalaya.ting.lite; appid=1463"

    /** 历史合并签名：k=v& 按 key 排序拼接 + 材料串，ASCII 小写后 MD5。 */
    internal fun historySignature(params: Map<String, String>): String {
        val text = params.keys.sorted().joinToString("") { "$it=${params[it]}&" } +
            HISTORY_SIGN_MATERIAL
        val asciiLower = buildString(text.length) {
            for (c in text) append(if (c in 'A'..'Z') c.lowercaseChar() else c)
        }
        return MessageDigest.getInstance("MD5")
            .digest(asciiLower.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    // ---- 评论（只读，2026-12-26 实测 mobile 端点匿名可读）----

    /** 专辑评论：mobile.ximalaya.com/album-comment-mobile/...，按热度排。 */
    suspend fun albumComments(albumId: Long, page: Int = 1, pageSize: Int = 20): CommentPage {
        val now = System.currentTimeMillis()
        val json = getJson(
            "https://mobile.ximalaya.com/album-comment-mobile/album/comment/list/query/$now" +
                "?albumId=$albumId&pageId=$page&pageSize=$pageSize&order=content-score-desc",
            referer = "$BASE/album/$albumId",
            sendCookie = false,
            userAgent = UA_MOBILE,
        )
        if (json.optInt("ret", -1) != 0) throw humanError(json.optInt("ret"), json.optString("msg"), "加载评论")
        return parseAlbumCommentPage(json, page, pageSize)
    }

    internal fun parseAlbumCommentPage(json: JSONObject, page: Int, pageSize: Int): CommentPage {
        val data = json.optJSONObject("data")
            ?: throw ApiException("评论加载异常，平台接口可能已变更。稍后再试")
        val pagination = data.optJSONObject("comments")
            ?: throw ApiException("评论加载异常，平台接口可能已变更。稍后再试")
        val list = pagination.optJSONArray("list")
            ?: throw ApiException("评论加载异常，平台接口可能已变更。稍后再试")
        return commentPage(parseComments(list), list.length(), pagination, page, pageSize)
    }

    /**
     * 评论分页判据：maxPageId 优先，其次 total；两者都缺失时按
     * 原始条数是否满页判。旧版 total 缺失时默认成过滤后条数，
     * page*pageSize<total 几乎恒假，满页也说到底、翻不了页。
     * total 缺失时回的 total 是已见条数下限（估算，界面只作展示）。
     */
    private fun commentPage(
        comments: List<CommentItem>,
        rawCount: Int,
        container: JSONObject,
        page: Int,
        pageSize: Int,
    ): CommentPage {
        val total = optIntOrNull(container, "totalCount", "total")
        val maxPage = optIntOrNull(container, "maxPageId") ?: 0
        val hasMore = when {
            rawCount <= 0 -> false
            maxPage > 0 -> page < maxPage
            total != null -> page * pageSize < total
            else -> pageSize > 0 && rawCount >= pageSize
        }
        val displayTotal = total
            ?: ((page - 1).coerceAtLeast(0) * pageSize.coerceAtLeast(0) + rawCount)
        return CommentPage(comments, displayTotal, hasMore)
    }

    /** 单集评论：mobile.ximalaya.com/comment-mobile/v1/track/comment/...。 */
    suspend fun trackComments(trackId: Long, page: Int = 1, pageSize: Int = 20): CommentPage {
        val now = System.currentTimeMillis()
        val json = getJson(
            "https://mobile.ximalaya.com/comment-mobile/v1/track/comment/$now" +
                "?trackId=$trackId&pageId=$page&pageSize=$pageSize" +
                "&hotPageId=1&hotPageSize=0&order=0&showVersion=1&source=2",
            referer = "$BASE/sound/$trackId",
            // 评论只读且匿名可读，不把登录 Cookie 发给评论端点。
            sendCookie = false,
            userAgent = UA_MOBILE,
        )
        if (json.optInt("ret", -1) != 0) throw humanError(json.optInt("ret"), json.optString("msg"), "加载评论")
        return parseTrackCommentPage(json, page, pageSize)
    }

    internal fun parseTrackCommentPage(json: JSONObject, page: Int, pageSize: Int): CommentPage {
        val container = json.optJSONObject("comment")
            ?: throw ApiException("评论加载异常，平台接口可能已变更。稍后再试")
        val list = container.optJSONArray("list")
            ?: throw ApiException("评论加载异常，平台接口可能已变更。稍后再试")
        return commentPage(parseComments(list), list.length(), container, page, pageSize)
    }

    internal fun parseComments(list: JSONArray): List<CommentItem> = buildList {
        for (i in 0 until list.length()) {
            // id 缺失时给负的合成 id，避免 distinctBy 把多条评论并成一条
            val o = list.optJSONObject(i) ?: continue
            val content = stripHtml(o.optString("content")).orEmpty()
            if (content.isBlank()) continue
            add(
                CommentItem(
                    id = o.optLong("commentId", o.optLong("id")).takeIf { it > 0 }
                        ?: (-(i + 1).toLong() - content.hashCode().toLong().and(0xFFFF)),
                    author = cleanText(firstNonBlank(o, "nickname", "nickName", "userName").orEmpty())
                        .ifBlank { "听友" },
                    avatarUrl = fixUrl(firstNonBlank(o, "smallHeader", "avatarPath", "avatar")),
                    content = content,
                    createdAtMs = o.optLong("createdAt"),
                    likes = o.optInt("likes"),
                    replyCount = o.optInt("replyCount"),
                    region = o.optString("region").ifBlank { null },
                    isHighQuality = optBooleanLenient(o, "isHighQuality", false),
                )
            )
        }
    }.distinctBy { it.id }

    suspend fun myFollowing(uid: Long, page: Int = 1, pageSize: Int = 50): List<Anchor> =
        myFollowingPage(uid, page, pageSize).items

    suspend fun myFollowingPage(uid: Long, page: Int = 1, pageSize: Int = 50): AnchorPage {
        if (uid <= 0) return AnchorPage(emptyList(), false, 0, 0, page, pageSize)
        val json = getJson(
            "$BASE/revision/user/following?uid=$uid&page=$page&pageSize=$pageSize",
            referer = "$BASE/zhubo/$uid/follow",
        )
        checkRet(json, "同步关注")
        val data = json.optJSONObject("data")
        val arr = data?.optJSONArray("followingsPageInfo")
            ?: throw ApiException("关注同步异常，平台接口可能已变更。稍后再试")
        val anchors = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    Anchor(
                        uid = o.optLong("uid"),
                        nickname = cleanText(firstNonBlank(o, "anchorNickName", "nickname").orEmpty()),
                        coverUrl = extractCoverUrl(o),
                        description = stripHtml(o.optString("description")),
                        albumCount = o.optInt("albumCount"),
                        fansCount = o.optLong("followerCount"),
                    )
                )
            }
        }.filter { it.uid > 0 && it.nickname.isNotBlank() }
        val (hasMore, total) = pagingInfo(arr.length(), page, pageSize, listOf(data))
        return AnchorPage(anchors, hasMore, total, arr.length(), page, pageSize)
    }

    suspend fun myAllFollowing(uid: Long): List<Anchor> {
        val all = mutableListOf<Anchor>()
        for (page in 1..10) {
            val result = myFollowingPage(uid, page = page)
            all += result.items
            if (!result.hasMore) break
        }
        return all.distinctBy { it.uid }
    }

    // ---- 内部 ----

    internal fun parseShowTracks(arr: JSONArray, fallbackAlbumId: Long): List<Track> = buildList {
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            add(
                Track(
                    id = o.optLong("trackId").takeIf { it > 0 } ?: o.optLong("id"),
                    // 字段存在但为 0 时 optLong(key, fallback) 不走 fallback，
                    // albumId=0 会让历史单集补队列直接失效。
                    albumId = o.optLong("albumId").takeIf { it > 0 } ?: fallbackAlbumId,
                    title = cleanText(
                        firstNonBlank(o, "trackName", "trackTitle", "title").orEmpty()
                    ),
                    durationSec = listOf("duration", "length", "trackLength", "durationSec")
                        .firstNotNullOfOrNull { o.optInt(it).takeIf { v -> v > 0 } } ?: 0,
                    playCount = o.optLong("playCount").takeIf { it > 0 }
                        ?: o.optLong("trackPlayCount"),
                    // 列表 src 若是试听片段不存，免得兜底路径拿它当正片。
                    playUrl = o.optString("src", o.optString("playUrl")).trim()
                        .takeIf { isPlainAudioUrl(it) && !isPreviewUrl(it) },
                    isPaid = optBooleanLenient(o, "isPaid", false),
                    coverUrl = extractCoverUrl(o),
                    albumTitle = o.optString("albumName").ifBlank { null },
                )
            )
        }
    }.filter { it.id > 0 && it.title.isNotBlank() }

    private fun requireCookie(action: String): String =
        cookieProvider()?.takeIf { it.isNotBlank() }
            ?: throw ApiException("先登录，才能$action", 401)

    private fun checkRet(json: JSONObject, action: String) {
        if (!json.has("ret")) {
            throw ApiException("${action}异常，平台接口可能已变更。稍后再试")
        }
        val ret = json.optInt("ret", -1)
        if (ret != 200) throw humanError(ret, json.optString("msg"), action)
    }

    private fun humanError(ret: Int, msg: String, action: String): ApiException {
        val text = when {
            ret == 401 || msg.contains("未登录") || msg.contains("need login", true) ->
                "${action}暂未通过账号验证，请稍后刷新"
            ret == 924 || msg.contains("下架") -> "这个内容已下架，换一个试试"
            ret == 927 || msg.contains("地区") || msg.contains("版权方") ->
                "这个内容在当前地区暂时不能播放"
            ret == 1001 || msg.contains("繁忙") -> "平台接口繁忙，稍后再试"
            msg.isNotBlank() && msg != "成功" -> "${action}失败：$msg"
            else -> "${action}失败，请稍后重试"
        }
        return ApiException(text, ret)
    }

    private class RawResponse(val text: String, val setCookies: List<String>, val code: Int)

    private suspend fun getJson(
        url: String,
        referer: String,
        signed: Boolean = false,
        sendCookie: Boolean = true,
        cookieOverride: String? = null,
        userAgent: String = UA_WEB,
    ): JSONObject = parseJson(getRaw(url, referer, signed, sendCookie, cookieOverride, userAgent).text)

    /** 表单 POST（进度回写用）：不跟随重定向，响应封顶，错误带 HTTP 码。 */
    private suspend fun postFormJson(
        url: String,
        params: Map<String, String>,
        cookie: String,
        userAgent: String,
        referer: String? = null,
        action: String = "进度同步",
    ): JSONObject = withContext(Dispatchers.IO) {
        val body = params.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            if (!referer.isNullOrBlank()) setRequestProperty("Referer", referer)
            setRequestProperty("Cookie", cookie)
        }
        try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.let { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0
                input.use {
                    while (true) {
                        val n = it.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 2 * 1024 * 1024) {
                            throw ApiException("平台返回异常，可能被风控或接口已变更。稍后再试")
                        }
                        out.write(buf, 0, n)
                    }
                }
                String(out.toByteArray(), Charsets.UTF_8)
            } ?: ""
            if (code !in 200..299) {
                throw ApiException(
                    when (code) {
                        401, 403 -> "本次请求未通过平台验证，请稍后重试"
                        404, 405 -> "平台${action}接口已变更，暂时不能${action}"
                        429 -> "请求太频繁，被平台限流了。稍后再试"
                        else -> "${action}失败（HTTP $code），稍后再试"
                    },
                    code,
                )
            }
            parseJson(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ApiException("网络超时，${action}稍后重试", cause = e)
        } catch (e: UnknownHostException) {
            throw ApiException("网络连接失败，${action}稍后重试", cause = e)
        } finally {
            conn.disconnect()
        }
    }

    private fun parseJson(text: String): JSONObject = try {
        JSONObject(text)
    } catch (_: Exception) {
        throw ApiException("平台返回异常，可能被风控或接口已变更。稍后再试")
    }

    private suspend fun getRaw(
        url: String,
        referer: String,
        signed: Boolean = false,
        sendCookie: Boolean = true,
        cookieOverride: String? = null,
        userAgent: String = UA_WEB,
        followRedirects: Boolean = true,
    ): RawResponse = withContext(Dispatchers.IO) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 15_000
            instanceFollowRedirects = followRedirects
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Referer", referer)
            setRequestProperty("Accept", "application/json, text/plain, */*")
            if (signed) setRequestProperty("xm-sign", XmSign.sign())
            if (sendCookie) (cookieOverride ?: cookieProvider())?.let { setRequestProperty("Cookie", it) }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..399) conn.inputStream else conn.errorStream
            val text = stream?.let { input ->
                // 响应大小封顶：接口异常/风控页不能把整包读进内存。
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(32 * 1024)
                var total = 0
                input.use {
                    while (true) {
                        val n = it.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > 5 * 1024 * 1024) {
                            throw ApiException("平台返回异常，可能被风控或接口已变更。稍后再试")
                        }
                        out.write(buf, 0, n)
                    }
                }
                String(out.toByteArray(), Charsets.UTF_8)
            } ?: ""
            if (code !in 200..399 || (code in 300..399 && followRedirects)) {
                throw ApiException(
                    when (code) {
                        401, 403 -> "本次请求未通过平台验证，请稍后重试"
                        404 -> "内容不存在或已下架"
                        429 -> "请求太频繁，被平台限流了。稍后再试"
                        else -> "网络请求失败（HTTP $code），稍后再试"
                    },
                    code,
                )
            }
            val setCookies = conn.headerFields.entries
                .filter { it.key?.equals("Set-Cookie", ignoreCase = true) == true }
                .flatMap { it.value }
            RawResponse(text, setCookies, code)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            DiagnosticsLog.recordError("网络", "请求超时")
            throw ApiException("网络超时，检查网络后重试", cause = e)
        } catch (e: UnknownHostException) {
            DiagnosticsLog.recordError("网络", "DNS 解析失败")
            throw ApiException("连不上喜马拉雅，检查网络后重试", cause = e)
        } catch (e: ApiException) {
            DiagnosticsLog.recordError("接口", e.message)
            throw e
        } catch (e: Exception) {
            DiagnosticsLog.recordError("网络", e)
            throw ApiException("网络请求失败，检查网络后重试", cause = e)
        } finally {
            conn.disconnect()
        }
    }


    private fun cleanText(s: String): String = stripHtml(s).orEmpty()

    internal fun stripHtml(s: String): String? {
        var text = s.replace(Regex("<[^>]+>"), "")
        text = text
            .replace("&nbsp;", " ")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        // 数字实体 &#12345; / &#x1F600;
        text = Regex("&#(x[0-9a-fA-F]+|\\d+);").replace(text) { m ->
            val raw = m.groupValues[1]
            val code = if (raw.startsWith("x", true)) {
                raw.drop(1).toIntOrNull(16)
            } else raw.toIntOrNull()
            code?.takeIf { it in 1..0x10FFFF }
                ?.let { String(Character.toChars(it)) } ?: m.value
        }
        return text.replace("&amp;", "&").trim().ifBlank { null }
    }
}
