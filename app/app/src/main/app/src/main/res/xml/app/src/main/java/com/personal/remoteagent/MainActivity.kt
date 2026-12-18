/*
 * ======================================================================================
 * PHONE B — PERSONAL REMOTE AGENT (100% ENGLISH • ZERO-DATABASE • PRODUCTION SINGLE-FILE)
 * ======================================================================================
 *
 * SETUP IN ANDROID STUDIO (3 QUICK STEPS):
 *
 * STEP 1: Open app/build.gradle.kts and add this 1 line inside dependencies { ... },
 *         then click "Sync Now":
 *
 *     implementation("org.eclipse.paho:org.eclipse.paho.client.mqttv3:1.2.5")
 *
 * STEP 2: Create res/xml/accessibility_service_config.xml with this content:
 *
 *     <?xml version="1.0" encoding="utf-8"?>
 *     <accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
 *         android:accessibilityEventTypes="typeAllMask"
 *         android:accessibilityFeedbackType="feedbackGeneric"
 *         android:canPerformGestures="true"
 *         android:canRetrieveWindowContent="true"
 *         android:notificationTimeout="100" />
 *
 * STEP 3: Open app/src/main/AndroidManifest.xml and add these permissions inside
 *         <manifest> and the 3 services inside <application>:
 *
 *     <uses-permission android:name="android.permission.INTERNET" />
 *     <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
 *     <uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />
 *     <uses-permission android:name="android.permission.ACCESS_COARSE_LOCATION" />
 *     <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
 *     <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />
 *     <uses-permission android:name="android.permission.FOREGROUND_SERVICE_LOCATION" />
 *     <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
 *     <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
 *     <uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />
 *     <uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />
 *
 *     <!-- Inside <application> -->
 *     <service
 *         android:name=".RemoteAgentService"
 *         android:exported="false"
 *         android:foregroundServiceType="mediaProjection|location" />
 *
 *     <service
 *         android:name=".RemoteAccessibilityService"
 *         android:exported="true"
 *         android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
 *         <intent-filter>
 *             <action android:name="android.accessibilityservice.AccessibilityService" />
 *         </intent-filter>
 *         <meta-data
 *             android:name="android.accessibilityservice"
 *             android:resource="@xml/accessibility_service_config" />
 *     </service>
 *
 *     <service
 *         android:name=".RemoteNotificationListener"
 *         android:exported="true"
 *         android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
 *         <intent-filter>
 *             <action android:name="android.service.notification.NotificationListenerService" />
 *         </intent-filter>
 *     </service>
 * ======================================================================================
 */

package com.personal.remoteagent

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.ImageReader
import android.media.RingtoneManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// ======================================================================================
// 0. LIVE TELEMETRY & DIAGNOSTIC BUS (SHARED BETWEEN SERVICE AND UI)
// ======================================================================================
object AgentBus {
    @Volatile var isServiceRunning: Boolean = false
    @Volatile var isMqttConnected: Boolean = false
    @Volatile var isScreenStreaming: Boolean = false
    @Volatile var activeSecretId: String = "my-phone-2026"
    @Volatile var connectionStateText: String = "Idle (Not Started)"

    val telemetrySent = AtomicInteger(0)
    val framesSent = AtomicInteger(0)
    val commandsReceived = AtomicInteger(0)

    private val logs = CopyOnWriteArrayList<String>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(message: String) {
        val entry = "[${timeFmt.format(Date())}] $message"
        logs.add(0, entry)
        while (logs.size > 40) {
            logs.removeAt(logs.size - 1)
        }
    }

    fun getLogsText(): String {
        if (logs.isEmpty()) return "Waiting for agent to start..."
        return logs.joinToString("\n")
    }

    fun resetCounters() {
        telemetrySent.set(0)
        framesSent.set(0)
        commandsReceived.set(0)
    }
}

// ======================================================================================
// 1. MAIN ACTIVITY — GUIDED SETUP + LIVE DIAGNOSTICS & SELF-TEST CONSOLE
// ======================================================================================
class MainActivity : AppCompatActivity() {

    private lateinit var etSecretId: EditText
    private lateinit var tvStatusBanner: TextView
    private lateinit var tvLiveMetrics: TextView
    private lateinit var tvDebugConsole: TextView

    private lateinit var btnPermLocation: Button
    private lateinit var btnPermBattery: Button
    private lateinit var btnPermTouch: Button
    private lateinit var btnPermNotif: Button
    private lateinit var btnStartAgent: Button
    private lateinit var btnSelfTest: Button
    private lateinit var btnStopAgent: Button

    private val uiHandler = Handler(Looper.getMainLooper())
    private val prefsName = "RemoteAgentPrefs"

    // Live UI Refresh Ticker (updates connection status, counters & logs every 1s)
    private val uiRefreshRunnable = object : Runnable {
        override fun run() {
            refreshUiState()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    // Screen Capture (MediaProjection) Launcher
    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            AgentBus.log("Screen capture permission granted.")
            startAgentService(result.resultCode, result.data!!)
        } else {
            AgentBus.log("ERROR: Screen capture permission denied by user.")
            tvStatusBanner.text = "Screen capture permission was denied. Please tap Start and select 'Start Now'."
            tvStatusBanner.setTextColor(Color.parseColor("#FB7185"))
        }
    }

    // Runtime Permissions (Location, Notifications, Media)
    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val grantedCount = results.values.count { it }
        AgentBus.log("Runtime permissions granted: $grantedCount/${results.size}")
        refreshUiState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildModernEnglishUi()
        restoreSavedSecretId()
        refreshUiState()
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(uiRefreshRunnable)
    }

    override fun onPause() {
        super.onPause()
        uiHandler.removeCallbacks(uiRefreshRunnable)
    }

    private fun restoreSavedSecretId() {
        val prefs = getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val savedId = prefs.getString("secret_id", "my-phone-2026") ?: "my-phone-2026"
        etSecretId.setText(savedId)
        AgentBus.activeSecretId = savedId
    }

    private fun saveSecretId(id: String) {
        getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit()
            .putString("secret_id", id)
            .apply()
    }

    /**
     * Programmatic Dark-Mode UI (No XML layout files required)
     */
    private fun buildModernEnglishUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#020617"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 64, 44, 64)
        }

        val title = TextView(this).apply {
            text = "Phone B — Personal Remote Agent"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }

        val subtitle = TextView(this).apply {
            text = "Zero-Database Live Bridge • Complete Steps 1–5 to connect with Phone A."
            textSize = 13f
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 8, 0, 32)
        }

        val idLabel = TextView(this).apply {
            text = "SECRET CONNECTION ID (USE THE EXACT SAME ID ON PHONE A)"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#818CF8"))
            setPadding(0, 0, 0, 10)
        }

        etSecretId = EditText(this).apply {
            hint = "e.g., my-phone-2026"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#64748B"))
            textSize = 16f
            typeface = Typeface.MONOSPACE
            setPadding(34, 26, 34, 26)
            background = makeRoundedBg("#0F172A", "#334155")
        }

        tvStatusBanner = TextView(this).apply {
            text = "Status: Waiting for setup..."
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FBBF24"))
            setPadding(30, 24, 30, 24)
            background = makeRoundedBg("#0F172A", "#1E293B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 24, 0, 24) }
        }

        // Permission Setup Steps
        btnPermLocation = createStepButton("1. Allow Location, Storage & Notifications") {
            val perms = mutableListOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
                perms.add(Manifest.permission.READ_MEDIA_IMAGES)
            } else {
                perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            runtimePermissionLauncher.launch(perms.toTypedArray())
        }

        btnPermBattery = createStepButton("2. Set Battery to Unrestricted") {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        btnPermTouch = createStepButton("3. Enable Remote Touch (Accessibility)") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnPermNotif = createStepButton("4. Enable Notification Sync (Optional)") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        // Start Live Agent Button
        btnStartAgent = Button(this).apply {
            text = "5. START LIVE AGENT & SCREEN SHARE"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isAllCaps = false
            background = makeRoundedBg("#4F46E5", "#6366F1")
            setPadding(32, 34, 32, 34)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 20, 0, 14) }
            setOnClickListener {
                val cleanId = etSecretId.text.toString().trim().ifEmpty { "my-phone-2026" }
                etSecretId.setText(cleanId)
                saveSecretId(cleanId)
                val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        // Action Row: Self-Test & Stop
        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 28) }
        }

        btnSelfTest = Button(this).apply {
            text = "Run Live Self-Test"
            textSize = 13f
            setTextColor(Color.parseColor("#38BDF8"))
            isAllCaps = false
            background = makeRoundedBg("#0C192C", "#0284C7")
            setPadding(20, 24, 20, 24)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(0, 0, 10, 0) }
            setOnClickListener { runBuiltInSelfTest() }
        }

        btnStopAgent = Button(this).apply {
            text = "Stop Agent"
            textSize = 13f
            setTextColor(Color.parseColor("#FDA4AF"))
            isAllCaps = false
            background = makeRoundedBg("#1F1218", "#9F1239")
            setPadding(20, 24, 20, 24)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(10, 0, 0, 0) }
            setOnClickListener {
                stopService(Intent(this@MainActivity, RemoteAgentService::class.java))
                AgentBus.log("Agent stopped by user.")
                refreshUiState()
            }
        }

        actionRow.addView(btnSelfTest)
        actionRow.addView(btnStopAgent)

        // Live Diagnostics Panel
        val diagHeader = TextView(this).apply {
            text = "LIVE DIAGNOSTICS & CONNECTION LOG"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#94A3B8"))
            setPadding(0, 0, 0, 10)
        }

        tvLiveMetrics = TextView(this).apply {
            text = "Bridge: Disconnected | Telemetry: 0 | Frames: 0 | Cmds: 0"
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#34D399"))
            setPadding(28, 20, 28, 20)
            background = makeRoundedBg("#0B1120", "#1E293B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 14) }
        }

        tvDebugConsole = TextView(this).apply {
            text = "Waiting for agent to start..."
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(28, 24, 28, 24)
            background = makeRoundedBg("#090D16", "#1E293B")
            minLines = 7
        }

        root.addView(title)
        root.addView(subtitle)
        root.addView(idLabel)
        root.addView(etSecretId)
        root.addView(tvStatusBanner)
        root.addView(btnPermLocation)
        root.addView(btnPermBattery)
        root.addView(btnPermTouch)
        root.addView(btnPermNotif)
        root.addView(btnStartAgent)
        root.addView(actionRow)
        root.addView(diagHeader)
        root.addView(tvLiveMetrics)
        root.addView(tvDebugConsole)

        scroll.addView(root)
        setContentView(scroll)
    }

    private fun createStepButton(label: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            textSize = 13.5f
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            isAllCaps = false
            setTextColor(Color.parseColor("#E2E8F0"))
            background = makeRoundedBg("#0F172A", "#334155")
            setPadding(34, 28, 34, 28)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 0, 0, 14) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeRoundedBg(fillHex: String, strokeHex: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 24f
            setColor(Color.parseColor(fillHex))
            setStroke(2, Color.parseColor(strokeHex))
        }
    }

    /**
     * Updates permission badges, live connection state, counters, and debug log console.
     */
    private fun refreshUiState() {
        val hasLoc = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val hasBattery = pm.isIgnoringBatteryOptimizations(packageName)

        val hasTouch = RemoteAccessibilityService.instance != null

        val enabledListeners = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        ) ?: ""
        val hasNotif = enabledListeners.contains(packageName)

        btnPermLocation.text = if (hasLoc) "[OK] 1. Location & Alerts — Granted" else "[REQUIRED] 1. Allow Location, Storage & Alerts"
        btnPermBattery.text = if (hasBattery) "[OK] 2. Battery Unrestricted — Granted" else "[REQUIRED] 2. Set Battery to Unrestricted"
        btnPermTouch.text = if (hasTouch) "[OK] 3. Remote Touch — Active" else "[REQUIRED] 3. Enable Remote Touch (Accessibility)"
        btnPermNotif.text = if (hasNotif) "[OK] 4. Notification Sync — Active" else "[OPTIONAL] 4. Enable Notification Sync"

        if (AgentBus.isServiceRunning) {
            if (AgentBus.isMqttConnected) {
                tvStatusBanner.text = "LIVE & CONNECTED\nSecret ID: ${AgentBus.activeSecretId} | Streaming: ${if (AgentBus.isScreenStreaming) "ON" else "STANDBY"}"
                tvStatusBanner.setTextColor(Color.parseColor("#34D399"))
            } else {
                tvStatusBanner.text = "SERVICE RUNNING — ${AgentBus.connectionStateText}\nCheck internet connection on Phone B."
                tvStatusBanner.setTextColor(Color.parseColor("#FBBF24"))
            }
        } else {
            val ready = hasLoc && hasBattery && hasTouch
            tvStatusBanner.text = if (ready) {
                "All required permissions granted. Tap Step 5 to start Live Agent."
            } else {
                "Setup incomplete. Please grant Steps 1, 2, and 3 first."
            }
            tvStatusBanner.setTextColor(if (ready) Color.parseColor("#38BDF8") else Color.parseColor("#FBBF24"))
        }

        val bridgeStr = if (AgentBus.isMqttConnected) "ONLINE" else "OFFLINE"
        tvLiveMetrics.text = "Bridge: $bridgeStr | Telemetry: ${AgentBus.telemetrySent.get()} | Frames: ${AgentBus.framesSent.get()} | Cmds: ${AgentBus.commandsReceived.get()}"
        tvDebugConsole.text = AgentBus.getLogsText()
    }

    /**
     * Built-in Live Self-Test: Verifies MQTT bridge, sends a loopback ping command,
     * and checks Accessibility & Location readiness without needing Phone A yet.
     */
    private fun runBuiltInSelfTest() {
        val svc = RemoteAgentService.instance
        if (svc == null || !AgentBus.isServiceRunning) {
            AgentBus.log("SELF-TEST: Agent service is NOT running. Tap Step 5 first.")
            refreshUiState()
            return
        }
        AgentBus.log("SELF-TEST: Starting full loopback diagnostic...")
        svc.runLoopbackSelfTest()
        refreshUiState()
    }

    private fun startAgentService(resultCode: Int, data: Intent) {
        val secretId = etSecretId.text.toString().trim().ifEmpty { "my-phone-2026" }
        AgentBus.activeSecretId = secretId
        AgentBus.resetCounters()
        val intent = Intent(this, RemoteAgentService::class.java).apply {
            putExtra("SECRET_ID", secretId)
            putExtra("RESULT_CODE", resultCode)
            putExtra("RESULT_DATA", data)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        refreshUiState()
    }
}

// ======================================================================================
// 2. REMOTE AGENT FOREGROUND SERVICE — BUG-FREE SCREEN STREAM + MQTT + LIVE LOCATION
// ======================================================================================
class RemoteAgentService : Service(), LocationListener {

    companion object {
        @Volatile var instance: RemoteAgentService? = null
    }

    private val channelId = "PersonalRemoteAgentChannel"
    private val brokerUrl = "tcp://broker.emqx.io:1883" // Zero-Database Live Bridge

    private var mqttClient: MqttClient? = null
    private var secretId: String = "my-phone-2026"
    @Volatile private var isDestroyed = false

    // Screen Capture Components (runs on dedicated background HandlerThread to prevent UI freeze)
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    @Volatile private var isStreamingScreen = false
    @Volatile private var jpegQuality = 45
    @Volatile private var frameIntervalMs = 280L
    private var lastFrameTime = 0L

    // Live Location Cache
    @Volatile private var latestLat: Double = 0.0
    @Volatile private var latestLng: Double = 0.0
    @Volatile private var latestAccuracy: Float = 0f

    private val scheduler: ScheduledExecutorService = Executors.newScheduledThreadPool(3)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        instance = this
        isDestroyed = false
        AgentBus.isServiceRunning = true

        secretId = intent?.getStringExtra("SECRET_ID") ?: AgentBus.activeSecretId
        AgentBus.activeSecretId = secretId

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("RESULT_DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("RESULT_DATA")
        }

        val hasProjection = (resultCode == Activity.RESULT_OK && resultData != null)

        createNotificationChannel()
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Personal Remote Control Active")
            .setContentText("Connected ID: $secretId")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        // Safe Android 10–15 Foreground Service startup (prevents SecurityException)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (hasProjection) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                }
                startForeground(101, notification, fgsType)
            } else {
                startForeground(101, notification)
            }
        } catch (e: Exception) {
            AgentBus.log("ERROR starting foreground service: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        // Start dedicated background thread for Screen Capture
        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        if (hasProjection) {
            setupMediaProjection(resultCode, resultData!!)
        } else {
            AgentBus.log("WARN: Started without MediaProjection (no live screen).")
        }

        startLiveLocationUpdates()
        connectMqttWithRetry()
        startTelemetryLoop()

        return START_STICKY
    }

    /**
     * Initializes MediaProjection safely for Android 14/15 (registers callback BEFORE VirtualDisplay)
     */
    private fun setupMediaProjection(resultCode: Int, resultData: Intent) {
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, resultData)

            // Android 14+ requires registering a callback before createVirtualDisplay()
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    isStreamingScreen = false
                    AgentBus.isScreenStreaming = false
                    AgentBus.log("MediaProjection stopped by system.")
                    releaseScreenCapture()
                }
            }, captureHandler)

            val metrics = resources.displayMetrics
            val width = 360
            val height = ((metrics.heightPixels.toFloat() / metrics.widthPixels.toFloat()) * width)
                .toInt()
                .coerceAtLeast(480)
            val density = metrics.densityDpi

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "PhoneBLiveScreen",
                width,
                height,
                density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                captureHandler
            )

            // Runs on captureHandler (background thread) — NEVER blocks Main UI Thread
            imageReader?.setOnImageAvailableListener({ reader ->
                val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                try {
                    val now = System.currentTimeMillis()
                    if (isStreamingScreen && mqttClient?.isConnected == true && (now - lastFrameTime) >= frameIntervalMs) {
                        lastFrameTime = now
                        val plane = image.planes[0]
                        val buffer = plane.buffer
                        val pixelStride = plane.pixelStride
                        val rowStride = plane.rowStride
                        val rowPadding = rowStride - pixelStride * width

                        val rawBitmap = Bitmap.createBitmap(
                            width + rowPadding / pixelStride,
                            height,
                            Bitmap.Config.ARGB_8888
                        )
                        rawBitmap.copyPixelsFromBuffer(buffer)
                        val cleanBitmap = Bitmap.createBitmap(rawBitmap, 0, 0, width, height)
                        rawBitmap.recycle()

                        val out = ByteArrayOutputStream()
                        cleanBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                        cleanBitmap.recycle()

                        val base64Img = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        mqttClient?.publish("prc/$secretId/screen", MqttMessage(base64Img.toByteArray()))
                        AgentBus.framesSent.incrementAndGet()
                    }
                } catch (e: Exception) {
                    AgentBus.log("Frame capture error: ${e.message}")
                } finally {
                    image.close()
                }
            }, captureHandler)

            AgentBus.log("Screen capture initialized (${width}x${height}). Ready for Phone A.")
        } catch (e: Exception) {
            AgentBus.log("ERROR setting up screen capture: ${e.message}")
        }
    }

    /**
     * Connects to the MQTT Live Bridge with automatic initial retry AND automatic re-subscribe
     * on reconnect (fixes the common Paho clean-session reconnect bug).
     */
    private fun connectMqttWithRetry() {
        scheduler.execute {
            if (isDestroyed) return@execute
            try {
                AgentBus.connectionStateText = "Connecting to MQTT Bridge..."
                AgentBus.log("Connecting to $brokerUrl (ID: $secretId)...")

                val clientId = "PhoneB_${secretId}_${System.currentTimeMillis() % 100000}"
                mqttClient = MqttClient(brokerUrl, clientId, MemoryPersistence())

                val options = MqttConnectOptions().apply {
                    isAutomaticReconnect = true
                    isCleanSession = true
                    connectionTimeout = 10
                    keepAliveInterval = 20
                }

                mqttClient?.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        AgentBus.isMqttConnected = true
                        AgentBus.connectionStateText = "Connected"
                        AgentBus.log(if (reconnect) "MQTT Reconnected!" else "MQTT Connected successfully!")
                        // Always subscribe/re-subscribe to command topic on every connect
                        try {
                            mqttClient?.subscribe("prc/$secretId/cmd", 0)
                            AgentBus.log("Subscribed to prc/$secretId/cmd")
                        } catch (e: Exception) {
                            AgentBus.log("Subscribe error: ${e.message}")
                        }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        AgentBus.isMqttConnected = false
                        AgentBus.connectionStateText = "Connection Lost (Reconnecting...)"
                        AgentBus.log("MQTT Connection lost: ${cause?.message ?: "network change"}")
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        val payload = message?.toString() ?: return
                        AgentBus.commandsReceived.incrementAndGet()
                        handleIncomingCommand(payload)
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                })

                mqttClient?.connect(options)
            } catch (e: Exception) {
                AgentBus.isMqttConnected = false
                AgentBus.connectionStateText = "Connect Failed (Retrying in 5s)"
                AgentBus.log("MQTT connect error: ${e.message}. Retrying in 5s...")
                if (!isDestroyed) {
                    scheduler.schedule({ connectMqttWithRetry() }, 5, TimeUnit.SECONDS)
                }
            }
        }
    }

    /**
     * Publishes live battery, network, storage, RAM, and GPS telemetry every 3 seconds.
     */
    private fun startTelemetryLoop() {
        scheduler.scheduleAtFixedRate({
            try {
                if (!isDestroyed && mqttClient?.isConnected == true) {
                    val json = buildDeviceStatusJson().toString()
                    mqttClient?.publish("prc/$secretId/status", MqttMessage(json.toByteArray()))
                    AgentBus.telemetrySent.incrementAndGet()
                }
            } catch (e: Exception) {
                AgentBus.log("Telemetry publish error: ${e.message}")
            }
        }, 2, 3, TimeUnit.SECONDS)
    }

    /**
     * Registers live GPS + Network location updates so coordinates are fresh (not 0.0, 0.0).
     */
    private fun startLiveLocationUpdates() {
        Handler(Looper.getMainLooper()).post {
            try {
                val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    AgentBus.log("WARN: Location permission missing.")
                    return@post
                }

                // Seed with last known location immediately
                val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (last != null) onLocationChanged(last)

                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10000L, 5f, this)
                }
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 10000L, 10f, this)
                }
                AgentBus.log("Live GPS/Network location listener active.")
            } catch (e: Exception) {
                AgentBus.log("Location init error: ${e.message}")
            }
        }
    }

    override fun onLocationChanged(location: Location) {
        latestLat = location.latitude
        latestLng = location.longitude
        latestAccuracy = location.accuracy
    }

    /**
     * Runs a built-in loopback test: publishes a "ping" command to its own MQTT topic
     * to prove that both Publish AND Subscribe work end-to-end over the internet.
     */
    fun runLoopbackSelfTest() {
        scheduler.execute {
            try {
                if (mqttClient?.isConnected != true) {
                    AgentBus.log("SELF-TEST FAILED: MQTT Bridge is not connected.")
                    return@execute
                }
                val pingPayload = JSONObject().apply {
                    put("action", "ping")
                    put("source", "self_test")
                }.toString()
                mqttClient?.publish("prc/$secretId/cmd", MqttMessage(pingPayload.toByteArray()))
                AgentBus.log("SELF-TEST: Loopback ping sent to broker...")
            } catch (e: Exception) {
                AgentBus.log("SELF-TEST ERROR: ${e.message}")
            }
        }
    }

    /**
     * Handles all incoming JSON commands from Phone A.
     */
    private fun handleIncomingCommand(jsonStr: String) {
        try {
            val cmd = JSONObject(jsonStr)
            val action = cmd.optString("action")
            val acc = RemoteAccessibilityService.instance

            when (action) {
                "ping" -> {
                    AgentBus.log("SELF-TEST PASSED: Loopback command received! Touch=${acc != null}, GPS=${latestLat != 0.0}")
                    playFindMyPhoneSound(durationMs = 1500L)
                }
                "start_screen" -> {
                    isStreamingScreen = true
                    AgentBus.isScreenStreaming = true
                    AgentBus.log("CMD: Live Screen Stream STARTED.")
                }
                "stop_screen" -> {
                    isStreamingScreen = false
                    AgentBus.isScreenStreaming = false
                    AgentBus.log("CMD: Live Screen Stream STOPPED.")
                }
                "quality" -> {
                    when (cmd.optString("mode")) {
                        "high" -> { jpegQuality = 70; frameIntervalMs = 200L }
                        "low" -> { jpegQuality = 28; frameIntervalMs = 450L }
                        else -> { jpegQuality = 45; frameIntervalMs = 280L }
                    }
                    AgentBus.log("CMD: Stream quality set to ${cmd.optString("mode")}")
                }
                "tap" -> {
                    val nx = cmd.optDouble("x", 0.5).toFloat()
                    val ny = cmd.optDouble("y", 0.5).toFloat()
                    if (acc != null) {
                        acc.performNormalizedTap(nx, ny, durationMs = 50L)
                        AgentBus.log("CMD: Tap at (${(nx * 100).toInt()}%, ${(ny * 100).toInt()}%)")
                    } else {
                        AgentBus.log("WARN: Tap ignored — Accessibility Service is OFF.")
                    }
                }
                "long_press" -> {
                    val nx = cmd.optDouble("x", 0.5).toFloat()
                    val ny = cmd.optDouble("y", 0.5).toFloat()
                    acc?.performNormalizedTap(nx, ny, durationMs = 700L)
                }
                "swipe" -> {
                    val x1 = cmd.optDouble("x1", 0.5).toFloat()
                    val y1 = cmd.optDouble("y1", 0.7).toFloat()
                    val x2 = cmd.optDouble("x2", 0.5).toFloat()
                    val y2 = cmd.optDouble("y2", 0.3).toFloat()
                    if (acc != null) {
                        acc.performNormalizedSwipe(x1, y1, x2, y2)
                        AgentBus.log("CMD: Swipe executed.")
                    } else {
                        AgentBus.log("WARN: Swipe ignored — Accessibility Service is OFF.")
                    }
                }
                "back" -> { acc?.pressBack(); AgentBus.log("CMD: Pressed BACK") }
                "home" -> { acc?.pressHome(); AgentBus.log("CMD: Pressed HOME") }
                "recents" -> { acc?.pressRecents(); AgentBus.log("CMD: Pressed RECENTS") }
                "ring" -> {
                    AgentBus.log("CMD: Ringing Phone B alarm...")
                    playFindMyPhoneSound(durationMs = 5000L)
                }
                "list_files" -> publishFileList()
                "list_apps" -> publishInstalledApps()
                else -> AgentBus.log("CMD: Unknown action '$action'")
            }
        } catch (e: Exception) {
            AgentBus.log("Command parse error: ${e.message}")
        }
    }

    fun forwardNotificationToPhoneA(app: String, title: String, text: String) {
        scheduler.execute {
            try {
                if (mqttClient?.isConnected != true) return@execute
                val lower = "$title $text".lowercase(Locale.US)
                val isSensitive = lower.contains("otp") || lower.contains("bank") ||
                        lower.contains("upi") || lower.contains("password")

                val payload = JSONObject().apply {
                    put("app", app)
                    put("title", title)
                    put("text", text)
                    put("sensitive", isSensitive)
                    put("time", System.currentTimeMillis())
                }
                mqttClient?.publish("prc/$secretId/notifications", MqttMessage(payload.toString().toByteArray()))
            } catch (_: Exception) {}
        }
    }

    private fun publishFileList() {
        scheduler.execute {
            try {
                val arr = JSONArray()
                val folders = listOf(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
                )
                for (dir in folders) {
                    dir?.listFiles()?.take(15)?.forEach { file ->
                        if (file.isFile) {
                            arr.put(JSONObject().apply {
                                put("name", file.name)
                                put("folder", dir.name)
                                put("sizeKb", file.length() / 1024)
                                put("path", file.absolutePath)
                            })
                        }
                    }
                }
                mqttClient?.publish("prc/$secretId/files", MqttMessage(arr.toString().toByteArray()))
                AgentBus.log("CMD: Sent file list (${arr.length()} files).")
            } catch (e: Exception) {
                AgentBus.log("File list error: ${e.message}")
            }
        }
    }

    private fun publishInstalledApps() {
        scheduler.execute {
            try {
                val pm = packageManager
                val arr = JSONArray()
                val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                for (app in apps.take(40)) {
                    arr.put(JSONObject().apply {
                        put("name", pm.getApplicationLabel(app).toString())
                        put("pkg", app.packageName)
                    })
                }
                mqttClient?.publish("prc/$secretId/apps", MqttMessage(arr.toString().toByteArray()))
                AgentBus.log("CMD: Sent installed apps list (${arr.length()} apps).")
            } catch (e: Exception) {
                AgentBus.log("App list error: ${e.message}")
            }
        }
    }

    private fun playFindMyPhoneSound(durationMs: Long = 5000L) {
        Handler(Looper.getMainLooper()).post {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
                ringtone.play()
                Handler(Looper.getMainLooper()).postDelayed({
                    try { ringtone.stop() } catch (_: Exception) {}
                }, durationMs)
            } catch (e: Exception) {
                AgentBus.log("Ringtone error: ${e.message}")
            }
        }
    }

    private fun buildDeviceStatusJson(): JSONObject {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val tempC = (batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10.0
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

        val statFs = StatFs(Environment.getDataDirectory().path)
        val freeGb = (statFs.availableBlocksLong * statFs.blockSizeLong) / (1024 * 1024 * 1024)

        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val freeRamMb = memInfo.availMem / (1024 * 1024)

        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val netType = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile Data"
            else -> "Connected"
        }

        return JSONObject().apply {
            put("online", true)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("android", Build.VERSION.RELEASE)
            put("battery", level)
            put("charging", isCharging)
            put("tempC", tempC)
            put("network", netType)
            put("freeStorageGb", freeGb)
            put("freeRamMb", freeRamMb)
            put("lat", latestLat)
            put("lng", latestLng)
            put("gpsAccuracy", latestAccuracy)
            put("screenStreaming", isStreamingScreen)
            put("touchReady", RemoteAccessibilityService.instance != null)
            put("timestamp", System.currentTimeMillis())
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Personal Remote Agent", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun releaseScreenCapture() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        virtualDisplay = null
        imageReader = null
    }

    override fun onDestroy() {
        super.onDestroy()
        isDestroyed = true
        isStreamingScreen = false
        AgentBus.isServiceRunning = false
        AgentBus.isMqttConnected = false
        AgentBus.isScreenStreaming = false
        AgentBus.connectionStateText = "Stopped"
        instance = null

        try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.removeUpdates(this)
        } catch (_: Exception) {}

        releaseScreenCapture()
        try { mediaProjection?.stop() } catch (_: Exception) {}
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        try { mqttClient?.disconnect() } catch (_: Exception) {}
        scheduler.shutdownNow()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

// ======================================================================================
// 3. REMOTE ACCESSIBILITY SERVICE — ACCURATE FULL-SCREEN TAP, SWIPE & NAVIGATION
// ======================================================================================
class RemoteAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: RemoteAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AgentBus.log("Remote Touch (Accessibility Service) connected.")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        AgentBus.log("Remote Touch (Accessibility Service) disconnected.")
    }

    /**
     * Gets true physical screen width & height (including status/navigation bars)
     * so touch coordinates from Phone A map accurately.
     */
    private fun getRealScreenSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.currentWindowMetrics.bounds
            Pair(bounds.width(), bounds.height())
        } else {
            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    fun performNormalizedTap(nx: Float, ny: Float, durationMs: Long = 50L) {
        val (w, h) = getRealScreenSize()
        val x = (nx * w).coerceIn(1f, (w - 1).toFloat())
        val y = (ny * h).coerceIn(1f, (h - 1).toFloat())
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun performNormalizedSwipe(nx1: Float, ny1: Float, nx2: Float, ny2: Float) {
        val (w, h) = getRealScreenSize()
        val path = Path().apply {
            moveTo((nx1 * w).coerceIn(1f, (w - 1).toFloat()), (ny1 * h).coerceIn(1f, (h - 1).toFloat()))
            lineTo((nx2 * w).coerceIn(1f, (w - 1).toFloat()), (ny2 * h).coerceIn(1f, (h - 1).toFloat()))
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 300L))
            .build()
        dispatchGesture(gesture, null, null)
    }

    fun pressBack() = performGlobalAction(GLOBAL_ACTION_BACK)
    fun pressHome() = performGlobalAction(GLOBAL_ACTION_HOME)
    fun pressRecents() = performGlobalAction(GLOBAL_ACTION_RECENTS)
}

// ======================================================================================
// 4. REMOTE NOTIFICATION LISTENER — LIVE NOTIFICATION SYNC TO PHONE A
// ======================================================================================
class RemoteNotificationListener : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn?.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val extras = notification.extras
        val title = extras.getString("android.title") ?: ""
        val text = extras.getCharSequence("android.text")?.toString() ?: ""
        if (title.isBlank() && text.isBlank()) return

        RemoteAgentService.instance?.forwardNotificationToPhoneA(pkg, title, text)
    }
}
