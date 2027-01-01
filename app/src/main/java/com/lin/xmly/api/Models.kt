package com.lin.xmly.api

/** 领域模型：接口层解析后只暴露这些，UI 不碰原始 JSON。 */
data class Album(
    val id: Long,
    val title: String,
    val coverUrl: String?,
    val anchorName: String?,
    val intro: String?,
    val playCount: Long,
    val trackCount: Int,
    val isPaid: Boolean,
    val anchorUid: Long = 0,
    val lastTrackTitle: String? = null,
)

/** 官网真分类（/revision/category/v2/allCategory），频道栏按 orderNum 排。 */
data class Category(
    val id: Long,
    val title: String,
    val name: String,
    val orderNum: Int = 0,
)

data class Track(
    val id: Long,
    val albumId: Long,
    val title: String,
    val durationSec: Int,
    val playCount: Long,
    /** 播放地址会过期，点播时现解析；列表里通常为空。 */
    val playUrl: String? = null,
    val isPaid: Boolean = false,
    val coverUrl: String? = null,
    val albumTitle: String? = null,
    val anchorName: String? = null,
)

data class UserProfile(
    val uid: Long,
    val nickname: String,
    val avatarUrl: String?,
    val isVip: Boolean,
    val vipExpireTime: Long,
)

/**
 * 当前账号三态：未登录（无 Cookie / 401 / isNeedLogin）与接口异常
 * （空 data、uid 不合法、网络/服务端错误）必须分开——旧 currentUser()
 * 把两者都压成 null，界面会把「同步失败」误报成「登录失效」并清登录态。
 */
sealed interface CurrentUserResult {
    data class LoggedIn(val profile: UserProfile) : CurrentUserResult
    data object NotLoggedIn : CurrentUserResult
    /** malformed=true 表示 ret 正常但 data 为空/uid 不合法（旧 currentUser 对此回 null）。 */
    data class Error(
        val message: String,
        val ret: Int? = null,
        val malformed: Boolean = false,
    ) : CurrentUserResult
}

/**
 * 带分页信息的一页结果。hasMore 以服务端 hasMore/total 为准，
 * 缺失时按原始条数（rawCount，未过滤前）是否满页判断——绝不能用
 * 过滤后条数判到底（被过滤掉的下架/无标题条目会让同步提前停）。
 * total 为服务端给出的总数，接口没给时为 null。
 */
data class PagedResult<T>(
    val items: List<T>,
    val hasMore: Boolean,
    val total: Int? = null,
    val rawCount: Int = items.size,
    val page: Int = 1,
    val pageSize: Int = items.size,
)

typealias AlbumPage = PagedResult<Album>
typealias TrackPage = PagedResult<Track>
typealias AnchorPage = PagedResult<Anchor>
typealias CloudHistoryPage = PagedResult<CloudHistoryItem>

data class Anchor(
    val uid: Long,
    val nickname: String,
    val coverUrl: String?,
    val description: String?,
    val albumCount: Int,
    val fansCount: Long,
)

/** 账号云端收听历史（官方 App / 网页共用同一份，含云端断点秒数）。 */
data class CloudHistoryItem(
    val track: Track,
    val albumTitle: String,
    val coverUrl: String?,
    /** 上次听到的位置（秒），0 表示从头。 */
    val breakSecond: Int,
    val startedAtMs: Long,
    /** 今天 / 昨天 / 更早 */
    val group: String,
)

data class QrLoginSession(
    val qrId: String,
    /** passport 接口直接返回的 PNG base64（不含 data: 前缀）。 */
    val imageBase64: String,
    val expiresAtMs: Long,
)

/** 专辑评论 / 单集评论统一模型（只读展示）。 */
data class CommentItem(
    val id: Long,
    val author: String,
    val avatarUrl: String?,
    val content: String,
    val createdAtMs: Long,
    val likes: Int,
    val replyCount: Int,
    val region: String? = null,
    val isHighQuality: Boolean = false,
)

data class CommentPage(
    val comments: List<CommentItem>,
    val total: Int,
    val hasMore: Boolean,
)

/** 专辑曲目一页：hasMore 以服务端返回为准（实测每页上限 30 集）。 */
data class AlbumTracksPage(
    val tracks: List<Track>,
    val hasMore: Boolean,
    val pageSize: Int,
)

class ApiException(message: String, val ret: Int? = null, cause: Throwable? = null) : Exception(message, cause)
