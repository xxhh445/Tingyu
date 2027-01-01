package com.lin.xmly.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo
import com.lin.xmly.api.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// Android's validation endpoint may be unreachable even when the audio service works.
private fun NetworkCapabilities.canTryPlayback() =
    hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)

private fun ConnectivityManager.online() = getNetworkCapabilities(activeNetwork)?.canTryPlayback() == true

/** Wait only after a real failure. No network monitoring while idle or playing normally. */
private suspend fun ConnectivityManager.awaitConnection(timeoutMs: Long): Boolean {
    val connected = CompletableDeferred<Unit>()
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            if (caps.canTryPlayback()) connected.complete(Unit)
        }
    }
    registerDefaultNetworkCallback(callback)
    return try {
        withTimeoutOrNull(timeoutMs) { connected.await() } != null
    } finally {
        unregisterNetworkCallback(callback)
    }
}

internal suspend fun Context.resolveForPlayback(
    onRetry: (Boolean) -> Unit = {},
    resolve: suspend () -> String,
): String {
    var attempts = 0
    var waitBudget = 120_000L
    while (true) {
        try {
            return resolve()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (!ListeningPolicy.isNetworkFailure(failure) &&
                !ListeningPolicy.temporaryStatus((failure as? ApiException)?.ret)) throw failure
            val backoff = ListeningPolicy.retryDelay(attempts++) ?: throw failure
            val manager = getSystemService(ConnectivityManager::class.java)
            val offline = manager != null && !manager.online()
            onRetry(offline)
            if (offline) {
                val start = android.os.SystemClock.elapsedRealtime()
                if (!manager.awaitConnection(waitBudget)) throw failure
                waitBudget -= android.os.SystemClock.elapsedRealtime() - start
            } else delay(backoff)
        }
    }
}

/** Keep the same MediaItem and play/pause intent while a stream reconnects. */
@UnstableApi
internal class PlaybackLoadPolicy(context: Context) : DefaultLoadErrorHandlingPolicy() {
    private val network = context.getSystemService(ConnectivityManager::class.java)

    override fun getMinimumLoadableRetryCount(dataType: Int) = 13

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorInfo): Long {
        val failure = loadErrorInfo.exception
        val status = (failure as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        val attempt = loadErrorInfo.errorCount - 1
        if (ListeningPolicy.isNetworkFailure(failure) || ListeningPolicy.temporaryStatus(status)) {
            return ListeningPolicy.streamDelay(attempt, network?.online() == false) ?: C.TIME_UNSET
        }
        return if (attempt < 3) super.getRetryDelayMsFor(loadErrorInfo) else C.TIME_UNSET
    }
}
