package com.lin.xmly.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebLoginMethodTest {
    @Test fun allowsXimalayaEntryAndReturnPages() {
        for (method in WebLoginMethod.entries) {
            assertTrue(method.allows(method.url))
            assertTrue(method.allows("https://www.ximalaya.com/"))
            assertTrue(method.allows("https://passport.ximalaya.com:443/page/web/login?next=%2F"))
        }
    }

    @Test fun weChatOnlyForTheWeChatFlow() {
        val url = "https://open.weixin.qq.com/connect/qrconnect"
        assertTrue(WebLoginMethod.WeChat.allows(url))
        assertFalse(WebLoginMethod.Sms.allows(url))
    }

    @Test fun rejectsExternalAndMalformedNavigation() {
        for (url in listOf(
            "http://www.ximalaya.com/", "https://passport.ximalaya.com.example.org/",
            "https://www.ximalaya.com@other.example/", "https://other.example@www.ximalaya.com/",
            "https://www.ximalaya.com:8080/", "//www.ximalaya.com/", "javascript:void(0)",
            "file:///android_asset/index.html", "intent://anything", "https://open.weixin.qq.com.fake/",
            "https://www.ximalaya.com\\@example.org", "https://www.ximalaya.com%2eexample.org/",
        )) {
            for (method in WebLoginMethod.entries) assertFalse(url, method.allows(url))
        }
    }
}
