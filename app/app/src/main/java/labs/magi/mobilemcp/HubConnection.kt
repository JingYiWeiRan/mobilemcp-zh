package labs.magi.mobilemcp

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * Outbound WebSocket to the hub. Requests `{id, action, params}` are executed one at a time on a worker
 * thread (one screen, one finger) and answered with `{id, result|error}`. Reconnects with backoff while enabled.
 */
class HubConnection(private val ctx: Context, private val dispatcher: Dispatcher) {
    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "mobilemcp-actions") }
    private val readExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "mobilemcp-background-reads") }
    private val main = Handler(Looper.getMainLooper())
    private val reconnectRunnable = Runnable { open() }
    private val handshakeTimeoutRunnable = Runnable {
        val socket = ws
        if (enabled && socket != null && !connected) {
            ws = null
            socket.cancel()
            scheduleReconnect("Hello timeout")
        }
    }

    @Volatile private var ws: WebSocket? = null
    @Volatile var enabled = false; private set
    @Volatile var connected = false; private set
    private var attempt = 0

    @Volatile private var currentUrl: String? = null

    /** Idempotent: an established connection to the same URL is kept; a changed URL or a dead socket reconnects. */
    fun connect() {
        val url = normalize(Prefs.hubUrl(ctx))
        if (enabled && connected && url == currentUrl) { Status.log("已连接"); StatusNotification.refresh(ctx); return }
        enabled = true; attempt = 0; main.removeCallbacks(reconnectRunnable); open()
    }

    /**
     * Report an owner event (takeover_on/takeover_off) to the hub so the
     * agent learns about it without the owner saying so in chat. Returns
     * false when not connected; the caller queues it for the next connect.
     */
    fun sendEvent(event: String, at: Long = System.currentTimeMillis()): Boolean {
        val socket = ws ?: return false
        if (!connected) return false
        return try {
            socket.send(JSONObject().put("type", "event").put("event", event).put("at", at).toString())
        } catch (_: Exception) { false }
    }

    /** Report a forwarded OTP notification (owner asked: 有验证码的通知就发给你). */
    fun sendOtpEvent(app: String, title: String, code: String, at: Long): Boolean {
        val socket = ws ?: return false
        if (!connected) return false
        return try {
            socket.send(
                JSONObject().put("type", "event").put("event", "otp_notification")
                    .put("app", app).put("title", title).put("code", code).put("at", at)
                    .toString(),
            )
        } catch (_: Exception) { false }
    }

    /** Re-send mailbox entries queued while disconnected; stale ones fail instead. */
    fun flushMailbox() {
        val now = System.currentTimeMillis()
        for (e in ForwardMailbox.pending(ctx)) {
            val at = e.optLong("at")
            val id = e.optString("id")
            if (now - at > ForwardMailbox.PENDING_TTL_MS) {
                ForwardMailbox.setStatus(ctx, id, "failed")
            } else if (sendOtpEvent(e.optString("app"), e.optString("title"), e.optString("code"), at)) {
                ForwardMailbox.setStatus(ctx, id, "sent")
            }
        }
    }

    fun disconnect() {
        enabled = false; main.removeCallbacks(reconnectRunnable); main.removeCallbacks(handshakeTimeoutRunnable)
        ws?.close(1000, "disconnect"); ws = null; connected = false
        Status.set("Disconnected"); StatusNotification.refresh(ctx)
    }

    fun shutdown() {
        disconnect()
        executor.shutdownNow()
        readExecutor.shutdownNow()
    }

    private fun open() {
        if (!enabled) return
        val url = normalize(Prefs.hubUrl(ctx)) ?: run { Status.set("请先填 Hub 地址"); enabled = false; StatusNotification.refresh(ctx); return }
        connected = false
        main.removeCallbacks(handshakeTimeoutRunnable)
        ws?.cancel(); currentUrl = url
        Status.set("正在连接 $url")
        ws = client.newWebSocket(Request.Builder().url(url).build(), listener)
    }

    /** Accepts http(s)/ws(s) origins with or without the /device path, as livemcp's popup does. */
    private fun normalize(raw: String): String? {
        var u = raw.trim(); if (u.isEmpty()) return null
        u = u.replaceFirst(Regex("^https://", RegexOption.IGNORE_CASE), "wss://").replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "ws://")
        if (!u.startsWith("ws://") && !u.startsWith("wss://")) u = "ws://$u"
        val schemeEnd = u.indexOf("://") + 3
        val pathStart = u.indexOf('/', schemeEnd)
        if (pathStart < 0) return "$u/device"
        if (u.substring(pathStart) == "/") return "${u.substring(0, pathStart)}/device"
        return u
    }

    private fun scheduleReconnect(reason: String) {
        connected = false; StatusNotification.refresh(ctx)
        if (!enabled) return
        val delay = min(30_000L, 1000L * (1 shl min(attempt, 5))); attempt++
        Status.set("$reason; retrying in ${delay / 1000}s")
        main.removeCallbacks(reconnectRunnable); main.postDelayed(reconnectRunnable, delay)
    }

    /**
     * Send a response, splitting large payloads (screenshots) into 48KB
     * chunks the hub reassembles. One several-hundred-KB WebSocket frame
     * through the tunnel was being dropped, which surfaced to the agent as
     * a disconnected HTTP request with no response. Small responses keep
     * the original single-frame format, so old hubs still work for them.
     */
    private fun sendResponse(webSocket: WebSocket, id: String, payload: String) {
        if (payload.length <= CHUNK_CHARS) {
            if (!webSocket.send(payload)) Status.log("响应发送失败（连接已断）")
            return
        }
        val total = (payload.length + CHUNK_CHARS - 1) / CHUNK_CHARS
        for (index in 0 until total) {
            val chunk = JSONObject()
                .put("type", "response_chunk")
                .put("id", id)
                .put("index", index)
                .put("total", total)
                .put("data", payload.substring(index * CHUNK_CHARS, minOf(payload.length, (index + 1) * CHUNK_CHARS)))
            if (!webSocket.send(chunk.toString())) {
                Status.log("分片响应发送失败（连接已断）")
                return
            }
        }
    }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (ws !== webSocket || !enabled) { webSocket.cancel(); return }
            val hello = JSONObject()
                .put("type", "hello")
                .put("deviceId", Prefs.deviceId(ctx))
                .put("name", Prefs.displayName(ctx))
                .put("model", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            Prefs.token(ctx).takeIf { it.isNotEmpty() }?.let { hello.put("token", it) }
            webSocket.send(hello.toString())
            main.removeCallbacks(handshakeTimeoutRunnable)
            main.postDelayed(handshakeTimeoutRunnable, HELLO_ACK_TIMEOUT_MS)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (ws !== webSocket) return
            val msg = try { JSONObject(text) } catch (_: Exception) { return }
            when (msg.optString("type")) {
                "hello_ack" -> {
                    main.removeCallbacks(handshakeTimeoutRunnable)
                    attempt = 0; connected = true; Status.set("已连接，设备名 ${Prefs.displayName(ctx)}"); StatusNotification.refresh(ctx)
                    // Flush a takeover event queued while disconnected.
                    val pending = Prefs.pendingTakeoverEvent(ctx)
                    if (pending.isNotEmpty() && sendEvent(pending)) Prefs.setPendingTakeoverEvent(ctx, "")
                    flushMailbox()
                    return
                }
                "pong" -> return
            }
            val id = msg.optString("id", ""); val action = msg.optString("action", "")
            if (id.isEmpty() || action.isEmpty()) return
            val params = msg.optJSONObject("params") ?: JSONObject()
            val worker = if (action in ExecutionPolicy.readActions || (action == "device.info" && Prefs.backgroundOnly(ctx))) readExecutor else executor
            worker.execute {
                val started = System.currentTimeMillis()
                val response = JSONObject().put("id", id)
                val keepCpuAwake = ExecutionPolicy.needsCpuAwake(action, Prefs.backgroundOnly(ctx))
                val wake = if (keepCpuAwake) {
                    ctx.getSystemService(android.os.PowerManager::class.java)
                        .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "mobilemcp:active-command")
                } else null
                try {
                    wake?.acquire(65_000L)
                    response.put("result", dispatcher.handle(action, params))
                } catch (e: Throwable) {
                    response.put("error", e.message ?: e.toString())
                } finally {
                    if (wake?.isHeld == true) wake.release()
                }
                Status.log("$action ${System.currentTimeMillis() - started}ms${if (response.has("error")) " ✗ " + response.optString("error").take(80) else ""}")
                sendResponse(webSocket, id, response.toString())
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null) }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (ws !== webSocket) return
            main.removeCallbacks(handshakeTimeoutRunnable)
            // 1008 = the hub rejected our hello (bad token); retrying cannot fix that.
            if (code == 1008) { enabled = false; connected = false; Status.set("被 hub 拒绝：$reason。检查令牌后重新连接。"); StatusNotification.refresh(ctx); return }
            scheduleReconnect("Closed ($code ${reason.ifEmpty { "no reason" }})")
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (ws === webSocket) {
                main.removeCallbacks(handshakeTimeoutRunnable)
                scheduleReconnect("连接失败：${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val HELLO_ACK_TIMEOUT_MS = 10_000L
        private const val CHUNK_CHARS = 48_000
    }
}
