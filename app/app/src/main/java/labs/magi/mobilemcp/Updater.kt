package labs.magi.mobilemcp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * In-app self-update: the phone checks its own hub for a newer build, downloads
 * the APK from the hub, verifies its SHA-256 against the hub metadata, then
 * hands it to the system installer (which still asks the user to confirm).
 * No silent install, no third-party update server: the hub the user already
 * configured is the only update source.
 */
object Updater {
    data class Meta(val versionCode: Int, val versionName: String, val sha256: String, val notes: String)

    /** wss://host[/device] -> https://host ; ws:// -> http:// ; https/http pass through. Null when unusable. */
    fun baseUrl(raw: String): String? {
        var u = raw.trim(); if (u.isEmpty()) return null
        u = u.replaceFirst(Regex("^wss://", RegexOption.IGNORE_CASE), "https://")
            .replaceFirst(Regex("^ws://", RegexOption.IGNORE_CASE), "http://")
        if (!u.startsWith("https://") && !u.startsWith("http://")) u = "https://$u"
        val schemeEnd = u.indexOf("://") + 3
        val pathStart = u.indexOf('/', schemeEnd)
        val origin = if (pathStart < 0) u else u.substring(0, pathStart)
        return origin.takeIf { it.length > schemeEnd }
    }

    fun isNewer(meta: Meta, currentVersionCode: Int): Boolean = meta.versionCode > currentVersionCode

    fun parseMeta(json: String): Meta {
        val o = JSONObject(json)
        return Meta(o.getInt("versionCode"), o.getString("versionName"), o.getString("sha256").lowercase(), o.optString("notes", ""))
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000; readTimeout = 60_000
            setRequestProperty("ngrok-skip-browser-warning", "1")
        }

    private fun tokenQuery(token: String) = "?token=" + URLEncoder.encode(token, "UTF-8")

    /** Blocking; call off the main thread. Throws with a Chinese, user-facing message. */
    fun fetchMeta(base: String, token: String): Meta {
        val conn = open("$base/app-version.json${tokenQuery(token)}")
        try {
            when (conn.responseCode) {
                200 -> return parseMeta(conn.inputStream.bufferedReader().readText())
                401 -> throw Exception("令牌不对，Hub 拒绝了更新检查。请确认设备令牌填对了。")
                404 -> throw Exception("Hub 上还没有配置更新包，暂时无法检查更新。")
                else -> throw Exception("检查更新失败（HTTP ${conn.responseCode}）")
            }
        } catch (e: Exception) {
            if (e.message?.contains("Hub") == true || e.message?.contains("检查更新") == true) throw e
            throw Exception("连不上 Hub，检查更新失败：${e.message ?: e.javaClass.simpleName}")
        } finally { conn.disconnect() }
    }

    fun apkFile(ctx: Context, meta: Meta): File =
        File(File(ctx.cacheDir, "updates").apply { mkdirs() }, "mobilemcp-${meta.versionName}.apk")

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Blocking download + hash verification; call off the main thread.
     * Reuses an already-downloaded file when its hash already matches.
     */
    fun download(ctx: Context, base: String, token: String, meta: Meta, onProgress: (Int) -> Unit): File {
        val file = apkFile(ctx, meta)
        if (file.exists() && sha256(file) == meta.sha256) { onProgress(100); return file }
        val conn = open("$base/app.apk${tokenQuery(token)}")
        try {
            if (conn.responseCode != 200) throw Exception("下载更新失败（HTTP ${conn.responseCode}）")
            val total = conn.contentLengthLong
            val tmp = File(file.parentFile, file.name + ".part")
            conn.inputStream.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024); var done = 0L; var lastPct = -1
                    while (true) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) { val pct = (done * 100 / total).toInt(); if (pct != lastPct) { lastPct = pct; onProgress(pct) } }
                    }
                }
            }
            if (sha256(tmp) != meta.sha256) { tmp.delete(); throw Exception("下载的文件校验不通过（SHA256 不一致），已丢弃，请重试。") }
            tmp.renameTo(file)
            onProgress(100)
            return file
        } catch (e: Exception) {
            if (e.message?.startsWith("下载") == true) throw e
            throw Exception("下载更新失败：${e.message ?: e.javaClass.simpleName}")
        } finally { conn.disconnect() }
    }

    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    fun installPermissionIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))

    fun installIntent(ctx: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}
