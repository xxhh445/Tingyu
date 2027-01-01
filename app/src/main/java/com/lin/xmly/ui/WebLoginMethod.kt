package com.lin.xmly.ui

import java.net.URI

enum class WebLoginMethod(val label: String, val url: String, val help: String) {
    Sms("手机验证码登录", "https://passport.ximalaya.com/page/m/login",
        "在喜马拉雅页面输入手机号和验证码，登录后点「完成」。"),
    WeChat("微信登录", "https://passport.ximalaya.com/page/web/login",
        "请点「第三方账号登录」中间的微信图标。当前二维码仅供喜马拉雅 App 扫描。"),
    ;

    fun allows(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null ||
            (uri.port != -1 && uri.port != 443)) return false
        return when (uri.host?.lowercase()) {
            "www.ximalaya.com", "passport.ximalaya.com", "m.ximalaya.com" -> true
            "open.weixin.qq.com" -> this == WeChat
            else -> false
        }
    }
}
