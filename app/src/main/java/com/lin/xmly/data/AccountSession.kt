package com.lin.xmly.data

import com.lin.xmly.api.ApiException
import com.lin.xmly.api.CurrentUserResult
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** Only the identity endpoint can invalidate a saved login. Other endpoints may reject a valid user. */
internal suspend fun checkSavedSession(
    verify: suspend () -> CurrentUserResult,
    historyFailure: suspend () -> Throwable?,
): CurrentUserResult {
    val first = verify()
    if (first !is CurrentUserResult.NotLoggedIn) return first
    delay(800)
    val second = verify()
    if (second !is CurrentUserResult.NotLoggedIn) return second
    // A timeout, a forbidden request or an authenticated history response cannot confirm logout.
    return if ((historyFailure() as? ApiException)?.ret == 401) CurrentUserResult.NotLoggedIn
    else CurrentUserResult.Error("账号状态暂时无法确认，请稍后刷新")
}

internal object AccountSession {
    const val ORIGIN = "https://www.ximalaya.com"
    private val tokenUid = Regex("""^(\d+)&.+""")
    private val validName = Regex("""[a-zA-Z0-9_&.-]+""")

    // Never replace a saved token with a deletion, a token for another user or a cookie
    // from an unrelated response. Only called after getCurrentUser verified this uid.
    fun renewed(cookie: String, uid: Long, headers: List<String>): String {
        val fresh = headers.mapNotNull { header ->
            val pair = header.substringBefore(';').trim()
            if (!pair.startsWith("1&_token=")) return@mapNotNull null
            val attributes = header.split(';').drop(1).associate {
                it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim()
            }
            val maxAge = attributes["max-age"]
            if (maxAge != null) {
                if ((maxAge.toLongOrNull() ?: 0) <= 0) return@mapNotNull null
            } else if ("expires" in attributes) {
                val expiry = runCatching {
                    ZonedDateTime.parse(attributes["expires"], DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli()
                }.getOrNull() ?: return@mapNotNull null
                if (expiry <= System.currentTimeMillis()) return@mapNotNull null
            }
            val value = pair.substringAfter('=')
            if (value.any { it !in '!'..'~' } ||
                tokenUid.matchEntire(value)?.groupValues?.get(1)?.toLongOrNull() != uid
            ) null else pair
        }.distinct().singleOrNull() ?: return cookie
        return (cookie.split(';').map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("1&_token=") } + fresh).joinToString("; ")
    }

    /** Host-only, in-memory session for the official album page, never a Domain cookie. */
    fun albumCookies(cookie: String): List<String> = cookie.split(';').mapNotNull {
        val pair = it.trim()
        val name = pair.substringBefore('=')
        val value = pair.substringAfter('=', "")
        if (!validName.matches(name) || value.isEmpty() || value.any { ch -> ch !in '!'..'~' }) {
            return@mapNotNull null
        }
        val flags = if (name.startsWith("1&_") || name.contains("token", true)) "; HttpOnly" else ""
        "$pair; Path=/; Secure$flags"
    }
}
