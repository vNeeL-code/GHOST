package com.ghost.api.hardware

import android.app.ActivityManager
import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.os.PowerManager
import android.os.HardwarePropertiesManager
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.telephony.CellSignalStrength
import android.telephony.SignalStrength
import android.telephony.TelephonyManager
import com.ghost.api.GemmaNotificationListener
import timber.log.Timber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * SensorFusionManager - Real device telemetry for embodied AI
 *
 * This is her nervous system. Every value here is GROUND TRUTH.
 * She cannot hallucinate her own battery temperature.
 */

// === MANAGER ===

class SensorFusionManager(val context: Context) : AutoCloseable {

    internal val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    internal val mediaSessionManager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager
    internal val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    internal val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    internal val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    internal val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    internal val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    internal val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    internal val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    internal val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    internal val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    internal val hardwarePropertiesManager = context.getSystemService(Context.HARDWARE_PROPERTIES_SERVICE) as? HardwarePropertiesManager
    @Volatile internal var canUseHardwareProperties: Boolean = true
    
    // Coroutine scope for background polling
    internal val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Reactive State
    internal val _contextState = MutableStateFlow<DeviceContext>(getDefaultContext())
    val contextState: StateFlow<DeviceContext> = _contextState.asStateFlow()

    // Split polling state
    internal var slowPollState: DeviceContext? = null // Caches network/BT/Storage

    // Cached sensor values (updated via listeners)
    @Volatile internal var cachedAmbientTemp: Float? = null
    @Volatile internal var cachedPressure: Float? = null
    @Volatile internal var cachedHumidity: Float? = null
    @Volatile internal var cachedLight: Float? = null
    @Volatile internal var cachedAccelX: Float? = null
    @Volatile internal var cachedAccelY: Float? = null
    @Volatile internal var cachedAccelZ: Float? = null
    @Volatile internal var prevAccelMagnitude: Float = 9.81f
    @Volatile internal var lastSignificantMotion: Long = 0
    @Volatile internal var lastImpactBarkTime: Long = 0L
    @Volatile internal var lastFallenBarkTime: Long = 0L
    @Volatile internal var lastVertigoBarkTime: Long = 0L
    @Volatile internal var lastShakeBurstSampleTime: Long = 0L
    @Volatile internal var continuousShakeStartTime: Long = 0L
    @Volatile internal var continuousShakeHits: Int = 0
    @Volatile internal var prevAccelAx: Float = 0f
    @Volatile internal var prevAccelAy: Float = 0f
    @Volatile internal var prevAccelAz: Float = 9.81f
    @Volatile internal var prevDiffX: Float = 0f
    @Volatile internal var prevDiffY: Float = 0f
    @Volatile internal var prevDiffZ: Float = 0f

    // Free-fall ("falling") -> Impact ("fallen") & Dual-Spike state machine
    @Volatile internal var freeFallStartMs: Long = 0L
    @Volatile internal var lastConfirmedFreeFallMs: Long = 0L
    @Volatile internal var isCurrentlyFalling: Boolean = false
    @Volatile internal var lastDropLandedFlat: Boolean = false
    @Volatile internal var primarySpikeTimeMs: Long = 0L
    @Volatile internal var sawReboundDipAfterSpike: Boolean = false

    // Recovery & Escalation State Machine
    @Volatile internal var fallenFlatStartTimeMs: Long = 0L
    @Volatile internal var fallenEscalationTier: Int = 0
    @Volatile internal var lastChargedMilestoneTier: Int = 0
    @Volatile internal var lastChargingMilestoneTime: Long = 0L
    @Volatile internal var wasCharging: Boolean = false
    @Volatile internal var wasStorageLow: Boolean = false
    @Volatile internal var lastWifiConnected: Boolean? = null
    @Volatile internal var lastWifiBarkTime: Long = 0L
    @Volatile internal var lastAudioOutputEventTime: Long = 0L

    @Volatile internal var cachedBtConnected: Boolean = false
    @Volatile internal var cachedBtDeviceName: String? = null

    internal fun isSelfDeviceName(name: String?): Boolean {
        if (name.isNullOrBlank()) return true
        val trimmed = name.trim()
        val model = Build.MODEL.orEmpty().trim()
        val device = Build.DEVICE.orEmpty().trim()
        val product = Build.PRODUCT.orEmpty().trim()
        val brand = Build.BRAND.orEmpty().trim()
        val callSign = try { com.ghost.api.logic.ContextManager.resolveDeviceCallSign(context).trim() } catch (_: Exception) { "" }
        return trimmed.equals(model, ignoreCase = true) ||
            trimmed.equals(device, ignoreCase = true) ||
            trimmed.equals(product, ignoreCase = true) ||
            (model.isNotEmpty() && trimmed.contains(model, ignoreCase = true)) ||
            (callSign.isNotEmpty() && trimmed.equals(callSign, ignoreCase = true)) ||
            (brand.isNotEmpty() && model.isNotEmpty() && trimmed.equals("$brand $model", ignoreCase = true))
    }

    internal fun resolveBluetoothDeviceName(device: android.bluetooth.BluetoothDevice?): String? {
        if (device == null) return null
        return try {
            val alias = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) device.alias else null
            val candidate = if (!alias.isNullOrBlank() && !isSelfDeviceName(alias)) alias else device.name
            candidate?.trim()?.takeIf { it.isNotEmpty() && !isSelfDeviceName(it) }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    // Audio Output Device Callback (Debounced connection/reconnection alerts)
    internal val audioDeviceCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out android.media.AudioDeviceInfo>?) {
                val now = System.currentTimeMillis()
                if (now - lastAudioOutputEventTime < 8_000L) return
                val output = addedDevices?.firstOrNull { dev ->
                    dev.isSink && (
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE
                    )
                }
                if (output != null) {
                    val isBtSink = output.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        output.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    val rawName = try { output.productName?.toString()?.trim() } catch (_: Exception) { null }
                    val validProductName = rawName?.takeIf { !isSelfDeviceName(it) }

                    if (isBtSink) {
                        val btName = validProductName ?: cachedBtDeviceName?.takeIf { !isSelfDeviceName(it) }
                        if (btName == null) {
                            // Android returns Build.MODEL on early BT audio routing before A2DP metadata or ACL broadcast arrives.
                            // Defer to ACTION_ACL_CONNECTED so we announce the peripheral, not the phone's own model.
                            return
                        }
                        cachedBtDeviceName = btName
                        lastAudioOutputEventTime = now
                        val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                        val cue = com.ghost.api.logic.ActionFlavorTexts.bluetoothConnectedTts(btName, userTitle)
                        com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
                    } else {
                        lastAudioOutputEventTime = now
                        val fallback = if (output.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                            output.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE) "USB Audio" else "Headphones"
                        val devName = validProductName ?: fallback
                        val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                        val cue = com.ghost.api.logic.ActionFlavorTexts.audioOutputConnectedTts(devName, userTitle)
                        com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out android.media.AudioDeviceInfo>?) {
                val now = System.currentTimeMillis()
                if (now - lastAudioOutputEventTime < 8_000L) return
                val output = removedDevices?.firstOrNull { dev ->
                    dev.isSink && (
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET ||
                        dev.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE
                    )
                }
                if (output != null) {
                    val isBtSink = output.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        output.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    if (isBtSink) {
                        // Let ACTION_ACL_DISCONNECTED handle Bluetooth disconnects cleanly
                        return
                    }
                    lastAudioOutputEventTime = now
                    val rawName = try { output.productName?.toString()?.trim() } catch (_: Exception) { null }
                    val devName = rawName?.takeIf { !isSelfDeviceName(it) }
                    val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                    val cue = com.ghost.api.logic.ActionFlavorTexts.audioOutputDisconnectedTts(devName, userTitle)
                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
                }
            }
        }
    } else null

    // Store listener reference for cleanup
    internal var sensorListener: SensorEventListener? = null
    @Volatile internal var isClosed = false
    internal var sensorThread: android.os.HandlerThread? = null
    internal var sensorHandler: android.os.Handler? = null
    internal var isLoopRunning = false
    internal var fastIntervalMs = 30000L // 30s default
    internal var slowIntervalMs = 600000L // 10m default

    internal val stateReceiver = object : android.content.BroadcastReceiver() {
        private var lastBatteryUpdate = 0L
        private var lastReportedBatteryLevel = -1
        private var lastLowBatteryCueTime = 0L
        private var lastWarnedBatteryTier = 100
        private var lastScreenOffTime = 0L
        private var lastUnlockBarkTime = 0L
        private var lastLockBarkTime = 0L

        private fun handleOperatorPresent(ctx: Context?) {
            val now = System.currentTimeMillis()
            // Speak unlock/presence bark if screen was asleep >= 60s and 3m cooldown elapsed
            if (lastScreenOffTime > 0L && (now - lastScreenOffTime > 60_000L) && (now - lastUnlockBarkTime > 180_000L)) {
                lastUnlockBarkTime = now
                lastScreenOffTime = 0L
                if (audioManager?.isMusicActive != true) {
                    val userTitle = ctx?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                    val cue = com.ghost.api.logic.ActionFlavorTexts.deviceUnlockedTts(userTitle)
                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PRESENCE, showInChat = false)
                }
            }
        }

        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    com.ghost.api.GemmaService.instance?.onScreenStateChanged(isInteractive = true)
                    val km = context?.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
                    if (km?.isKeyguardLocked != true) {
                        handleOperatorPresent(context)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    com.ghost.api.GemmaService.instance?.onScreenStateChanged(isInteractive = true)
                    context?.let { ctx ->
                        com.ghost.api.ui.GhostHudDispatcher.bark(
                            context = ctx,
                            glyph = "👋",
                            debounceKey = "unlock_wave",
                            debounceMs = 15_000L,
                            durationMs = 2000L
                        )
                    }
                    handleOperatorPresent(context)
                }
                Intent.ACTION_SCREEN_OFF -> {
                    val now = System.currentTimeMillis()
                    lastScreenOffTime = now
                    com.ghost.api.GemmaService.instance?.onScreenStateChanged(isInteractive = false)
                    if (now - lastLockBarkTime > 180_000L && audioManager?.isMusicActive != true) {
                        lastLockBarkTime = now
                        val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                        val cue = com.ghost.api.logic.ActionFlavorTexts.deviceLockedTts(userTitle)
                        com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PRESENCE, showInChat = false)
                    }
                }
                Intent.ACTION_POWER_CONNECTED -> {
                    lastWarnedBatteryTier = 100
                    val snapshot = getContextSnapshot()
                    val level = snapshot.battery.level
                    // Initialize milestone tier to current level so plugging in at >=30% or >=80% does not fire past milestone barks
                    lastChargedMilestoneTier = when {
                        level >= 80 -> 80
                        level >= 30 -> 30
                        else -> 0
                    }
                    wasCharging = true
                    lastChargingMilestoneTime = System.currentTimeMillis()
                    val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                    val cue = com.ghost.api.logic.ActionFlavorTexts.powerConnectedTts(userTitle)
                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.POWER)
                    com.ghost.api.GemmaService.instance?.refreshNotificationTelemetry()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    wasCharging = false
                    lastWarnedBatteryTier = 100
                    lastChargedMilestoneTier = 0
                    val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                    val cue = com.ghost.api.logic.ActionFlavorTexts.powerDisconnectedTts(userTitle)
                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.POWER)
                    com.ghost.api.GemmaService.instance?.refreshNotificationTelemetry()
                }
                Intent.ACTION_BATTERY_CHANGED -> { 
                    val now = System.currentTimeMillis()
                    val snapshot = getContextSnapshot()
                    val level = snapshot.battery.level
                    if (level != lastReportedBatteryLevel || now - lastBatteryUpdate > 60000L) {
                        lastBatteryUpdate = now
                        lastReportedBatteryLevel = level
                        com.ghost.api.GemmaService.instance?.refreshNotificationTelemetry()
                    }
                    if (snapshot.battery.isCharging) {
                        if (!wasCharging) {
                            wasCharging = true
                            lastChargedMilestoneTier = when {
                                level >= 80 -> 80
                                level >= 30 -> 30
                                else -> 0
                            }
                            lastChargingMilestoneTime = now
                        }
                        if (level in 30..79 && lastChargedMilestoneTier < 30 && (now - lastChargingMilestoneTime > 60_000L)) {
                            lastChargedMilestoneTier = 30
                            lastChargingMilestoneTime = now
                            val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                            val cue = com.ghost.api.logic.ActionFlavorTexts.batteryChargedMilestoneTts(30, userTitle)
                            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.BATTERY)
                        } else if (level in 80..99 && lastChargedMilestoneTier < 80 && (now - lastChargingMilestoneTime > 60_000L)) {
                            lastChargedMilestoneTier = 80
                            lastChargingMilestoneTime = now
                            val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                            val cue = com.ghost.api.logic.ActionFlavorTexts.batteryChargedMilestoneTts(80, userTitle)
                            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.BATTERY)
                        } else if (level == 100 && lastWarnedBatteryTier != 1000 && (now - lastLowBatteryCueTime > 60_000L)) {
                            lastWarnedBatteryTier = 1000
                            lastLowBatteryCueTime = now
                            val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                            val cue = com.ghost.api.logic.ActionFlavorTexts.batteryFullTts(userTitle)
                            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.BATTERY)
                        } else if (level < 99) {
                            lastWarnedBatteryTier = 100
                        }
                    } else {
                        wasCharging = false
                        lastChargedMilestoneTier = 0
                        if (level > 20) {
                            lastWarnedBatteryTier = 100
                        } else {
                            val tierToWarn = when {
                                level in 1..5 && lastWarnedBatteryTier > 5 -> 5
                                level in 6..10 && lastWarnedBatteryTier > 10 -> 10
                                level in 11..15 && lastWarnedBatteryTier > 15 -> 15
                                else -> null
                            }
                            if (tierToWarn != null && (now - lastLowBatteryCueTime > 30000L)) {
                                lastWarnedBatteryTier = tierToWarn
                                lastLowBatteryCueTime = now
                                val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                                val cue = com.ghost.api.logic.ActionFlavorTexts.batteryLowTts(level, userTitle)
                                com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.BATTERY)
                            }
                        }
                    }
                }
                android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE, android.bluetooth.BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    }
                    val now = System.currentTimeMillis()
                    cachedBtConnected = true
                    val resolvedName = resolveBluetoothDeviceName(device) ?: "Bluetooth Device"
                    cachedBtDeviceName = resolvedName
                    if (now - lastAudioOutputEventTime >= 8_000L) {
                        lastAudioOutputEventTime = now
                        val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                        val cue = com.ghost.api.logic.ActionFlavorTexts.bluetoothConnectedTts(resolvedName, userTitle)
                        com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
                    }
                }
                android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE, android.bluetooth.BluetoothDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                    }
                    val now = System.currentTimeMillis()
                    val prevDeviceName = resolveBluetoothDeviceName(device) ?: cachedBtDeviceName
                    cachedBtConnected = false
                    cachedBtDeviceName = null
                    if (now - lastAudioOutputEventTime >= 4_000L) {
                        lastAudioOutputEventTime = now
                        val userTitle = context?.let { com.ghost.api.Constants.getUserTitle(it) } ?: "Operator"
                        val cue = com.ghost.api.logic.ActionFlavorTexts.bluetoothDisconnectedTts(prevDeviceName, userTitle)
                        com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
                    }
                }
                android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, android.bluetooth.BluetoothAdapter.ERROR)
                    if (state == android.bluetooth.BluetoothAdapter.STATE_OFF || state == android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF) {
                        cachedBtConnected = false
                        cachedBtDeviceName = null
                    }
                }
            }
        }
    }

    init {
        // Register sensor listeners for environment data
        registerEnvironmentSensors()

        // Note: startFusionLoop() must be called explicitly by GemmaService after foreground setup
    }

    fun startFusionLoop() {
        if (isClosed || isLoopRunning) return
        isLoopRunning = true

        // Register receiver for critical event-driven updates
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(stateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(stateReceiver, filter)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioDeviceCallback != null) {
            try {
                audioManager?.registerAudioDeviceCallback(audioDeviceCallback, sensorHandler)
            } catch (e: Exception) {
                Timber.w(e, "Failed to register audioDeviceCallback")
            }
        }
        
        Timber.i("🌀 SensorFusion active in Event-Driven mode (Polling disabled)")
    }

    private fun updateIntervals(isInteractive: Boolean) {
        // No-op: Intervals removed to save battery
    }

    /** Trigger a one-shot perception refresh for context-aware inference */
    fun refreshNow() {
        getContextSnapshot()
    }
    
    fun stop() {
        Timber.i("🌀 Stopping SensorFusion loops and releasing listeners...")
        isClosed = true
        isLoopRunning = false

        try {
            context.unregisterReceiver(stateReceiver)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioDeviceCallback != null) {
                try { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) } catch (_: Exception) {}
            }
            scope.cancel()
            sensorListener?.let {
                sensorManager?.unregisterListener(it)
            }
            sensorThread?.quitSafely()
        } catch (e: Exception) {
            Timber.e(e, "Error stopping SensorFusion")
        }
    }


    /**
     * Cleanup all sensor listeners to prevent memory leaks.
     * Call this when the service is destroyed.
     */
    override fun close() {
        if (isClosed) return
        isClosed = true
        scope.cancel() // Stop polling

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioDeviceCallback != null) {
                try { audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback) } catch (_: Exception) {}
            }
            sensorListener?.let { listener ->
                sensorManager?.unregisterListener(listener)
                Timber.d("SensorFusionManager: Unregistered all sensor listeners")
            }
            sensorListener = null
            sensorThread?.quitSafely()
            sensorThread = null
            sensorHandler = null
        } catch (e: Exception) {
            Timber.w(e, "Error during sensor cleanup")
        } finally {
            sensorThread?.quitSafely()
            sensorThread = null
        }
    }

    private fun registerEnvironmentSensors() {
        val sm = sensorManager ?: return

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                when (event.sensor.type) {
                    Sensor.TYPE_AMBIENT_TEMPERATURE -> cachedAmbientTemp = event.values[0]
                    Sensor.TYPE_PRESSURE -> cachedPressure = event.values[0]
                    Sensor.TYPE_RELATIVE_HUMIDITY -> cachedHumidity = event.values[0]
                    Sensor.TYPE_LIGHT -> cachedLight = event.values[0]
                    Sensor.TYPE_ACCELEROMETER -> {
                        val ax = event.values[0]
                        val ay = event.values[1]
                        val az = event.values[2]
                        cachedAccelX = ax
                        cachedAccelY = ay
                        cachedAccelZ = az

                        val magnitude = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
                        val deltaFromGravity = kotlin.math.abs(magnitude - 9.81f)
                        val jerk = kotlin.math.abs(magnitude - prevAccelMagnitude)
                        prevAccelMagnitude = magnitude
                        val now = System.currentTimeMillis()

                        if (deltaFromGravity > 2f) {
                            lastSignificantMotion = now
                        }

                        // 1. Free-Fall ("Falling") Phase Detection:
                        // Near-weightlessness (< 2.8 m/s²) sustained for >= 90ms indicates true free-fall.
                        if (magnitude < 2.8f) {
                            if (freeFallStartMs == 0L) {
                                freeFallStartMs = now
                            } else if (now - freeFallStartMs >= 90L) {
                                isCurrentlyFalling = true
                                lastConfirmedFreeFallMs = now
                            }
                        } else {
                            if (freeFallStartMs > 0L && now - freeFallStartMs >= 75L) {
                                lastConfirmedFreeFallMs = now
                            }
                            freeFallStartMs = 0L
                            if (now - lastConfirmedFreeFallMs > 700L) {
                                isCurrentlyFalling = false
                            }
                        }

                        val diffX = ax - prevAccelAx
                        val diffY = ay - prevAccelAy
                        val diffZ = az - prevAccelAz
                        val isDirectionReversal = (diffX * prevDiffX < -4f) || (diffY * prevDiffY < -4f) || (diffZ * prevDiffZ < -4f)
                        prevDiffX = diffX
                        prevDiffY = diffY
                        prevDiffZ = diffZ
                        prevAccelAx = ax
                        prevAccelAy = ay
                        prevAccelAz = az

                        // 2. Continuous Shaking / Vertigo Reflex ("I think I'm going to be sick...")
                        // Robust rejection of pocket bounce / walking:
                        // Walking vertical bounce is rhythmic and produces deltaFromGravity ~ 10-14 m/s² with unidirectional step spikes.
                        // Deliberate shaking requires violent alternating reversals (deltaFromGravity > 18.5 m/s² and direction reversal)
                        if (deltaFromGravity > 18.5f && isDirectionReversal) {
                            if (now - lastShakeBurstSampleTime > 650L) {
                                continuousShakeStartTime = now
                                continuousShakeHits = 1
                                lastShakeBurstSampleTime = now
                            } else if (now - lastShakeBurstSampleTime >= 80L) {
                                continuousShakeHits++
                                lastShakeBurstSampleTime = now
                                if (continuousShakeHits >= 14 &&
                                    (now - continuousShakeStartTime) >= 2200L &&
                                    (now - lastVertigoBarkTime) > 30_000L
                                ) {
                                    lastVertigoBarkTime = now
                                    continuousShakeHits = 0
                                    primarySpikeTimeMs = 0L
                                    sawReboundDipAfterSpike = false
                                    val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                    val cue = com.ghost.api.logic.ActionFlavorTexts.continuousShakeTts(userTitle)
                                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                                }
                            }
                        } else if (continuousShakeHits > 0 && (now - lastShakeBurstSampleTime > 650L)) {
                            continuousShakeHits = 0
                        }

                        // 3A. Free-Fall -> Impact Transition ("Fallen" vs "Falling"):
                        // A confirmed free-fall phase followed within 650ms by a sharp landing spike (> 28 m/s²).
                        val timeSinceFreeFall = now - lastConfirmedFreeFallMs
                        if (lastConfirmedFreeFallMs > 0L &&
                            timeSinceFreeFall in 1..650L &&
                            magnitude > 28.0f &&
                            jerk > 16.0f &&
                            (now - lastFallenBarkTime) > 15_000L
                        ) {
                            lastFallenBarkTime = now
                            lastImpactBarkTime = now
                            lastConfirmedFreeFallMs = 0L
                            isCurrentlyFalling = false
                            primarySpikeTimeMs = 0L
                            sawReboundDipAfterSpike = false
                            val landedFlat = kotlin.math.abs(az) > 7.5f
                            lastDropLandedFlat = landedFlat
                            if (landedFlat) {
                                fallenFlatStartTimeMs = now
                                fallenEscalationTier = 0
                            } else {
                                fallenFlatStartTimeMs = 0L
                            }
                            val userTitle = com.ghost.api.Constants.getUserTitle(context)
                            val cue = com.ghost.api.logic.ActionFlavorTexts.fallenImpactTts(userTitle, landedFlat)
                            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                        }
                        // 3B. Dual-Spike Collision Reflex ("Ow!" without free-fall):
                        // Prevents single-spike false positives when setting phone down or tapping.
                        // Requires Spike 1 (> 39 m/s² & jerk > 24 m/s²) -> Rebound Dip (< 17 m/s²) -> Spike 2 (> 29 m/s² & jerk > 15 m/s²) within 380ms.
                        else if ((now - lastImpactBarkTime) > 15_000L &&
                                 (now - lastFallenBarkTime) > 15_000L &&
                                 (now - lastVertigoBarkTime) > 10_000L
                        ) {
                            if (primarySpikeTimeMs == 0L || (now - primarySpikeTimeMs) > 400L) {
                                // Look for Primary Spike 1
                                if (magnitude > 39.0f && jerk > 24.0f) {
                                    primarySpikeTimeMs = now
                                    sawReboundDipAfterSpike = false
                                }
                            } else {
                                val elapsedSinceSpike1 = now - primarySpikeTimeMs
                                if (!sawReboundDipAfterSpike) {
                                    // Must pass through a rebound trough (< 17.5 m/s²) after Spike 1
                                    if (magnitude < 17.5f && elapsedSinceSpike1 >= 20L) {
                                        sawReboundDipAfterSpike = true
                                    }
                                } else if (elapsedSinceSpike1 in 40L..380L && magnitude > 29.0f && jerk > 15.0f) {
                                    // Confirmed Secondary Spike 2 after rebound dip!
                                    lastImpactBarkTime = now
                                    primarySpikeTimeMs = 0L
                                    sawReboundDipAfterSpike = false
                                    val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                    val cue = com.ghost.api.logic.ActionFlavorTexts.impactSpikeTts(userTitle)
                                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                                }
                            }
                        }

                        // 4. Fallen Lying Flat Escalation (30s, 2min, 5min) & Upright Pickup Recovery
                        if (fallenFlatStartTimeMs > 0L) {
                            val isUprightOrHeld = kotlin.math.abs(az) < 5.0f && kotlin.math.abs(ay) > 5.5f
                            val isStillFlat = kotlin.math.abs(az) > 7.0f
                            val elapsedFlat = now - fallenFlatStartTimeMs

                            if (isUprightOrHeld && elapsedFlat > 3_000L) {
                                fallenFlatStartTimeMs = 0L
                                fallenEscalationTier = 0
                                val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                val cue = com.ghost.api.logic.ActionFlavorTexts.fallenRecoveredTts(userTitle)
                                com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                            } else if (isStillFlat) {
                                if (elapsedFlat >= 300_000L && fallenEscalationTier < 3) {
                                    fallenEscalationTier = 3
                                    val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                    val cue = com.ghost.api.logic.ActionFlavorTexts.fallenEscalationTts(300, userTitle)
                                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                                } else if (elapsedFlat >= 120_000L && fallenEscalationTier < 2) {
                                    fallenEscalationTier = 2
                                    val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                    val cue = com.ghost.api.logic.ActionFlavorTexts.fallenEscalationTts(120, userTitle)
                                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                                } else if (elapsedFlat >= 30_000L && fallenEscalationTier < 1) {
                                    fallenEscalationTier = 1
                                    val userTitle = com.ghost.api.Constants.getUserTitle(context)
                                    val cue = com.ghost.api.logic.ActionFlavorTexts.fallenEscalationTts(30, userTitle)
                                    com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.MOTION, showInChat = false)
                                }
                            }
                        }
                    }
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

        // Store reference for cleanup
        sensorListener = listener

        // Register each sensor if available (many phones don't have all of these)
        // Audit Fix: Offload sensor events to background thread to prevent UI jank
        val t = android.os.HandlerThread("SensorFusionThread").apply { start() }
        sensorThread = t
        sensorHandler = android.os.Handler(t.looper)

        sm.getDefaultSensor(Sensor.TYPE_AMBIENT_TEMPERATURE)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, sensorHandler)
            Timber.d("Registered ambient temp sensor")
        }
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, sensorHandler)
            Timber.d("Registered pressure sensor")
        }
        sm.getDefaultSensor(Sensor.TYPE_RELATIVE_HUMIDITY)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, sensorHandler)
            Timber.d("Registered humidity sensor")
        }
        sm.getDefaultSensor(Sensor.TYPE_LIGHT)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL, sensorHandler)
            Timber.d("Registered light sensor")
        }
        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI, sensorHandler)
            Timber.d("Registered accelerometer (SENSOR_DELAY_UI for free-fall & dual-spike resolution)")
        }
    }

    /**
     * Get the latest cached snapshot.
     * Performs a lazy refresh of all telemetry fields synchronously.
     */

    fun getContextSnapshot(): DeviceContext {
        // Run synchronous update of all fields
        val base = slowPollState ?: getDefaultContext()
        val refreshed = base.copy(
            timestamp = System.currentTimeMillis(),
            battery = getBatteryState(),
            audio = getAudioState(),
            system = getSystemState(),
            network = getNetworkState(),
            connectivity = getConnectivityState(),
            environment = getEnvironmentState(),
            motion = getMotionState()
        )
        _contextState.value = refreshed
        return refreshed
    }


    private fun getDefaultContext(): DeviceContext {
        val memInfo = ActivityManager.MemoryInfo()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.getMemoryInfo(memInfo)
        val ramTotal = if (memInfo.totalMem > 0) memInfo.totalMem / (1024 * 1024) else 4096L
        val ramAvail = memInfo.availMem / (1024 * 1024)
        val ramUsed = (ramTotal - ramAvail).coerceAtLeast(128L)

        return DeviceContext(
            timestamp = System.currentTimeMillis(),
            battery = BatteryState(100, false, 30f, 4.0f, 0),
            audio = AudioState(false, 10, 5, 5, 5, 15, null),
            system = SystemState(128, 50, ramTotal, ramTotal - ramUsed, (ramUsed * 100 / ramTotal).toInt(), 128f, 64f, 50, 0, 30, Build.MODEL, Build.MANUFACTURER, Build.VERSION.RELEASE),
            network = NetworkState(true, false, null, 0, "Initial"),
            environment = EnvironmentState(null, 35f, 35f, 35f, null, null, null),
            connectivity = ConnectivityState(null, null, null, true, false, null),
            motion = MotionState(null, null, null, false, null, null, null, null)
        )
    }

    // === CONVENIENCE GETTERS ===

    /**
     * Get formatted context string for injection into prompts
     * Using specific digital emojis for each sensor type
     * MUST BE FAST - any blocking here kills the whole response
     */
    fun getContextString(): String {
        return try {
            val ctx = getContextSnapshot()
            SensorTelemetryFormatter.buildContextString(
                ctx = ctx,
                isCurrentlyFalling = isCurrentlyFalling,
                lastFallenBarkTime = lastFallenBarkTime,
                lastImpactBarkTime = lastImpactBarkTime,
                lastVertigoBarkTime = lastVertigoBarkTime
            )
        } catch (e: Exception) {
            Timber.e(e, "CRITICAL: buildContextString failed!")
            "🔋 ??% 🌡️ ??°C\n⚠️ Sensors unavailable: ${e.message}"
        }
    }

    /**
     * Concise formatted telemetry for the system notification shade.
     * Displays:
     * - Machine status: <traffic light> <text> <emoji>
     * - RAM utilization & total memory availability
     * - Flash storage free
     * - Thermals
     * - System uptime
     * Redundant status bar items (Battery level, Wi-Fi, Bluetooth) and orientation are stripped.
     */
    fun getNotificationTelemetryString(machineStatus: String? = null): String {
        return try {
            val ctx = getContextSnapshot()
            SensorTelemetryFormatter.buildNotificationCardString(ctx, machineStatus)
        } catch (e: Exception) {
            "📱 Machine status: ${machineStatus ?: "🟢 Fully operational ✧"}\n🧠 RAM: nominal | ⏱️ Uptime: active"
        }
    }

    
    /**
     * Concise single-line summary for the notification HUD.
     * Format: 🔋 Level | 🌡️ Temp | 🧠 RAM | 💿 Storage
     */
    fun getNotificationSummary(): String {
        val ctx = getContextSnapshot()
        val sb = StringBuilder()

        val battLevel = ctx.battery.level
        val battIcon = when {
            ctx.battery.level > 80 -> "🔋"
            ctx.battery.level > 30 -> "🔋"
            else -> "🪫"
        }
        sb.append("$battIcon $battLevel%")
        if (ctx.battery.isCharging) sb.append("⚡")

        sb.append(" | 🌡️ ${Math.round(ctx.battery.temperature)}°C")
        sb.append(" | 🧠 RAM: ${ctx.system.ramUsedPercent}%")
        sb.append(" | 💿 ${String.format(java.util.Locale.US, "%.1f", ctx.system.storageFreeGB)}GB free")

        return sb.toString()
    }

    companion object {
        fun formatBatteryVerbal(level: Int, isCharging: Boolean): String =
            SensorTelemetryFormatter.formatBatteryVerbal(level, isCharging)

        fun numberToWords(n: Int): String =
            SensorTelemetryFormatter.numberToWords(n)
    }
}
