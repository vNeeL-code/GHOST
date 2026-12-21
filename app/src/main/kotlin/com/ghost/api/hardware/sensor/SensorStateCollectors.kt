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


// === BATTERY (HER BODY) ===

internal fun SensorFusionManager.getBatteryState(): BatteryState {
    return try {
        val bm = batteryManager ?: return BatteryState(-1, false, 0f, 0f, 0)
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))

        // Level (0-100) with fallback for OEM capacity anomalies
        val propLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val rawLevel = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val stickyLevel = if (rawLevel >= 0 && scale > 0) (rawLevel * 100) / scale else -1
        val level = if (propLevel in 1..100) propLevel else if (stickyLevel in 0..100) stickyLevel else propLevel

        // Charging status
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = plugged == BatteryManager.BATTERY_PLUGGED_AC ||
                         plugged == BatteryManager.BATTERY_PLUGGED_USB ||
                         plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS ||
                         status == BatteryManager.BATTERY_STATUS_CHARGING ||
                         status == BatteryManager.BATTERY_STATUS_FULL

        // TEMPERATURE - This is HER body temperature, not ambient!
        // Returns tenths of a degree Celsius (e.g., 295 = 29.5°C)
        val tempRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250) ?: 250
        val temperature = tempRaw / 10f

        // Voltage in millivolts, convert to volts
        val voltageRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 3700) ?: 3700
        val voltage = voltageRaw / 1000f

        // Current draw in microamps (negative = discharging)
        val currentNow = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) / 1000 // to mA

        BatteryState(
            level = level,
            isCharging = isCharging,
            temperature = temperature,
            voltage = voltage,
            currentNow = currentNow
        )
    } catch (e: Exception) {
        Timber.e(e, "Battery read failed")
        BatteryState(-1, false, 0f, 0f, 0)
    }
}

// === AUDIO ===

internal fun SensorFusionManager.getAudioState(): AudioState {
    return try {
        val isMusicActive = audioManager?.isMusicActive ?: false

        // All volume channels
        val volMedia = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        val volRinger = audioManager?.getStreamVolume(AudioManager.STREAM_RING) ?: 0
        val volAlarm = audioManager?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 0
        val volNotif = audioManager?.getStreamVolume(AudioManager.STREAM_NOTIFICATION) ?: 0
        val maxMedia = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15

        val nowPlaying = getNowPlaying()

        AudioState(
            isMusicActive = isMusicActive,
            volumeMedia = volMedia,
            volumeRinger = volRinger,
            volumeAlarm = volAlarm,
            volumeNotification = volNotif,
            maxVolumeMedia = maxMedia,
            nowPlaying = nowPlaying
        )
    } catch (e: Exception) {
        Timber.e(e, "Audio read failed")
        AudioState(false, 0, 0, 0, 0, 15, null)
    }
}

// === SYSTEM STATE ===

internal fun SensorFusionManager.getSystemState(): SystemState {
    return try {
        // Brightness (0-255)
        val brightness = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) { 128 }
        val brightnessPercent = (brightness * 100) / 255

        // RAM
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val ramTotalMB = if (memInfo.totalMem > 0) memInfo.totalMem / (1024 * 1024) else 1
        val ramAvailableMB = memInfo.availMem / (1024 * 1024)
        val ramUsedPercent = (((ramTotalMB - ramAvailableMB) * 100 / ramTotalMB).toInt()).coerceIn(0, 100)

        // Storage
        val stat = StatFs(Environment.getDataDirectory().path)
        val storageTotalGB = (stat.blockSizeLong * stat.blockCountLong) / (1024f * 1024f * 1024f)
        val storageFreeGB = (stat.blockSizeLong * stat.availableBlocksLong) / (1024f * 1024f * 1024f)
        val storageUsedPercent = (((storageTotalGB - storageFreeGB) / storageTotalGB) * 100).toInt()

        if (storageFreeGB < 2.0f) {
            wasStorageLow = true
        } else if (wasStorageLow && storageFreeGB > 5.0f) {
            wasStorageLow = false
            val userTitle = com.ghost.api.Constants.getUserTitle(context)
            val cue = com.ghost.api.logic.ActionFlavorTexts.storageRecoveredTts(userTitle)
            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
        }

        // Uptime
        val uptimeMs = SystemClock.elapsedRealtime()
        val uptimeMinutes = uptimeMs / (1000 * 60)

        // Screen timeout
        val screenTimeoutMs = try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_OFF_TIMEOUT)
        } catch (e: Exception) { 30000 }
        val screenTimeoutSec = screenTimeoutMs / 1000

        SystemState(
            brightness = brightness,
            brightnessPercent = brightnessPercent,
            ramTotalMB = ramTotalMB,
            ramAvailableMB = ramAvailableMB,
            ramUsedPercent = ramUsedPercent,
            storageTotalGB = storageTotalGB,
            storageFreeGB = storageFreeGB,
            storageUsedPercent = storageUsedPercent,
            uptimeMinutes = uptimeMinutes,
            screenTimeoutSec = screenTimeoutSec,
            model = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            osVersion = Build.VERSION.RELEASE
        )
    } catch (e: Exception) {
        Timber.e(e, "System state read failed")
        SystemState(128, 50, 0, 0, 0, 0f, 0f, 0, 0, 30, Build.MODEL, Build.MANUFACTURER, Build.VERSION.RELEASE)
    }
}

// === NETWORK ===

internal fun SensorFusionManager.getNetworkState(): NetworkState {
    return try {
        val cm = connectivityManager ?: return NetworkState(false, false, null, 0, "None")
        val wm = wifiManager ?: return NetworkState(false, false, null, 0, "None")
        val activeNetwork = cm.activeNetwork
        val capabilities = cm.getNetworkCapabilities(activeNetwork)

        // Audit 4.1: NET_CAPABILITY_VALIDATED ensures the internet is ACTUALLY reachable
        val isOnline = capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                       capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        val isWifi = capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val isCell = capabilities?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) == true

        val type = when {
            isWifi -> "WiFi"
            isCell -> "Cell"
            isOnline -> "Ethernet"
            else -> "None"
        }

        // Modern SSID retrieval (if available/permitted)
        var ssid: String? = null
        if (isWifi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // On Q+, SSID is often redacted unless specific permissions are granted.
            // We'll try to get it from NetworkCapabilities if possible.
            // For now, fall back to WifiManager but with sanity checks.
        }

        @Suppress("DEPRECATION")
        val wifiInfo = wm.connectionInfo
        val wifiConnected = isWifi && (wifiInfo != null && wifiInfo.networkId != -1)
        ssid = if (wifiConnected) {
            wifiInfo.ssid?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" } ?: "Connected"
        } else null

        // Wi-Fi Reconnect & Drop Detection (Debounced)
        val prevWifi = lastWifiConnected
        lastWifiConnected = wifiConnected
        val now = System.currentTimeMillis()
        if (prevWifi != null && prevWifi != wifiConnected && (now - lastWifiBarkTime > 15_000L)) {
            lastWifiBarkTime = now
            val userTitle = com.ghost.api.Constants.getUserTitle(context)
            val cue = if (wifiConnected) {
                com.ghost.api.logic.ActionFlavorTexts.wifiConnectedTts(userTitle)
            } else {
                com.ghost.api.logic.ActionFlavorTexts.wifiDisconnectedTts(userTitle)
            }
            com.ghost.api.GemmaService.instance?.processDeviceStatusCue(cue, category = com.ghost.api.logic.CueCategory.PERIPHERALS, showInChat = false)
        }

        // Signal strength as percentage (0-100)
        val signalPercent = if (wifiConnected) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                wm.calculateSignalLevel(wifiInfo.rssi) * 100 / 4
            } else {
                @Suppress("DEPRECATION")
                WifiManager.calculateSignalLevel(wifiInfo.rssi, 100)
            }
        } else 0

        val isAirplaneMode = try {
            android.provider.Settings.Global.getInt(
                context.contentResolver,
                android.provider.Settings.Global.AIRPLANE_MODE_ON,
                0
            ) != 0
        } catch (e: Exception) { false }

        NetworkState(
            isOnline = isOnline,
            wifiConnected = wifiConnected,
            wifiSsid = ssid,
            wifiSignalPercent = signalPercent,
            type = type,
            isAirplaneMode = isAirplaneMode
        )
    } catch (e: Exception) {
        Timber.e(e, "Network state read failed")
        NetworkState(false, false, null, 0, "Error")
    }
}

// === ENVIRONMENT (AMBIENT + THERMAL ZONES) ===

internal fun SensorFusionManager.getEnvironmentState(): EnvironmentState {
    var cpuTemps: FloatArray? = null
    var gpuTemps: FloatArray? = null
    var skinTemps: FloatArray? = null

    if (canUseHardwareProperties && hardwarePropertiesManager != null) {
        try {
            cpuTemps = hardwarePropertiesManager.getDeviceTemperatures(
                HardwarePropertiesManager.DEVICE_TEMPERATURE_CPU,
                HardwarePropertiesManager.TEMPERATURE_CURRENT
            )
            gpuTemps = hardwarePropertiesManager.getDeviceTemperatures(
                HardwarePropertiesManager.DEVICE_TEMPERATURE_GPU,
                HardwarePropertiesManager.TEMPERATURE_CURRENT
            )
            skinTemps = hardwarePropertiesManager.getDeviceTemperatures(
                HardwarePropertiesManager.DEVICE_TEMPERATURE_SKIN,
                HardwarePropertiesManager.TEMPERATURE_CURRENT
            )
        } catch (e: SecurityException) {
            canUseHardwareProperties = false
            Timber.d("HardwarePropertiesManager not accessible without system privileges — using sysfs thermal zones.")
        } catch (e: Exception) {
            Timber.d("HardwarePropertiesManager read skipped: ${e.message}")
        }
    }

    return EnvironmentState(
        ambientTemp = cachedAmbientTemp,
        cpuTemp = cpuTemps?.firstOrNull()
            ?: readThermalZoneByType("cpu", "soc", "tsens")
            ?: com.ghost.api.Constants.readMaxSocThermalCelsius(),
        gpuTemp = gpuTemps?.firstOrNull()
            ?: readThermalZoneByType("gpu"),
        skinTemp = skinTemps?.firstOrNull()
            ?: readThermalZoneByType("skin", "quiet", "xo"),
        pressure = cachedPressure,
        humidity = cachedHumidity,
        light = cachedLight
    )
}

/**
 * Scans `/sys/class/thermal/thermal_zone*` for a zone whose `type` matches one of [keywords]
 * and returns the peak valid temperature in Celsius, or null if unavailable.
 */
internal fun SensorFusionManager.readThermalZoneByType(vararg keywords: String): Float? {
    return try {
        val dir = File(com.ghost.api.Constants.THERMAL_SYSFS_DIR)
        val zones = dir.listFiles { file -> file.isDirectory && file.name.startsWith("thermal_zone") }
            ?: return null
        var best: Float? = null
        for (zone in zones) {
            val typeFile = File(zone, "type")
            val tempFile = File(zone, "temp")
            if (!typeFile.exists() || !tempFile.exists() || !tempFile.canRead()) continue
            val typeStr = try { typeFile.readText().trim().lowercase() } catch (_: Exception) { continue }
            if (keywords.none { typeStr.contains(it) }) continue
            val raw = try { tempFile.readText().trim().toIntOrNull() } catch (_: Exception) { null } ?: continue
            val tempC = if (raw > 1000) raw / 1000f else raw.toFloat()
            if (tempC in 10f..115f && (best == null || tempC > best)) {
                best = tempC
            }
        }
        best
    } catch (e: Exception) {
        null
    }
}

// === CONNECTIVITY (CELL + BLUETOOTH) ===
// NOTE: These reads must be FAST and non-blocking to avoid timeouts!

@android.annotation.SuppressLint("MissingPermission")
internal fun SensorFusionManager.getConnectivityState(): ConnectivityState {
    // Quick fail - return defaults if anything takes too long
    return try {
        var cellSignalPercent: Int? = null
        var cellType: String? = null
        var carrierName: String? = null
        var btEnabled = false
        var btConnected = false
        var btDeviceName: String? = null

        // Cell - only try if we have the manager
        try {
            telephonyManager?.let { tm ->
                carrierName = tm.networkOperatorName?.takeIf { it.isNotEmpty() }
                cellType = try {
                    when (tm.dataNetworkType) {
                        TelephonyManager.NETWORK_TYPE_NR -> "5G"
                        TelephonyManager.NETWORK_TYPE_LTE -> "LTE"
                        TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
                        TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA -> "3G+"
                        TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                        TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                        else -> null
                    }
                } catch (e: Exception) { null }

                // Signal - skip if it might block
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    try {
                        tm.signalStrength?.let { ss ->
                            cellSignalPercent = (ss.level * 25).coerceIn(0, 100)
                        }
                    } catch (e: Exception) { /* skip */ }
                }
            }
        } catch (e: Exception) {
            Timber.w("Cell read failed: ${e.message}")
        }

        // Bluetooth - check connection status
        try {
            bluetoothManager?.adapter?.let { adapter ->
                btEnabled = adapter.isEnabled
                if (btEnabled) {
                    if (cachedBtConnected) {
                        btConnected = true
                        btDeviceName = cachedBtDeviceName
                    } else {
                        try {
                            val gattDevices = bluetoothManager.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT)
                            if (gattDevices.isNotEmpty()) {
                                btConnected = true
                                btDeviceName = resolveBluetoothDeviceName(gattDevices[0]) ?: "Bluetooth Device"
                            }
                        } catch (e: SecurityException) {
                            // Missing BLUETOOTH_CONNECT runtime permission on Android 12+
                        }
                    }
                } else {
                    cachedBtConnected = false
                    cachedBtDeviceName = null
                }
            }
        } catch (t: Throwable) {
            Timber.w("BT read failed: ${t.message}")
        }

        ConnectivityState(cellSignalPercent, cellType, carrierName, btEnabled, btConnected, btDeviceName)
    } catch (e: Exception) {
        Timber.e(e, "Connectivity state failed completely")
        ConnectivityState(null, null, null, false, false, null)
    }
}

// === MOTION (ACCELEROMETER + LOCATION) ===
// NOTE: Location reads can block! Keep this fast.

internal fun SensorFusionManager.getMotionState(): MotionState {
    return try {
        // Orientation from cached accelerometer (instant - no blocking)
        val orientation = try {
            cachedAccelX?.let { x ->
                cachedAccelY?.let { y ->
                    cachedAccelZ?.let { z ->
                        when {
                            kotlin.math.abs(z) > 8f -> "flat"
                            kotlin.math.abs(y) > kotlin.math.abs(x) && y > 0 -> "portrait"
                            kotlin.math.abs(y) > kotlin.math.abs(x) && y < 0 -> "portrait-up"
                            kotlin.math.abs(x) > kotlin.math.abs(y) -> "landscape"
                            else -> null
                        }
                    }
                }
            }
        } catch (e: Exception) { null }

        // Is device moving? (from cached significant motion)
        val isMoving = (System.currentTimeMillis() - lastSignificantMotion) < 5000

        // Location - SKIP for now to avoid blocking
        // TODO: Read location asynchronously and cache it
        var lastLat: Double? = null
        var lastLon: Double? = null
        var locationAgeMin: Int? = null

        // Only try location if we're not in a hurry (disabled for now)
        // This was causing timeouts on some devices
        /*
        try {
            locationManager?.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)?.let { loc ->
                lastLat = loc.latitude
                lastLon = loc.longitude
                locationAgeMin = ((System.currentTimeMillis() - loc.time) / 60000).toInt()
            }
        } catch (e: Exception) { }
        */

        MotionState(
            accelerometerX = cachedAccelX,
            accelerometerY = cachedAccelY,
            accelerometerZ = cachedAccelZ,
            isMoving = isMoving,
            orientation = orientation,
            lastLocationLat = lastLat,
            lastLocationLon = lastLon,
            locationAgeMinutes = locationAgeMin
        )
    } catch (e: Exception) {
        Timber.e(e, "Motion state read failed")
        MotionState(null, null, null, false, null, null, null, null)
    }
}

// === MEDIA SESSION ===

internal fun SensorFusionManager.getNowPlaying(): NowPlayingInfo? {
    return try {
        val msm = mediaSessionManager ?: return null

        val listenerComponent = ComponentName(context, GemmaNotificationListener::class.java)
        val controllers: List<MediaController> = try {
            msm.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            Timber.w("MediaSession access denied - NotificationListener not enabled?")
            return NowPlayingInfo("Unknown", "No Permission", null, "System", false)
        }

        // Prefer the actively-playing controller; fall back to first with metadata
        var fallback: NowPlayingInfo? = null
        for (controller in controllers) {
            val metadata = controller.metadata ?: continue
            val playbackState = controller.playbackState

            val title = metadata.getString(android.media.MediaMetadata.METADATA_KEY_TITLE)
                ?: metadata.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
                ?: continue

            val artist = metadata.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: metadata.getString(android.media.MediaMetadata.METADATA_KEY_AUTHOR)

            val album = metadata.getString(android.media.MediaMetadata.METADATA_KEY_ALBUM)

            val isPlaying = when (playbackState?.state) {
                PlaybackState.STATE_PLAYING,
                PlaybackState.STATE_BUFFERING,
                PlaybackState.STATE_FAST_FORWARDING,
                PlaybackState.STATE_REWINDING -> true
                else -> false
            }

            val appName = try {
                val pm = context.packageManager
                val appInfo = pm.getApplicationInfo(controller.packageName, 0)
                pm.getApplicationLabel(appInfo).toString()
            } catch (e: Exception) {
                controller.packageName.split('.').lastOrNull() ?: "Unknown"
            }

            val info = NowPlayingInfo(
                title = title,
                artist = artist,
                album = album,
                app = appName,
                isPlaying = isPlaying
            )
            if (isPlaying) return info          // Playing → return immediately
            if (fallback == null) fallback = info // Remember first paused/stopped entry
        }
        fallback  // Return paused track if nothing is actively playing
    } catch (e: Exception) {
        Timber.w(e, "Failed to get now playing info")
        NowPlayingInfo("Error", e.message, null, "System", false)
    }
}

