package com.lin.xmly.data

import com.lin.xmly.api.CurrentUserResult
import com.lin.xmly.api.ApiException
import com.lin.xmly.api.UserProfile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AccountSessionTest {
    private val ok = CurrentUserResult.LoggedIn(UserProfile(42, "guest", null, false, 0))
    private val rejected = CurrentUserResult.NotLoggedIn
    private val cookie = "1&_token=42&old; uid=42; device=sample"

    @Test fun validProfileWinsEvenIfHistoryRejected() = runBlocking {
        var calls = 0
        assertEquals(ok, checkSavedSession({ calls++; ok }, { error("must not decide login") }))
        assertEquals(1, calls)
    }

    @Test fun transientFailureRetainsSession() = runBlocking {
        val error = CurrentUserResult.Error("timeout")
        assertEquals(error, checkSavedSession({ error }, { null }))
    }

    @Test fun firstRejectionThenSuccessKeepsUser() = runBlocking {
        var calls = 0
        assertEquals(ok, checkSavedSession({ if (++calls == 1) rejected else ok }, { ApiException("denied", 401) }))
        assertEquals(2, calls)
    }

    @Test fun conflictingHistoryCannotLogOut() = runBlocking {
        assertTrue(checkSavedSession({ rejected }, { null }) is CurrentUserResult.Error)
    }

    @Test fun networkErrorAndPermissionFailureDoNotConfirmLogout() = runBlocking {
        for (failure in listOf(ApiException("forbidden", 403), java.io.IOException("timeout"))) {
            assertTrue(checkSavedSession({ rejected }, { failure }) is CurrentUserResult.Error)
        }
    }

    @Test fun repeatedRejectionExpiresLogin() = runBlocking {
        var calls = 0
        assertSame(rejected, checkSavedSession({ calls++; rejected }, { ApiException("denied", 401) }))
        assertEquals(2, calls)
    }

    @Test fun refreshPreservesOtherCookiesAndDropsAttributes() {
        val result = AccountSession.renewed(cookie, 42, listOf(
            "1&_token=42&new==; Secure; Path=/; HttpOnly", "tracker=other",
        ))
        assertEquals("uid=42; device=sample; 1&_token=42&new==", result)
    }

    @Test fun ignoreDeletionConflictAndOtherAccount() {
        for (header in listOf("1&_token=", "1&_token=99&new", "1&_token=42&old; Max-Age=0",
            "1&_token=42&expired; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
            "1&_token=42&foo\nbar", "unrelated=x", "1&_token=42&")) {
            assertEquals(cookie, AccountSession.renewed(cookie, 42, listOf(header)))
        }
        assertEquals(cookie, AccountSession.renewed(cookie, 42,
            listOf("1&_token=42&a", "1&_token=42&b")))
    }

    @Test fun webViewCookiesAreHostOnlyAndSessionOnly() {
        assertEquals(listOf("1&_token=42&old; Path=/; Secure; HttpOnly",
            "uid=42; Path=/; Secure", "device=sample; Path=/; Secure"),
            AccountSession.albumCookies("$cookie; bad name=foo; broken=line\nfeed"))
    }
}
