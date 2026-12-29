package labs.magi.mobilemcp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * OTP extraction for notification forwarding. Mirrors the rules in
 * tools/phone-otp.py: a verification keyword must be present and the
 * 4–8 digit code must be unambiguous (exactly one distinct candidate),
 * otherwise nothing is forwarded.
 */
object OtpExtract {
    private val keyword = Regex(
        "验证码|校验码|动态码|动态密码|一次性密码|otp|one[ -]time|verification code|" +
            "security code|authentication code|login code|passcode",
        RegexOption.IGNORE_CASE,
    )
    private val codePattern = Regex("(?<![0-9A-Za-z])([0-9]{4,8})(?![0-9A-Za-z])")

    fun extract(text: String): String? {
        val keywords = keyword.findAll(text).toList()
        if (keywords.isEmpty()) return null
        // The code must sit next to a keyword (within 12 chars after it, or
        // 12 before it). A long chat notification that merely mentions
        // 验证码 somewhere and contains an unrelated number (phone tail,
        // year) must not forward that number as a code.
        val near = codePattern.findAll(text).filter { m ->
            keywords.any { k ->
                (m.range.first - k.range.last in 1..12) ||
                    (k.range.first - m.range.last in 1..12)
            }
        }.map { it.groupValues[1] }.toSet()
        if (near.size != 1) return null
        // A second distinct number close behind (备用码 etc.) makes it
        // ambiguous even if only the first sits right next to the keyword.
        val others = codePattern.findAll(text).filter { m ->
            m.groupValues[1] !in near && keywords.any { k -> m.range.first - k.range.last in 1..40 }
        }
        return if (others.none()) near.first() else null
    }
}

/**
 * Local mailbox of forwarded OTP notifications, so the owner can see on
 * the phone what was forwarded to the agent, which can read it back like
 * mail (mailbox.list). Persisted in SharedPreferences as a JSON array,
 * newest first, capped at [MAX_ENTRIES] with oldest dropped.
 *
 * Entry fields: id, at (epoch ms), app (label), package, title,
 * summary (notification text, truncated), code, status
 * ("sent" | "pending" | "failed"). Pending entries are re-sent on hub
 * reconnect; ones older than [PENDING_TTL_MS] are marked failed instead
 * of sending a stale code.
 */
object ForwardMailbox {
    const val MAX_ENTRIES = 200
    const val PENDING_TTL_MS = 10 * 60 * 1000L
    private const val PREFS = "mobilemcp_mailbox"
    private const val KEY = "entries"

    @Synchronized
    fun add(ctx: Context, app: String, pkg: String, title: String, summary: String, code: String, at: Long): String {
        val id = "$at-${(0..9999).random()}"
        val entry = JSONObject()
            .put("id", id).put("at", at).put("app", app).put("package", pkg)
            .put("title", title).put("summary", summary.take(500))
            .put("code", code).put("status", "pending")
        val entries = load(ctx)
        val next = JSONArray().put(entry)
        for (i in 0 until entries.length()) {
            if (next.length() >= MAX_ENTRIES) break
            next.put(entries.getJSONObject(i))
        }
        save(ctx, next)
        return id
    }

    @Synchronized
    fun setStatus(ctx: Context, id: String, status: String) {
        val entries = load(ctx)
        for (i in 0 until entries.length()) {
            val e = entries.getJSONObject(i)
            if (e.optString("id") == id) e.put("status", status)
        }
        save(ctx, entries)
    }

    @Synchronized
    fun pending(ctx: Context): List<JSONObject> {
        val entries = load(ctx)
        return (0 until entries.length()).map { entries.getJSONObject(it) }
            .filter { it.optString("status") == "pending" }
    }

    @Synchronized
    fun list(ctx: Context, limit: Int): JSONObject {
        val entries = load(ctx)
        val out = JSONArray()
        for (i in 0 until minOf(entries.length(), limit.coerceIn(1, MAX_ENTRIES))) {
            out.put(entries.getJSONObject(i))
        }
        return JSONObject().put("messages", out).put("total", entries.length())
    }

    @Synchronized
    fun clear(ctx: Context) = save(ctx, JSONArray())

    private fun load(ctx: Context): JSONArray = try {
        JSONArray(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]"))
    } catch (_: Exception) {
        JSONArray()
    }

    private fun save(ctx: Context, entries: JSONArray) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, entries.toString()).apply()
    }
}
