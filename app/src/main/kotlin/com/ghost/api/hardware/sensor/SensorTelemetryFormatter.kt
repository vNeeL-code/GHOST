package com.ghost.api.hardware

object SensorTelemetryFormatter {
    fun buildNotificationCardString(ctx: DeviceContext, machineStatus: String?): String {
        val sb = StringBuilder()
        val status = machineStatus ?: "🟢 Fully operational ✧"
        sb.append("📱 Machine status: $status\n")

        val ramUsed = ctx.system.ramUsedPercent
        val ramAvailGB = String.format(java.util.Locale.US, "%.1f", ctx.system.ramAvailableMB / 1024.0)
        val storageGB = String.format(java.util.Locale.US, "%.1f", ctx.system.storageFreeGB)
        val temp = Math.round(ctx.battery.temperature)
        sb.append("🧠 RAM: $ramUsed% (${ramAvailGB}GB free) | 💽 ${storageGB}GB free | 🌡️ ${temp}°C\n")

        val hours = ctx.system.uptimeMinutes / 60
        val mins = ctx.system.uptimeMinutes % 60
        sb.append("⏱️ Uptime: ${hours}h${mins}m")
        return sb.toString()
    }

    fun buildContextString(
        ctx: DeviceContext,
        isCurrentlyFalling: Boolean = false,
        lastFallenBarkTime: Long = 0L,
        lastImpactBarkTime: Long = 0L,
        lastVertigoBarkTime: Long = 0L
    ): String {
        val sb = StringBuilder()

        // --- ROW 1: POWER & THERMALS (Vital Signs) ---
        val battLevel = ctx.battery.level
        val verbalBattery = formatBatteryVerbal(battLevel, ctx.battery.isCharging)
        sb.append("Battery: $verbalBattery\n")
        sb.append("Thermals: ${Math.round(ctx.battery.temperature)}°C nominal | RAM: ${ctx.system.ramUsedPercent}% utilized | Storage: ${String.format(java.util.Locale.US, "%.1f", ctx.system.storageFreeGB)}GB free\n")

        // --- ROW 2: ENVIRONMENT ---
        val env = ctx.environment
        val envParts = mutableListOf<String>()
        env.ambientTemp?.let { envParts.add("🌤️ ${String.format(java.util.Locale.US, "%.1f", it)}°C") }
        env.pressure?.let { envParts.add("🎈 ${it.toInt()}hPa") }
        env.light?.let { envParts.add("💡 ${it.toInt()}lx") }
        if (envParts.isNotEmpty()) {
            sb.append(envParts.joinToString(" | ") + "\n")
        }

        // --- ROW 3: NETWORK & CONNECTIVITY ---
        val netParts = mutableListOf<String>()
        if (ctx.network.isAirplaneMode) {
            if (ctx.network.isOnline) {
                netParts.add("✈️ Airplane Mode (WiFi Active: ${ctx.network.wifiSsid ?: "Connected"})")
            } else {
                netParts.add("✈️ Airplane Mode (Offline)")
            }
        } else if (!ctx.network.isOnline) {
            netParts.add("📵 Offline")
        } else {
            if (ctx.network.wifiConnected) {
                val signal = "${ctx.network.wifiSignalPercent}%"
                netParts.add("📶 ${ctx.network.wifiSsid ?: "WiFi"} ($signal)")
            } else if (ctx.connectivity.cellType != null) {
                val signal = ctx.connectivity.cellSignalPercent?.let { " $it%" } ?: ""
                netParts.add("📱 ${ctx.connectivity.cellType}$signal")
            } else {
                netParts.add("🌐 ${ctx.network.type}")
            }
        }

        if (ctx.connectivity.bluetoothEnabled) {
            val btText = if (ctx.connectivity.bluetoothConnected) {
                "🔵 ${ctx.connectivity.bluetoothDeviceName ?: "Connected"}"
            } else "🔵 On"
            netParts.add(btText)
        }

        if (netParts.isNotEmpty()) {
            sb.append(netParts.joinToString(" | ") + "\n")
        }

        // --- ROW 4: MEDIA & MOTION (Contextual) ---
        ctx.audio.nowPlaying?.let { np ->
            if (np.isPlaying || np.title != "Unknown") {
                val icon = if (np.isPlaying) "🎵" else "⏸"
                val artist = if (np.artist != null) " - ${np.artist}" else ""
                sb.append("$icon ${np.title.take(30)}$artist\n")
            }
        }

        val motionParts = mutableListOf<String>()
        ctx.motion.orientation?.let { motionParts.add("📐 $it") }
        if (isCurrentlyFalling) {
            motionParts.add("🪂 FALLING (Free-fall weightlessness)")
        } else if (ctx.motion.isMoving) {
            motionParts.add("🏃 Moving")
        }
        val nowMs = System.currentTimeMillis()
        if (lastFallenBarkTime > 0L && nowMs - lastFallenBarkTime < 60_000L) {
            val postureNow = if (ctx.motion.orientation == "flat") "still lying flat after fall" else "picked back up (${ctx.motion.orientation ?: "held"})"
            motionParts.add("🪂💥 FALLEN / DROPPED (${(nowMs - lastFallenBarkTime) / 1000}s ago · $postureNow)")
        } else if (lastImpactBarkTime > 0L && nowMs - lastImpactBarkTime < 60_000L) {
            motionParts.add("💥 Dual-Spike Chassis Impact (${(nowMs - lastImpactBarkTime) / 1000}s ago)")
        }
        if (lastVertigoBarkTime > 0L && nowMs - lastVertigoBarkTime < 60_000L) {
            motionParts.add("🌀 Shaken/Vertigo (${(nowMs - lastVertigoBarkTime) / 1000}s ago)")
        }

        if (motionParts.isNotEmpty()) {
            sb.append(motionParts.joinToString(" | ") + "\n")
        }

        // --- ROW 5: SYSTEM & LOCATION ---
        val hours = ctx.system.uptimeMinutes / 60
        val mins = ctx.system.uptimeMinutes % 60
        sb.append("⏱️ ${hours}h${mins}m")

        ctx.motion.lastLocationLat?.let { lat ->
            ctx.motion.lastLocationLon?.let { lon ->
                val age = ctx.motion.locationAgeMinutes ?: 999
                if (age < 60) {
                    sb.append(" | 📍 ${String.format("%.4f", lat)}, ${String.format("%.4f", lon)}")
                    if (age > 5) sb.append(" (${age}m ago)")
                }
            }
        }

        return sb.toString().trim()
    }

    /**
     * Converts raw battery percentage into explicit spelled-out words,
     * verbal qualitative ranges, and anti-hallucination semantic guards for LLM sensory perception.
     */
    fun formatBatteryVerbal(level: Int, isCharging: Boolean): String {
        if (level !in 0..100) return "Unknown level"

        val verbalBucket = when {
            isCharging && level >= 95 -> "full (charging)"
            level >= 95 -> "full"
            level >= 70 -> "high"
            level >= 30 -> "medium"
            level >= 16 -> "low"
            else -> "critical low"
        }

        val spelledOutNumber = numberToWords(level)
        val chargingWord = if (isCharging) "charging" else "on battery"
        val panicGuard = if (level >= 20 && !isCharging) " · nominal, not on fumes" else ""

        return "$spelledOutNumber percent ($level% · $verbalBucket · $chargingWord$panicGuard)"
    }

    fun numberToWords(n: Int): String {
        if (n == 100) return "one hundred"
        if (n <= 0) return "zero"
        val units = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"
        )
        val tens = arrayOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
        return when {
            n < 20 -> units[n]
            n < 100 -> {
                val t = tens[n / 10]
                val u = n % 10
                if (u == 0) t else "$t-$u"
            }
            else -> "$n"
        }
    }
}
