package com.example.tools

import android.content.Context
import com.example.provider.SingleToolCall
import java.util.Locale

/**
 * Ultra-fast deterministic router for unambiguous, single-intent device actions
 * (flashlight, volume, brightness, playback controls, camera, home, exact app launch).
 *
 * Strictly avoids intercepting compound commands, questions, or conversational phrases
 * so complex requests always go to the LLM planner.
 */
object FastCommandRouter {

    private val COMPOUND_MARKERS = Regex(
        """(?i)\b(aur|and|then|phir|fir|uske baad|after that|also|bhi|saath|plus)\b|[,;&]"""
    )

    private val QUESTION_MARKERS = Regex(
        """(?i)\?|\b(kya|kaise|kyun|kyu|kab|kahan|kaun|kitna|kitne|what|why|how|when|where|who|which|tell me|batao|bata|explain|search|google|find|news|weather|score|price|remind|reminder|alarm|schedule|note|sms|message|call|song|gaana play|play song|bajao)\b"""
    )

    private val POLITE_SUFFIXES = listOf(
        "kar dena", "kar do", "kardo", "karo", "kijiye", "krdo", "kr do", "please", "pls", "zara", "bhai", "yaar", "bro", "hey sia", "sia", "ok", "okay", "abhi", "now", "fast", "jaldi"
    )

    fun tryRoute(context: Context, rawInput: String): SingleToolCall? {
        val installedLabels = InstalledAppsHelper.getCachedOrLoadLabels(context)
        return tryRouteWithLabels(rawInput, installedLabels)
    }

    fun tryRouteWithLabels(rawInput: String, installedAppLabels: List<String>): SingleToolCall? {
        val raw = rawInput.trim()
        if (raw.isEmpty() || raw.length > 64) return null

        // Never intercept compound or multi-step utterances
        if (COMPOUND_MARKERS.containsMatchIn(raw)) return null

        // Check Devanagari transliteration for Hindi voice inputs
        val hasDevanagari = raw.any { it in '\u0900'..'\u097F' }
        val normalizedBase = if (hasDevanagari) normalizeDevanagariKeywords(raw) else raw.lowercase(Locale.ROOT)
        val cleaned = normalizedBase
            .replace(Regex("""[.!।]+$"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

        if (cleaned.isEmpty()) return null

        // 1. Flashlight / Torch (highest frequency instant action)
        routeTorch(cleaned)?.let { return it }

        // 2. Simple media playback transport controls (single-intent only)
        routeMediaControl(cleaned)?.let { return it }

        // 3. Volume & brightness with explicit level or keyword
        routeVolume(cleaned)?.let { return it }
        routeBrightness(cleaned)?.let { return it }

        // Reject questions/conversational/other intents before app launch
        if (QUESTION_MARKERS.containsMatchIn(cleaned)) return null

        // 4. Camera / Home
        val stripped = stripFillers(cleaned)
        if (stripped in setOf("camera", "open camera", "camera khol", "camera kholo", "kholo camera", "khol camera", "camera open", "camera chalu", "launch camera")) {
            return SingleToolCall("open_camera")
        }
        if (stripped in setOf("home", "go home", "home screen", "go to home", "home pe jao", "home jao", "close app")) {
            return SingleToolCall("close_app")
        }

        // 5. Explicit unambiguous installed app launch ("open YouTube", "WhatsApp kholo", etc.)
        routeOpenApp(stripped, installedAppLabels)?.let { return it }

        return null
    }

    private fun routeTorch(text: String): SingleToolCall? {
        // Guard against conversational sentences like "aaj mood off hai"
        val mentionsTorch = Regex("""\b(torch|flashlight|flash light|flash)\b""").containsMatchIn(text)
        if (!mentionsTorch) return null
        if (text.split(" ").size > 7) return null
        if (QUESTION_MARKERS.containsMatchIn(text)) return null

        val isOn = Regex("""\b(on|chalu|jala|start|enable|open|khol|jalo|burn|light up)\b""").containsMatchIn(text)
        val isOff = Regex("""\b(off|band|bujha|stop|disable|close|bnd)\b""").containsMatchIn(text)
        val isToggle = Regex("""\b(toggle|switch|flip)\b""").containsMatchIn(text)

        return when {
            isOn && !isOff -> SingleToolCall("toggle_torch", mapOf("state" to "on"))
            isOff && !isOn -> SingleToolCall("toggle_torch", mapOf("state" to "off"))
            isToggle -> SingleToolCall("toggle_torch", mapOf("state" to "toggle"))
            else -> null
        }
    }

    private fun routeVolume(text: String): SingleToolCall? {
        if (!Regex("""\b(volume|vol|awaz|awaaz|sound)\b""").containsMatchIn(text)) return null
        if (text.split(" ").size > 7) return null
        if (Regex("""\b(what|kitna|check|kya|\?)\b""").containsMatchIn(text)) return null

        val numMatch = Regex("""\b(\d{1,3})\b""").find(text)
        if (numMatch != null) {
            val level = numMatch.groupValues[1].toIntOrNull()?.coerceIn(0, 100) ?: return null
            return SingleToolCall("set_volume", mapOf("level" to level.toString()))
        }
        return when {
            Regex("""\b(mute|zero|silent|band|off)\b""").containsMatchIn(text) ->
                SingleToolCall("set_volume", mapOf("level" to "0"))
            Regex("""\b(max|full|100|poora|pura)\b""").containsMatchIn(text) ->
                SingleToolCall("set_volume", mapOf("level" to "100"))
            else -> null
        }
    }

    private fun routeBrightness(text: String): SingleToolCall? {
        if (!Regex("""\b(brightness|roshni|screen light)\b""").containsMatchIn(text)) return null
        if (text.split(" ").size > 7) return null
        if (Regex("""\b(what|kitna|check|kya|\?)\b""").containsMatchIn(text)) return null

        val numMatch = Regex("""\b(\d{1,3})\b""").find(text)
        if (numMatch != null) {
            val level = numMatch.groupValues[1].toIntOrNull()?.coerceIn(5, 100) ?: return null
            return SingleToolCall("set_brightness", mapOf("level" to level.toString()))
        }
        return when {
            Regex("""\b(max|full|high|zyada|zyaada)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "100"))
            Regex("""\b(min|low|kam|dim)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "15"))
            Regex("""\b(medium|mid|half|aadha)\b""").containsMatchIn(text) ->
                SingleToolCall("set_brightness", mapOf("level" to "50"))
            else -> null
        }
    }

    private fun routeMediaControl(text: String): SingleToolCall? {
        val stripped = stripFillers(text)
        return when (stripped) {
            "pause", "pause music", "pause song", "music pause", "gaana pause", "song pause", "gaana roko", "music roko" ->
                SingleToolCall("pause")
            "stop music", "stop song", "music stop", "music band", "gaana band", "song stop" ->
                SingleToolCall("stop")
            "resume", "resume music", "resume song", "continue music", "play music", "gaana chalu", "music chalu" ->
                SingleToolCall("play")
            "next", "next song", "next track", "skip", "skip song", "agla gaana", "agla song", "next gaana" ->
                SingleToolCall("next")
            "previous", "prev", "previous song", "previous track", "last song", "pichhla gaana", "pichla gaana", "prev song" ->
                SingleToolCall("previous")
            else -> null
        }
    }

    private fun routeOpenApp(stripped: String, installedAppLabels: List<String>): SingleToolCall? {
        if (installedAppLabels.isEmpty()) return null
        val prefixes = listOf("open ", "launch ", "start ", "khol ", "kholo ", "chalu ")
        val suffixes = listOf(" open", " khol", " kholo", " launch", " start", " chalu", " app")

        var candidate: String? = null
        for (p in prefixes) {
            if (stripped.startsWith(p)) {
                candidate = stripped.removePrefix(p).trim()
                break
            }
        }
        if (candidate == null) {
            for (s in suffixes) {
                if (stripped.endsWith(s)) {
                    candidate = stripped.removeSuffix(s).trim()
                    break
                }
            }
        }
        if (candidate.isNullOrBlank()) return null

        // Strip trailing " app" etc. and guard against generic words like "kardo" / "it"
        candidate = candidate.removeSuffix(" app").removeSuffix(" please").trim()
        if (candidate.length < 2 || candidate.split(" ").size > 3) return null
        if (candidate in setOf("it", "this", "that", "kardo", "kar", "do", "app", "settings", "wifi", "bluetooth", "hotspot", "data", "song", "music", "gaana", "video")) {
            return null
        }

        val matched = InstalledAppsHelper.findMatchingInstalledApp(candidate, installedAppLabels) ?: return null
        return SingleToolCall("open_app", mapOf("app_name" to matched))
    }

    private fun stripFillers(text: String): String {
        var s = " $text "
        for (filler in POLITE_SUFFIXES) {
            s = s.replace(" $filler ", " ")
        }
        return s.replace(Regex("""\s+"""), " ").trim()
    }

    private fun normalizeDevanagariKeywords(input: String): String {
        return input
            .replace("टॉर्च", "torch")
            .replace("टार्च", "torch")
            .replace("फ्लैशलाइट", "flashlight")
            .replace("फ्लैश", "flash")
            .replace("लाइट", "torch")
            .replace("ऑन", "on")
            .replace("चालू", "on")
            .replace("जला", "on")
            .replace("जालो", "on")
            .replace("ऑफ", "off")
            .replace("बंद", "off")
            .replace("बुझा", "off")
            .replace("वॉल्यूम", "volume")
            .replace("आवाज़", "volume")
            .replace("आवाज", "volume")
            .replace("ब्राइटनेस", "brightness")
            .replace("रोशनी", "brightness")
            .replace("कैमरा", "camera")
            .replace("खोलो", "kholo")
            .replace("खोल", "khol")
            .replace("ओपन", "open")
            .replace("कर दो", "kardo")
            .replace("करदो", "kardo")
            .replace("कर देना", "kardo")
            .replace("रोको", "roko")
            .replace("पॉज", "pause")
            .replace("पॉज़", "pause")
            .replace("अगला", "next")
            .replace("पिछला", "previous")
            .replace("गाना", "gaana")
            .replace("म्यूजिक", "music")
            .replace("होम", "home")
            .replace("यूट्यूब", "youtube")
            .replace("व्हाट्सएप", "whatsapp")
            .replace("इंस्टाग्राम", "instagram")
            .replace("स्पॉटिफाई", "spotify")
            .lowercase(Locale.ROOT)
    }

    /**
     * Quick check for whether a single tool result is self-contained and needs no follow-up LLM call.
     */
    fun isSelfContainedInstantTool(toolName: String): Boolean {
        return toolName in setOf(
            "toggle_torch",
            "set_volume",
            "set_brightness",
            "open_camera",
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
