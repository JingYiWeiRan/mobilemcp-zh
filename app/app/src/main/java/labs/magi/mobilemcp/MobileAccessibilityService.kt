package labs.magi.mobilemcp

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent

/**
 * The only privileged component: reads the screen tree, performs node actions and gestures, takes screenshots.
 * It also owns the hub connection, so nothing needs a foreground service - the system keeps it alive while enabled.
 */
class MobileAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile var instance: MobileAccessibilityService? = null
            private set
    }

    lateinit var contexts: AppContexts; private set
    lateinit var hub: HubConnection; private set
    lateinit var indicator: ControlIndicator; private set
    lateinit var cursor: VirtualCursor; private set
    @Volatile var foregroundPackage: String? = null
    @Volatile var foregroundActivity: String? = null
    @Volatile var lastContentChange: Long = 0L
    @Volatile var lastWindowChange: Long = 0L
    private var cleanedUp = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        cleanedUp = false
        serviceInfo = (serviceInfo ?: AccessibilityServiceInfo()).apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        instance = this
        MobileNotificationListener.ensureBound(this)
        indicator = ControlIndicator(this)
        cursor = VirtualCursor(this)
        contexts = AppContexts(this)
        contexts.start()
        hub = HubConnection(this, Dispatcher(this))
        Status.set("Service on")
        StatusNotification.refresh(this)
        if (Prefs.autoConnect(this) && Prefs.hubUrl(this).isNotBlank()) hub.connect()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString(); val cls = event.className?.toString()
                // Activities report their class here; widgets (dialogs, menus) report android.widget.* and are ignored.
                if (pkg != null && cls != null && !cls.startsWith("android.widget.") && !cls.startsWith("android.view.")) {
                    foregroundPackage = pkg; foregroundActivity = cls
                }
                lastWindowChange = System.currentTimeMillis(); lastContentChange = lastWindowChange
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED -> lastContentChange = System.currentTimeMillis()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        cleanup()
        if (instance === this) instance = null
        StatusNotification.refresh(this)
        super.onDestroy()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cleanup()
        instance = null
        StatusNotification.refresh(this)
        return super.onUnbind(intent)
    }

    private fun cleanup() {
        if (cleanedUp) return
        cleanedUp = true
        if (this::indicator.isInitialized) indicator.dismiss()
        if (this::cursor.isInitialized) cursor.dismiss()
        if (this::hub.isInitialized) hub.shutdown()
        if (this::contexts.isInitialized) contexts.close()
        Status.set("服务未开启")
    }
}
