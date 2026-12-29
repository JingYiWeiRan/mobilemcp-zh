package labs.magi.mobilemcp

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var hubUrl: EditText
    private lateinit var deviceName: EditText
    private lateinit var token: EditText
    private lateinit var autoConnect: CheckBox
    private lateinit var connect: Button
    private val refresh: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        status = findViewById(R.id.status); log = findViewById(R.id.log)
        hubUrl = findViewById(R.id.hubUrl); deviceName = findViewById(R.id.deviceName); token = findViewById(R.id.token)
        autoConnect = findViewById(R.id.autoConnect); connect = findViewById(R.id.connect)

        hubUrl.setText(Prefs.hubUrl(this).ifEmpty { BuildConfig.DEFAULT_HUB_URL }); deviceName.setText(Prefs.name(this)); token.setText(Prefs.token(this)); autoConnect.isChecked = Prefs.autoConnect(this)
        findViewById<CheckBox>(R.id.commandsAllowed).apply {
            isChecked = Prefs.commandsAllowed(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setCommandsAllowed(this@MainActivity, checked)
                if (!checked) PrivilegedCommands.disconnect(this@MainActivity)
            }
        }
        findViewById<Button>(R.id.shizukuPermission).setOnClickListener {
            try {
                if (!rikka.shizuku.Shizuku.pingBinder()) Toast.makeText(this, "Start Shizuku first using its Wireless debugging setup", Toast.LENGTH_LONG).show()
                else rikka.shizuku.Shizuku.requestPermission(701)
            } catch (_: Exception) { Toast.makeText(this, "Shizuku 不可用", Toast.LENGTH_LONG).show() }
        }
        findViewById<CheckBox>(R.id.otpAllowed).apply {
            isChecked = Prefs.otpAllowed(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setOtpAllowed(this@MainActivity, checked) }
        }
        findViewById<CheckBox>(R.id.otpForward).apply {
            isChecked = Prefs.otpForward(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setOtpForward(this@MainActivity, checked) }
        }
        findViewById<Button>(R.id.mailClear).setOnClickListener {
            ForwardMailbox.clear(this); renderMailbox()
            Toast.makeText(this, "信箱已清空", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.mailBack).setOnClickListener { showPage(3) }
        setupIslandCalibration()
        findViewById<CheckBox>(R.id.backgroundOnly).apply {
            isChecked = Prefs.backgroundOnly(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setBackgroundOnly(this@MainActivity, checked) }
        }
        findViewById<Button>(R.id.appInfo).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }

        findViewById<Button>(R.id.enableService).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        connect.setOnClickListener {
            save()
            val t = token.text.toString().trim()
            if (t.isNotEmpty() && t.length < 32) { Toast.makeText(this, "令牌不完整（只有 ${t.length} 位，应为 32 位以上），请重新粘贴。", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            if (hubUrl.text.toString().contains(t) || (t.isNotEmpty() && deviceName.text.toString().contains(t))) { Toast.makeText(this, "令牌粘错框了。", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            val svc = MobileAccessibilityService.instance
            if (svc == null) { Toast.makeText(this, "请先开启 MobileMCP 无障碍服务", Toast.LENGTH_LONG).show(); return@setOnClickListener }
            if (svc.hub.enabled) svc.hub.disconnect() else svc.hub.connect()
            render()
        }
        findViewById<Button>(R.id.notificationAccess).setOnClickListener {
            when (MobileNotificationListener.state(this)) {
                MobileNotificationListener.AccessState.GRANTED_UNBOUND -> {
                    MobileNotificationListener.ensureBound(this)
        StatusNotification.refresh(this)
                    Toast.makeText(this, "已请求系统重绑通知监听，几秒后看状态；仍未连接请在设置里关掉再打开 MobileMCP 的通知使用权", Toast.LENGTH_LONG).show()
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
                else -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        findViewById<Button>(R.id.writeSettings).setOnClickListener { startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) }
        findViewById<Button>(R.id.battery).setOnClickListener {
            val pm = getSystemService(PowerManager::class.java)
            if (pm.isIgnoringBatteryOptimizations(packageName)) { Toast.makeText(this, "已经允许了", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        findViewById<Button>(R.id.notificationPermission).setOnClickListener {
            if (notificationPermitted()) Toast.makeText(this, "通知权限已允许", Toast.LENGTH_SHORT).show()
            else if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 702)
        }
        findViewById<Button>(R.id.takeover).setOnClickListener {
            val on = TakeoverController.toggle(this)
            Toast.makeText(this, if (on) "已接管，Muse 已停手" else "已交还 Muse", Toast.LENGTH_SHORT).show()
            render()
        }
        findViewById<Button>(R.id.addTile).setOnClickListener { requestAddTile() }
        findViewById<TextView>(R.id.version).text = "当前版本：${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）"
        findViewById<TextView>(R.id.versionTop).text = "v${BuildConfig.VERSION_NAME}"
        findViewById<Button>(R.id.checkUpdate).setOnClickListener { checkUpdate() }
        setupNav()
        applyDebugIntent(intent)
    }

    // Bottom navigation: four pages kept alive in one FrameLayout, switched by
    // visibility so each page keeps its scroll/input state. Selected = orange.
    private var currentPage = 0
    private fun setupNav() {
        val navs = listOf(R.id.navHome, R.id.navPerm, R.id.navConn, R.id.navMail, R.id.navLog)
        navs.forEachIndexed { i, id -> findViewById<android.view.View>(id).setOnClickListener { showPage(i) } }
        showPage(0)
    }
    private fun showPage(index: Int) {
        currentPage = index
        findViewById<android.view.View>(R.id.headerBar).visibility = android.view.View.VISIBLE
        findViewById<android.view.View>(R.id.bottomNav).visibility = android.view.View.VISIBLE
        findViewById<android.view.View>(R.id.pageMailDetail).visibility = android.view.View.GONE
        val pages = listOf(R.id.pageHome, R.id.pagePerm, R.id.pageConn, R.id.pageMail, R.id.pageLog)
        val icons = listOf(R.id.navHomeIcon, R.id.navPermIcon, R.id.navConnIcon, R.id.navMailIcon, R.id.navLogIcon)
        val labels = listOf(R.id.navHomeLabel, R.id.navPermLabel, R.id.navConnLabel, R.id.navMailLabel, R.id.navLogLabel)
        val selected = android.graphics.Color.rgb(0xFF, 0x7A, 0x45)
        val normal = android.graphics.Color.rgb(0x8E, 0x9A, 0xAF)
        pages.forEachIndexed { i, id ->
            findViewById<android.view.View>(id).visibility =
                if (i == index) android.view.View.VISIBLE else android.view.View.GONE
        }
        icons.forEachIndexed { i, id ->
            findViewById<android.widget.ImageView>(id).setColorFilter(if (i == index) selected else normal)
        }
        labels.forEachIndexed { i, id ->
            findViewById<TextView>(id).setTextColor(if (i == index) selected else normal)
        }
        if (index == 3) renderMailbox()
    }
    /** Render the forwarded-OTP mailbox (newest first); tap an entry for details. */
    private fun renderMailbox() {
        val list = findViewById<android.widget.LinearLayout>(R.id.mailList) ?: return
        list.removeAllViews()
        val messages = ForwardMailbox.list(this, ForwardMailbox.MAX_ENTRIES)
            .getJSONArray("messages")
        if (messages.length() == 0) {
            list.addView(TextView(this).apply {
                text = "📭\n\n暂无转发记录\n有验证码的通知到达后会自动转发给 Muse，\n并出现在这里。"
                setTextColor(android.graphics.Color.rgb(0x9A, 0xA3, 0xB2)); textSize = 14.5f
                setLineSpacing(0f, 1.3f)
                gravity = android.view.Gravity.CENTER
                setPadding(dp(24), dp(48), dp(24), dp(48))
            })
            return
        }
        for (i in 0 until messages.length()) {
            list.addView(mailRow(messages.getJSONObject(i)))
            if (i < messages.length() - 1) list.addView(android.view.View(this).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1,
                ).apply { marginStart = dp(88) }
                setBackgroundColor(android.graphics.Color.rgb(0x23, 0x26, 0x2E))
            })
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** SMS-app style row: grey round avatar, bold black sender, time, two-line grey preview. */
    private fun mailRow(m: org.json.JSONObject): android.view.View {
        val sender = m.optString("title").ifBlank { m.optString("app") }.ifBlank { "验证码" }
        val avatar = TextView(this).apply {
            text = "•••"
            setTextColor(android.graphics.Color.rgb(0xC7, 0xCE, 0xDA)); textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(android.graphics.Color.rgb(0x2A, 0x2E, 0x37))
            }
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(52), dp(52))
        }
        val at = java.util.Date(m.optLong("at"))
        val sameDay = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
            .format(at) == java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
            .format(java.util.Date())
        val timeText = java.text.SimpleDateFormat(
            if (sameDay) "HH:mm" else "MM-dd", java.util.Locale.CHINA,
        ).format(at)
        val topLine = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = sender; setTextColor(android.graphics.Color.rgb(0xF2, 0xF4, 0xF8))
                textSize = 17.5f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
                )
            })
            addView(android.widget.LinearLayout(this@MainActivity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.END
                addView(TextView(this@MainActivity).apply {
                    text = timeText
                    setTextColor(android.graphics.Color.rgb(0x9A, 0xA3, 0xB2)); textSize = 13.5f
                })
                val (statusText, statusColor) = when (m.optString("status")) {
                    "sent" -> "已转发" to android.graphics.Color.rgb(0x30, 0xD1, 0x58)
                    "pending" -> "待转发" to android.graphics.Color.rgb(0xFF, 0x9F, 0x0A)
                    else -> "转发失败" to android.graphics.Color.rgb(0xFF, 0x45, 0x3A)
                }
                addView(TextView(this@MainActivity).apply {
                    text = "● $statusText"
                    setTextColor(statusColor); textSize = 11.5f
                })
            })
        }
        val preview = TextView(this).apply {
            text = m.optString("summary").ifBlank { "验证码 ${m.optString("code")}" }
            setTextColor(android.graphics.Color.rgb(0x9A, 0xA3, 0xB2)); textSize = 14.5f
            maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.18f)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(3) }
        }
        val texts = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            layoutParams = android.widget.LinearLayout.LayoutParams(
                0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            ).apply { marginStart = dp(16) }
            addView(topLine); addView(preview)
        }
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
            isClickable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            addView(avatar); addView(texts)
            setOnClickListener { showMailDetail(m, sender) }
        }
    }

    /** Full-screen verification-message detail, like the SMS app's code card. */
    private fun showMailDetail(m: org.json.JSONObject, sender: String) {
        val status = when (m.optString("status")) {
            "sent" -> "已转发给 Muse"
            "pending" -> "待转发"
            else -> "转发失败"
        }
        val at = java.util.Date(m.optLong("at"))
        val sameDay = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
            .format(at) == java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
            .format(java.util.Date())
        val timeText = java.text.SimpleDateFormat(
            if (sameDay) "HH:mm" else "MM-dd HH:mm", java.util.Locale.CHINA,
        ).format(at)
        findViewById<TextView>(R.id.mailDetailSender).text = sender
        findViewById<TextView>(R.id.mailDetailSource).text =
            listOf(m.optString("app"), m.optString("package"), status)
                .filter { it.isNotBlank() }.distinct().joinToString(" · ")
        findViewById<TextView>(R.id.mailDetailTime).text = "短信\n$timeText"
        findViewById<TextView>(R.id.mailDetailCode).text = m.optString("code")
        val summary = m.optString("summary").ifBlank { "验证码 ${m.optString("code")}" }
        val code = m.optString("code")
        val highlighted = android.text.SpannableString(summary)
        if (code.isNotEmpty()) {
            var from = 0
            while (true) {
                val idx = summary.indexOf(code, from)
                if (idx < 0) break
                highlighted.setSpan(
                    android.text.style.ForegroundColorSpan(
                        android.graphics.Color.rgb(0xE9, 0x4B, 0x78),
                    ),
                    idx, idx + code.length,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                from = idx + code.length
            }
        }
        findViewById<TextView>(R.id.mailDetailSummary).text = highlighted
        findViewById<TextView>(R.id.mailRawSummary).text = highlighted
        val copyCode = {
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm.setPrimaryClip(android.content.ClipData.newPlainText("验证码", code))
            Toast.makeText(this, "验证码已复制", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.mailCopy).setOnClickListener { copyCode() }
        findViewById<Button>(R.id.mailCopyRaw).setOnClickListener { copyCode() }
        // 显示原文 / 显示卡片 toggle, like the SMS app; always opens on the card.
        val card = findViewById<android.view.View>(R.id.mailCard)
        val raw = findViewById<android.view.View>(R.id.mailRaw)
        val toggle = findViewById<TextView>(R.id.mailToggle)
        card.visibility = android.view.View.VISIBLE
        raw.visibility = android.view.View.GONE
        toggle.text = "显示原文"
        toggle.setOnClickListener {
            val showRaw = raw.visibility != android.view.View.VISIBLE
            raw.visibility = if (showRaw) android.view.View.VISIBLE else android.view.View.GONE
            card.visibility = if (showRaw) android.view.View.GONE else android.view.View.VISIBLE
            toggle.text = if (showRaw) "显示卡片" else "显示原文"
        }
        // Detail takes the whole screen like the SMS app: no app header/nav.
        findViewById<android.view.View>(R.id.headerBar).visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.bottomNav).visibility = android.view.View.GONE
        listOf(R.id.pageHome, R.id.pagePerm, R.id.pageConn, R.id.pageMail, R.id.pageLog)
            .forEach { findViewById<android.view.View>(it).visibility = android.view.View.GONE }
        findViewById<android.view.View>(R.id.pageMailDetail).visibility = android.view.View.VISIBLE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (findViewById<android.view.View>(R.id.pageMailDetail).visibility ==
            android.view.View.VISIBLE
        ) {
            showPage(3)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    /** Fake-island position calibration: 2dp steps, persisted, with live preview. */
    private fun setupIslandCalibration() {
        fun renderOffset() {
            findViewById<TextView>(R.id.islandOffset).text =
                "偏移：左右 ${Prefs.islandOffsetX(this)}dp · 上下 ${Prefs.islandOffsetY(this)}dp"
        }
        fun preview() {
            val svc = MobileAccessibilityService.instance
            if (svc == null) {
                Toast.makeText(this, "请先开启 MobileMCP 无障碍服务", Toast.LENGTH_SHORT).show()
            } else {
                svc.indicator.previewIsland()
            }
        }
        fun autoHeightDp(): Int {
            val id = resources.getIdentifier("status_bar_height", "dimen", "android")
            val px = if (id > 0) resources.getDimensionPixelSize(id) else dp(28)
            return IslandPosition.defaultHeightDp((px / resources.displayMetrics.density).toInt())
        }
        fun renderHeight() {
            val h = Prefs.islandHeightDp(this)
            findViewById<TextView>(R.id.islandHeight).text =
                if (h == 0) "仿岛高度：自动（约 ${autoHeightDp()}dp）" else "仿岛高度：${h}dp"
        }
        fun stepHeight(delta: Int) {
            val current = Prefs.islandHeightDp(this).let { if (it == 0) autoHeightDp() else it }
            Prefs.setIslandHeightDp(this, current + delta)
            renderHeight()
            preview()
        }
        findViewById<Button>(R.id.islandHeightMinus).setOnClickListener { stepHeight(-1) }
        findViewById<Button>(R.id.islandHeightPlus).setOnClickListener { stepHeight(1) }
        findViewById<Button>(R.id.islandHeightAuto).setOnClickListener {
            Prefs.setIslandHeightDp(this, 0)
            renderHeight()
            preview()
        }
        renderHeight()
        fun nudge(dx: Int, dy: Int) {
            Prefs.setIslandOffset(
                this,
                Prefs.islandOffsetX(this) + dx,
                Prefs.islandOffsetY(this) + dy,
            )
            renderOffset()
            preview()
        }
        findViewById<Button>(R.id.islandLeft).setOnClickListener { nudge(-2, 0) }
        findViewById<Button>(R.id.islandRight).setOnClickListener { nudge(2, 0) }
        findViewById<Button>(R.id.islandUp).setOnClickListener { nudge(0, -2) }
        findViewById<Button>(R.id.islandDown).setOnClickListener { nudge(0, 2) }
        findViewById<Button>(R.id.islandPreview).setOnClickListener { preview() }
        findViewById<Button>(R.id.islandReset).setOnClickListener {
            Prefs.setIslandOffset(this, 0, IslandPosition.DEFAULT_OFFSET_Y_DP)
            renderOffset()
            preview()
        }
        renderOffset()
    }

    private fun setDot(id: Int, color: Int) {
        (findViewById<android.view.View>(id).background as? android.graphics.drawable.GradientDrawable)
            ?.setColor(color)
    }

    /** Ask the system to add the "Muse 控制" QS tile (Android 13+); older versions edit tiles manually. */
    private fun requestAddTile() {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "下拉快捷面板 → 编辑 → 把「Muse 控制」拖出来", Toast.LENGTH_LONG).show()
            return
        }
        val sbm = getSystemService(android.app.StatusBarManager::class.java)
        sbm.requestAddTileService(
            android.content.ComponentName(this, ControlTileService::class.java),
            "Muse 控制",
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat_muse),
            { it.run() },
        ) { result ->
            runOnUiThread {
                Toast.makeText(
                    this,
                    when (result) {
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "磁贴已添加，下拉快捷面板就能接管/交还"
                        android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "磁贴已经在快捷面板里了"
                        else -> "未添加，可下拉快捷面板 → 编辑 → 手动添加「Muse 控制」"
                    },
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun notificationPermitted(): Boolean =
        android.os.Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun updateStatus(text: String) { runOnUiThread { findViewById<TextView>(R.id.updateStatus).text = text } }

    private fun checkUpdate() {
        save()
        val base = Updater.baseUrl(hubUrl.text.toString())
        val token = token.text.toString().trim()
        if (base == null) { updateStatus("请先填写 Hub 地址，再检查更新。"); return }
        if (token.isEmpty()) { updateStatus("请先填写设备令牌，再检查更新。"); return }
        val button = findViewById<Button>(R.id.checkUpdate)
        button.isEnabled = false
        updateStatus("正在检查更新…")
        Thread {
            try {
                val meta = Updater.fetchMeta(base, token)
                runOnUiThread {
                    button.isEnabled = true
                    if (!Updater.isNewer(meta, BuildConfig.VERSION_CODE)) {
                        updateStatus("已是最新版（${BuildConfig.VERSION_NAME}）。")
                    } else {
                        updateStatus("发现新版 ${meta.versionName}。")
                        AlertDialog.Builder(this)
                            .setTitle("发现新版 ${meta.versionName}")
                            .setMessage(meta.notes.ifBlank { "从你的 Hub 下载更新包，校验通过后打开系统安装器。" })
                            .setNegativeButton("取消", null)
                            .setPositiveButton("下载并安装") { _, _ -> downloadUpdate(base, token, meta) }
                            .show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { button.isEnabled = true; updateStatus(e.message ?: "检查更新失败") }
            }
        }.start()
    }

    private fun downloadUpdate(base: String, token: String, meta: Updater.Meta) {
        if (!Updater.canInstall(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要允许安装应用")
                .setMessage("首次在 App 内更新，要先允许 MobileMCP「安装未知应用」。点确定去系统设置打开开关，回来再点一次「检查更新」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("去设置") { _, _ -> startActivity(Updater.installPermissionIntent(this)) }
                .show()
            return
        }
        val button = findViewById<Button>(R.id.checkUpdate)
        button.isEnabled = false
        updateStatus("正在下载 ${meta.versionName}… 0%")
        Thread {
            try {
                val file = Updater.download(this, base, token, meta) { pct -> updateStatus("正在下载 ${meta.versionName}… $pct%") }
                runOnUiThread {
                    button.isEnabled = true
                    updateStatus("下载完成，校验通过，正在打开安装器…")
                    startActivity(Updater.installIntent(this, file))
                }
            } catch (e: Exception) {
                runOnUiThread { button.isEnabled = true; updateStatus(e.message ?: "下载更新失败") }
            }
        }.start()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); applyDebugIntent(intent) }

    /** Debug builds accept settings via `adb shell am start ... --es hubUrl ws://10.0.2.2:17692`; release builds ignore extras so other apps cannot repoint the hub. */
    private fun applyDebugIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null || !intent.hasExtra("hubUrl")) return
        hubUrl.setText(intent.getStringExtra("hubUrl") ?: "")
        intent.getStringExtra("name")?.let { deviceName.setText(it) }
        intent.getStringExtra("token")?.let { token.setText(it) }
        save()
        if (intent.getBooleanExtra("connect", false)) MobileAccessibilityService.instance?.hub?.connect()
    }

    private fun save() = Prefs.save(this, hubUrl.text.toString(), deviceName.text.toString(), token.text.toString(), autoConnect.isChecked)

    override fun onResume() {
        super.onResume()
        MobileNotificationListener.ensureBound(this)
        StatusNotification.refresh(this)
        Status.listen(refresh); render(); renderMailbox()
    }
    override fun onPause() { super.onPause(); save(); Status.unlisten(refresh) }

    private fun render() {
        val svc = MobileAccessibilityService.instance
        status.text = if (svc == null) "无障碍服务未开启，去「权限」页开启" else Status.state
        connect.text = if (svc?.hub?.enabled == true) "断开连接" else "连接"
        val green = android.graphics.Color.rgb(0x30, 0xD1, 0x58)
        val orange = android.graphics.Color.rgb(0xFF, 0x9F, 0x0A)
        val gray = android.graphics.Color.rgb(0x8E, 0x9A, 0xAF)
        setDot(R.id.dotAccessibility, if (svc != null) green else gray)
        findViewById<Button>(R.id.enableService).text =
            "无障碍服务: " + if (svc != null) "已开启" else "未开启，点这里开启"
        setDot(R.id.dotBattery, if (getSystemService(PowerManager::class.java)
                .isIgnoringBatteryOptimizations(packageName)) green else gray)
        setDot(R.id.dotNotificationAccess, when (MobileNotificationListener.state(this)) {
            MobileNotificationListener.AccessState.CONNECTED -> green
            MobileNotificationListener.AccessState.GRANTED_UNBOUND -> orange
            MobileNotificationListener.AccessState.NOT_GRANTED -> gray
        })
        setDot(R.id.dotNotificationPermission, if (notificationPermitted()) green else gray)
        // Title status summary: coloured dot + one line.
        val takeover = Prefs.takeover(this)
        val connected = svc?.hub?.connected == true
        val dotColor = when {
            takeover -> android.graphics.Color.rgb(0xFF, 0x9F, 0x0A)
            connected -> android.graphics.Color.rgb(0x30, 0xD1, 0x58)
            else -> android.graphics.Color.rgb(0x8E, 0x9A, 0xAF)
        }
        (findViewById<android.view.View>(R.id.statusDot).background as? android.graphics.drawable.GradientDrawable)
            ?.setColor(dotColor)
        findViewById<TextView>(R.id.statusSummary).text = when {
            takeover -> "你已接管 · Muse 已停手"
            svc == null -> "无障碍服务未开启"
            connected -> "已连接 · Muse 可控制"
            svc.hub.enabled -> "连接中…"
            else -> "未连接"
        }
        findViewById<Button>(R.id.notificationAccess).text = "通知使用权（读通知/验证码）: " + when (MobileNotificationListener.state(this)) {
            MobileNotificationListener.AccessState.CONNECTED -> "已连接"
            MobileNotificationListener.AccessState.GRANTED_UNBOUND -> "已授予但未连接（点此修复）"
            MobileNotificationListener.AccessState.NOT_GRANTED -> "未授予，点这里开启"
        }
        findViewById<Button>(R.id.notificationPermission).text =
            "通知权限（原子岛/通知栏接管）: " + if (notificationPermitted()) "已允许" else "未允许，点这里申请"
        findViewById<Button>(R.id.writeSettings).text = "修改系统设置（不要给）: " + if (Settings.System.canWrite(this)) "已授予" else "未授予（保持这样）"
        findViewById<Button>(R.id.takeover).text =
            if (Prefs.takeover(this)) "你已接管 · 点此交还 Muse" else "接管手机（让 Muse 停手）"
        log.text = Status.lines().asReversed().joinToString("\n")
    }
}
