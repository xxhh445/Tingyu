package com.lin.xmly.data

import android.content.Context
import android.content.SharedPreferences

/** 官网、扫码与手动登录共用本机账号存储。 */
class CookieStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("xmly_account", Context.MODE_PRIVATE)

    var cookie: String?
        get() = runCatching { prefs.getString(KEY_COOKIE, null) }
            .getOrNull()?.takeIf { it.isNotBlank() }
        set(value) {
            // 登录态是关键键：commit 同步落盘，进程被杀不丢刚扫的登录。
            prefs.edit().apply {
                if (value.isNullOrBlank()) remove(KEY_COOKIE) else putString(KEY_COOKIE, normalize(value))
            }.commit()
        }

    val isLoggedIn: Boolean get() = cookie != null

    fun uid(): String? {
        val c = cookie ?: return null
        val m = Regex("""1&_token=(\d+)&""").find(c) ?: Regex("""(?:^|;\s*)uid=(\d+)""").find(c)
        return m?.groupValues?.get(1)
    }

    fun clear() {
        prefs.edit().clear().commit()
    }

    companion object {
        private const val KEY_COOKIE = "cookie"

        /**
         * 容忍用户粘贴整段请求头、换行或 `Cookie:` 前缀：
         * - 逐行剥 `Cookie:` 前缀（多行 Cookie 头、每行都带前缀也要剥净，
         *   旧版只在整段里找 token 行，带前缀的行拼进去会污染 Cookie 头）；
         * - 粘贴整段 headers 时只取 Cookie 行 / 含 token 的行，
         *   其余请求头行（Host/Referer 等）不拼进来；
         * - 同名 cookie 去重，后出现的值胜（粘贴了新旧两份时以新为准）；
         * - 值为空的对丢弃，尤其 `1&_token=` 空值不能算登录态。
         */
        fun normalize(raw: String): String {
            val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val cookieLines = mutableListOf<String>()
            val otherLines = mutableListOf<String>()
            for (line in lines) {
                val prefix = Regex("(?i)^cookie:\\s*")
                if (prefix.containsMatchIn(line)) {
                    val stripped = line.replace(prefix, "")
                    if (stripped.isNotEmpty()) cookieLines += stripped
                } else if (line.contains("1&_token=")) {
                    cookieLines += line
                } else {
                    otherLines += line
                }
            }
            // 有明确的 Cookie 行就只用它们；否则退回整段拼接（旧行为）。
            val source = if (cookieLines.isNotEmpty()) cookieLines else otherLines
            val pairs = linkedMapOf<String, String>()
            for (chunk in source.joinToString("; ").split(';')) {
                val pair = chunk.trim()
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val name = pair.substring(0, eq).trim()
                var value = pair.substring(eq + 1).trim()
                if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
                    value = value.substring(1, value.length - 1)
                }
                // 名字里带空格/冒号的是误粘的请求头行，不是 cookie。
                if (name.isEmpty() || name.any { it.isWhitespace() || it == ':' }) continue
                if (value.isEmpty()) continue
                pairs[name] = value
            }
            return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun looksValid(raw: String): Boolean {
            val c = normalize(raw)
            // token 值必须非空（normalize 已丢空值对，这里再明确校验）。
            val token = Regex("""(?:^|;\s*)1&_token=([^;\s]+)""").find(c)
                ?.groupValues?.get(1)
            if (!token.isNullOrBlank() && !token.startsWith("&")) return true
            return Regex("""(?:^|;\s*)uid=\d+""").containsMatchIn(c)
        }
    }
}
