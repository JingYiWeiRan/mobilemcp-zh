package labs.magi.mobilemcp

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import android.view.Display
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Scaled JPEG screenshots through the accessibility screenshot API (no
 * MediaProjection prompt). The encoded image is adaptively capped at
 * [MAX_JPEG_BYTES]: a full 800px quality-70 frame of a busy screen can be
 * several hundred KB, and that single large WebSocket/HTTP response was
 * getting dropped by the tunnel (client saw RemoteDisconnected with no
 * response at all). Quality steps down first, then resolution.
 */
class Screenshots(private val svc: MobileAccessibilityService) {
    fun capture(maxWidth: Int = 800, quality: Int = 70, marks: List<Pair<Int, Rect>> = emptyList()): JSONObject {
        val latch = CountDownLatch(1)
        var shot: AccessibilityService.ScreenshotResult? = null; var errorCode = -1
        svc.takeScreenshot(Display.DEFAULT_DISPLAY, svc.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
            override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) { shot = screenshot; latch.countDown() }
            override fun onFailure(code: Int) { errorCode = code; latch.countDown() }
        })
        if (!latch.await(8, TimeUnit.SECONDS)) fail("SCREENSHOT_FAILED", "Timed out waiting for the system")
        val result = shot ?: fail("SCREENSHOT_FAILED", "System error $errorCode (${describe(errorCode)})")
        val buffer = result.hardwareBuffer
        val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
            ?: run { buffer.close(); fail("SCREENSHOT_FAILED", "Could not wrap buffer") }
        val bitmap = try {
            hw.copy(Bitmap.Config.ARGB_8888, false)
        } finally {
            buffer.close()
            hw.recycle()
        }
        var scaled: Bitmap? = null
        try {
            val w = maxWidth.coerceIn(100, 2000)
            scaled = if (bitmap.width > w) Bitmap.createScaledBitmap(bitmap, w, bitmap.height * w / bitmap.width, true) else bitmap
            if (marks.isNotEmpty()) {
                val marked = drawMarks(scaled, marks, scaled.width.toFloat() / bitmap.width)
                if (scaled !== bitmap) scaled.recycle()
                scaled = marked
            }
            var image = scaled ?: fail("SCREENSHOT_FAILED", "Could not prepare screenshot bitmap")
            var jpeg = compress(image, quality.coerceIn(10, 100))
            // Adaptive cap: lower quality, then shrink, until the payload is
            // small enough to survive the phone -> hub -> tunnel -> client hop.
            var q = quality.coerceIn(10, 100)
            while (jpeg.size > MAX_JPEG_BYTES && q > 25) {
                q -= 15
                jpeg = compress(image, q)
            }
            while (jpeg.size > MAX_JPEG_BYTES && image.width > 240) {
                val smaller = Bitmap.createScaledBitmap(
                    image, image.width * 3 / 4, image.height * 3 / 4, true,
                )
                if (image !== bitmap) image.recycle()
                image = smaller
                scaled = smaller
                jpeg = compress(image, q)
            }
            return JSONObject()
                .put("screenshot", "data:image/jpeg;base64," + Base64.encodeToString(jpeg, Base64.NO_WRAP))
                .put("width", image.width).put("height", image.height)
                .put("scale", image.width.toDouble() / bitmap.width)
                .put("bytes", jpeg.size)
        } finally {
            if (scaled != null && scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    private fun compress(image: Bitmap, quality: Int): ByteArray {
        val out = ByteArrayOutputStream()
        image.compress(Bitmap.CompressFormat.JPEG, quality, out)
        return out.toByteArray()
    }

    /** Set-of-Mark overlay: outline each interactive node and label it with its @ref so a vision model can name targets. */
    private fun drawMarks(src: Bitmap, marks: List<Pair<Int, Rect>>, scale: Float): Bitmap {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, true); val c = Canvas(bmp)
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(220, 255, 64, 64) }
        val fill = Paint().apply { style = Paint.Style.FILL; color = Color.argb(230, 255, 64, 64) }
        val textPaint = Paint().apply { color = Color.WHITE; textSize = (bmp.width / 34f).coerceAtLeast(11f); isAntiAlias = true; typeface = android.graphics.Typeface.DEFAULT_BOLD }
        for ((ref, r) in marks) {
            val l = r.left * scale; val t = r.top * scale; val rr = r.right * scale; val b = r.bottom * scale
            c.drawRect(l, t, rr, b, box)
            val label = "@$ref"; val tw = textPaint.measureText(label); val th = textPaint.textSize
            val lx = l.coerceAtLeast(0f); val ly = (t - th - 2).coerceAtLeast(0f)
            c.drawRoundRect(RectF(lx, ly, lx + tw + 6, ly + th + 2), 3f, 3f, fill)
            c.drawText(label, lx + 3, ly + th - 2, textPaint)
        }
        return bmp
    }

    private fun describe(code: Int) = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "rate limited; wait a moment"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "secure window; this app blocks capture"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> "no accessibility access"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "invalid display"
        else -> "unknown"
    }
}

// 60KB JPEG -> ~80KB base64 in the MCP JSON response. At the old 180KB cap
// the ~123KB response through the ngrok tunnel arrived truncated
// (IncompleteRead, last ~10KB missing); keep the whole response well under
// that. Quality/resolution step down adaptively to fit.
private const val MAX_JPEG_BYTES = 60_000
