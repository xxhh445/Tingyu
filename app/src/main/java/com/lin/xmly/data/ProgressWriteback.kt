package com.lin.xmly.data

import android.content.Context
import com.lin.xmly.api.ApiException
import com.lin.xmly.api.Track
import com.lin.xmly.api.XimalayaApi
import com.lin.xmly.feedback.DiagnosticsLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 播放进度回写官方云端历史（默认开，用户可在设置里关闭）。
 *
 * 播放中每 30 秒入队一次，暂停/seek/切集时立即入队；队列落盘，
 * 异步逐条上报，失败退避重试。成功以服务端返回为准，失败保留
 * 队列并把原因写进 ProgressSyncStore 供设置页展示，不假装同步。
 */
class ProgressWritebackManager(
    context: Context,
    private val apiProvider: () -> XimalayaApi,
    private val settingsStore: SettingsStore,
    private val cookieStore: CookieStore,
) {
    // 界面与后台服务各建一个管理器，必须共用同一队列实例与锁，
    // 否则两边会同时读到同一条待同步并重复上报。
    private val appContext = context.applicationContext
    private val store by lazy { sharedStore(appContext) }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val mutex = sharedMutex
    @Volatile private var lastEnqueueAtMs = 0L
    @Volatile private var lastEnqueuedTrackId = 0L

    fun status(): CloudProgressSyncStatus = store.status()

    /** 播放中周期上报入口：30 秒节流，同集位置没变不重复入队。 */
    fun onProgress(track: Track, albumTitle: String, coverUrl: String?, positionMs: Long) {
        val now = System.currentTimeMillis()
        if (track.id == lastEnqueuedTrackId && now - lastEnqueueAtMs < PROGRESS_INTERVAL_MS) {
            return
        }
        enqueue(track, albumTitle, coverUrl, positionMs, now)
    }

    /** 暂停/seek/切集/播完：立即入队并尝试上报。 */
    fun onFlush(track: Track, albumTitle: String, coverUrl: String?, positionMs: Long) {
        enqueue(track, albumTitle, coverUrl, positionMs, System.currentTimeMillis())
    }

    private fun enqueue(
        track: Track,
        albumTitle: String,
        coverUrl: String?,
        positionMs: Long,
        nowMs: Long,
    ) {
        if (!ProgressSyncStore.shouldEnqueue(
                enabled = settingsStore.cloudProgressWritebackEnabled,
                loggedIn = cookieStore.isLoggedIn,
                trackId = track.id,
                positionMs = positionMs,
            )
        ) return
        if (store.enqueue(track, albumTitle, coverUrl, positionMs, nowMs)) {
            lastEnqueueAtMs = nowMs
            lastEnqueuedTrackId = track.id
            drain()
        }
    }

    /** 打开开关/登录成功/回到前台时调用：清冷却并补报积压。 */
    fun kick(clearCooldown: Boolean = false) {
        if (!settingsStore.cloudProgressWritebackEnabled || !cookieStore.isLoggedIn) return
        if (clearCooldown) store.clearUnsupportedCooldown()
        drain()
    }

    /** 退出登录/换账号/清本机历史时清队列，旧进度不能再上报。 */
    fun clearForAccountChange() {
        store.clear()
        lastEnqueueAtMs = 0L
        lastEnqueuedTrackId = 0L
    }

    private fun drain() {
        scope.launch {
            mutex.withLock {
                while (settingsStore.cloudProgressWritebackEnabled &&
                    cookieStore.isLoggedIn
                ) {
                    val item = store.nextDue() ?: break
                    try {
                        apiProvider().reportCloudProgress(item)
                        store.markSuccess(item)
                        DiagnosticsLog.record("进度回写", "已同步第 ${item.trackId} 集")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val ret = (e as? ApiException)?.ret
                        store.markFailure(
                            item = item,
                            error = e.message ?: "回写失败",
                            unsupported = ret == 404 || ret == 405,
                        )
                        DiagnosticsLog.recordError("进度回写", e.message ?: "回写失败")
                        break
                    }
                }
            }
        }
    }

    private companion object {
        const val PROGRESS_INTERVAL_MS = 30_000L
        private val sharedMutex = Mutex()
        @Volatile private var storeInstance: ProgressSyncStore? = null

        fun sharedStore(context: Context): ProgressSyncStore =
            storeInstance ?: synchronized(this) {
                storeInstance ?: ProgressSyncStore(context.applicationContext)
                    .also { storeInstance = it }
            }
    }
}
