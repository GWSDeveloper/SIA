package com.example.tools

import android.content.Context
import com.example.provider.SingleToolCall
import java.util.Locale

/**
 * Ultra-fast, English-only Siri-style router for unambiguous single-intent daily device commands:
 * flashlight/torch, Wi-Fi, mobile data, Bluetooth, hotspot, volume, brightness,
 * camera/photo/selfie, media controls, home, and exact installed app launches.
 *
 * Anything non-English, compound, conversational, or question-like returns null and goes
 * straight to the LLM planner.
 */
object FastCommandRouter {

    private val COMPOUND_MARKERS = Regex("""(?i)\b(and|then|also|plus|after that)\b|[,;&]""")

    private val QUESTION_MARKERS = Regex(
        """(?i)\?|\b(what|why|how|when|where|who|which|tell me|explain|search|google|find|news|weather|score|price|remind|reminder|alarm|schedule|note|sms|message|call)\b"""
    )

    private val POLITE_EDGE = Regex("""(?i)\b(please|pls|hey sia|sia|ok|okay|now|quickly|fast)\b""")

    private val NON_ASCII_SCRIPT = Regex("""[\u0900-\u097F]""")

    fun tryRoute(context: Context, rawInput: String): SingleToolCall? {
        val installedLabels = InstalledAppsHelper.getCachedOrLoadLabels(context)
        return tryRouteWithLabels(rawInput, installedLabels)
    }

    fun tryRouteWithLabels(rawInput: String, installedAppLabels: List<String>): SingleToolCall? {
        val raw = rawInput.trim()
        if (raw.isEmpty() || raw.length > 64) return null

        // English-only fast path: Devanagari/Hindi goes to the LLM planner.
        if (NON_ASCII_SCRIPT.containsMatchIn(raw)) return null

        // Never intercept compound or multi-step utterances or questions.
        if (COMPOUND_MARKERS.containsMatchIn(raw)) return null
        if (QUESTION_MARKERS.containsMatchIn(raw)) return null

        val cleaned = raw.lowercase(Locale.ROOT)
            .replace(Regex("""[.!]+$"""), "")
            .replace(POLITE_EDGE, " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (cleaned.isEmpty()) return null

        // Reject common Hinglish verb markers so Hinglish naturally goes to the LLM.
        if (Regex("""\b(khol|kholo|band|kardo|karo|kar|chalu|jala|bujha|roko|bajao|awaz|awaaz|gaana|agla|pichhla|pichla|hai|hain|mera|meri|aur|kya|kaise|kyun|nahi)\b""").containsMatchIn(cleaned)) {
            return null
        }

        // 1. Flashlight / Torch
        routeTorch(cleaned)?.let { return it }

        // 2. Connectivity (Wi-Fi, Mobile Data, Bluetooth, Hotspot)
        routeConnectivity(cleaned)?.let { return it }

        // 3. Camera / Photo / Selfie
        routeCamera(cleaned)?.let { return it }

        // 4. Volume & Brightness
        routeVolume(cleaned)?.let { return it }
        routeBrightness(cleaned)?.let { return it }

        // 5. Media transport controls
        routeMediaControl(cleaned)?.let { return it }

        // 6. Home screen
        if (cleaned in setOf("home", "go home", "home screen", "go to home", "return home")) {
            return SingleToolCall("close_app")
        }

        // 7. System Settings
        if (cleaned in setOf("open settings", "settings", "launch settings")) {
            return SingleToolCall("open_system_settings", mapOf("type" to "general"))
        }
        if (cleaned in setOf("open sound settings", "sound settings")) {
            return SingleToolCall("open_system_settings", mapOf("type" to "sound"))
        }
        if (cleaned in setOf("open display settings", "display settings", "open brightness")) {
            return SingleToolCall("open_system_settings", mapOf("type" to "display"))
        }
        if (cleaned in setOf("open battery settings", "battery settings")) {
            return SingleToolCall("open_system_settings", mapOf("type" to "battery"))
        }

        // 8. Explicit unambiguous installed app launch ("open YouTube", "launch Spotify", etc.)
        routeOpenApp(cleaned, installedAppLabels)?.let { return it }

        return null
    }

    private fun routeTorch(text: String): SingleToolCall? {
        if (!Regex("""\b(torch|flashlight|flash light)\b""").containsMatchIn(text)) return null
        if (text.split(" ").size > 6) return null

        val isOff = Regex("""\b(off|disable|close|stop|shut)\b""").containsMatchIn(text)
        val isOn = Regex("""\b(on|open|enable|start|launch|light)\b""").containsMatchIn(text)
        val isToggle = Regex("""\b(toggle|switch|flip)\b""").containsMatchIn(text)

        return when {
            text in setOf("torch", "flashlight", "flash light") ->
                SingleToolCall("toggle_torch", mapOf("state" to "on"))
            isOff && !isOn -> SingleToolCall("toggle_torch", mapOf("state" to "off"))
            isOn && !isOff -> SingleToolCall("toggle_torch", mapOf("state" to "on"))
            isToggle -> SingleToolCall("toggle_torch", mapOf("state" to "toggle"))
            else -> null
        }
    }

    private fun routeConnectivity(text: String): SingleToolCall? {
        if (text.split(" ").size > 6) return null

        val isOff = Regex("""\b(off|disable|close|stop)\b""").containsMatchIn(text)
        val state = if (isOff) "off" else "on"

        val isWifi = Regex("""\b(wi-fi|wifi)\b""").containsMatchIn(text)
        val isData = Regex("""\b(mobile data|cellular data|cellular|data|internet)\b""").containsMatchIn(text)
        val isBluetooth = Regex("""\bbluetooth\b""").containsMatchIn(text)
        val isHotspot = Regex("""\bhotspot\b""").containsMatchIn(text)

        val hasAction = Regex("""\b(open|turn|switch|enable|disable|toggle|on|off|close|start|stop|settings)\b""").containsMatchIn(text)
        if (!hasAction) return null

        return when {
            isWifi -> SingleToolCall("toggle_wifi", mapOf("state" to state))
            isData -> SingleToolCall("toggle_mobile_data", mapOf("state" to state))
            isBluetooth -> SingleToolCall("toggle_bluetooth", mapOf("state" to state))
            isHotspot -> SingleToolCall("open_system_settings", mapOf("type" to "hotspot"))
            else -> null
        }
    }

    private fun routeCamera(text: String): SingleToolCall? {
        return when (text) {
            "take a selfie", "take selfie", "click a selfie", "click selfie",
            "capture selfie", "open selfie camera", "selfie camera", "selfie",
            "open front camera", "front camera" ->
                SingleToolCall("take_selfie")

            "take a photo", "take photo", "take a picture", "take picture",
            "click a photo", "click photo", "capture photo", "capture a photo",
            "take a pic", "take pic", "snap a photo" ->
                SingleToolCall("take_photo")

            "open camera", "launch camera", "start camera", "camera" ->
                SingleToolCall("open_camera")

            else -> null
        }
    }

    private fun routeVolume(text: String): SingleToolCall? {
        if (text == "mute" || text == "mute volume" || text == "volume mute" || text == "silent") {
            return SingleToolCall("set_volume", mapOf("level" to "0"))
        }
        if (text == "unmute" || text == "unmute volume") {
            return SingleToolCall("adjust_volume", mapOf("direction" to "unmute"))
        }
        if (!Regex("""\b(volume|vol)\b""").containsMatchIn(text)) return null
        if (text.split(" ").size > 7) return null

        val numMatch = Regex("""\b(\d{1,3})\b""").find(text)
        if (numMatch != null) {
            val level = numMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
            return SingleToolCall("set_volume", mapOf("level" to level.toString()))
        }
        return when {
            Regex("""\b(up|increase|raise|higher|louder|boost)\b""").containsMatchIn(text) ->
                SingleToolCall("adjust_volume", mapOf("direction" to "up"))
            Regex("""\b(down|decrease|lower|quieter|softer|reduce)\b""").containsMatchIn(text) ->
                SingleToolCall("adjust_volume", mapOf("direction" to "down"))
            Regex("""\b(max|full|maximum|100)\b""").containsMatchIn(text) ->
                SingleToolCall("set_volume", mapOf("level" to "100"))
            Regex("""\b(min|zero|mute|off|0)\b""").containsMatchIn(text) ->
                SingleToolCall("set_volume", mapOf("level" to "0"))
            else -> null
        }
    }

    private fun routeBrightness(text: String): SingleToolCall? {
        if (!Regex("""\bbrightness\b""").containsMatchIn(text)) return null
        if (text.split(" ").size > 7) return null

        val numMatch = Regex("""\b(\d{1,3})\b""").find(text)
        if (numMatch != null) {
            val level = numMatch.groupValues[1].toIntOrNull()?.coerceIn(5, 100) ?: return null
            return SingleToolCall("set_brightness", mapOf("level" to level.toString()))
        }
        return when {
            Regex("""\b(up|increase|raise|higher|brighter|more)\b""").containsMatchIn(text) ->
                SingleToolCall("adjust_brightness", mapOf("direction" to "up"))
            Regex("""\b(down|decrease|lower|dim|dimmer|reduce|less)\b""").containsMatchIn(text) ->
                SingleToolCall("adjust_brightness", mapOf("direction" to "down"))
            Regex("""\b(max|full|maximum|high|100)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "100"))
            Regex("""\b(min|low|minimum)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "15"))
            Regex("""\b(mid|medium|half|50)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "50"))
            else -> null
        }
    }

    private fun routeMediaControl(text: String): SingleToolCall? {
        return when (text) {
            "pause", "pause music", "pause song", "pause track", "pause playback" ->
                SingleToolCall("pause")
            "stop music", "stop song", "stop track", "stop playback" ->
                SingleToolCall("stop")
            "play", "play music", "resume", "resume music", "resume song", "continue music" ->
                SingleToolCall("play")
            "next", "next song", "next track", "skip", "skip song", "skip track" ->
                SingleToolCall("next")
            "previous", "prev", "previous song", "previous track", "last song", "go back" ->
                SingleToolCall("previous")
            else -> null
        }
    }

    private fun routeOpenApp(text: String, installedAppLabels: List<String>): SingleToolCall? {
        if (installedAppLabels.isEmpty()) return null
        val prefixes = listOf("open ", "launch ", "start ")
        var candidate: String? = null
        for (p in prefixes) {
            if (text.startsWith(p)) {
                candidate = text.removePrefix(p).trim()
                break
            }
        }
        if (candidate.isNullOrBlank()) return null

        candidate = candidate.removePrefix("the ").removeSuffix(" app").trim()
        if (candidate.length < 2 || candidate.split(" ").size > 3) return null
        if (candidate in setOf("it", "this", "that", "app", "settings", "wifi", "wi-fi", "bluetooth", "hotspot", "data", "mobile data", "torch", "flashlight", "camera", "brightness", "volume", "song", "music", "video")) {
            return null
        }

        val matched = InstalledAppsHelper.findMatchingInstalledApp(candidate, installedAppLabels) ?: return null
        return SingleToolCall("open_app", mapOf("app_name" to matched))
    }

    /**
     * Quick check for whether a single tool result is self-contained and needs no follow-up LLM call.
     */
    fun isSelfContainedInstantTool(toolName: String): Boolean {
        return toolName in setOf(
            "toggle_torch",
            "set_volume",
            "adjust_volume",
            "set_brightness",
            "adjust_brightness",
            "open_camera",
            "take_photo",
            "take_selfie",
            "open_app",
            "close_app",
            "vibrate",
            "play",
            "pause",
            "stop",
            "next",
            "previous",
            "stop_listening"
        )
    }
}
