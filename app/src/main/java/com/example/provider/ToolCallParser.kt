package com.example.provider

import org.json.JSONArray
import org.json.JSONObject

/**
 * Parses the text-based tool protocol used as a fallback when a provider does not
 * return native function/tool calls.
 *
 * Uses balanced JSON scanning so nested braces inside strings are preserved,
 * accepts common parameter aliases (params/arguments/parameters/args/input),
 * handles flat {"tool":"...","key":"val"} shapes, and cleans trailing commas.
 */
object ToolCallParser {
    private val STATUS_MARKER = Regex("""(?i)\[\[SIA_STATUS:(CONTINUE|FINAL)\]\]""")
    private val FENCED_BLOCK = Regex("""(?is)```(?:tool_calls|tools|tool_call|tool|json)?\s*(.*?)\s*```""")
    private val TRAILING_COMMA = Regex(""",\s*([}\]])""")

    fun parse(rawText: String): LlmCallResult {
        val directive = if (STATUS_MARKER.find(rawText)?.groupValues?.getOrNull(1)?.equals("CONTINUE", true) == true) {
            TurnDirective.CONTINUE
        } else {
            TurnDirective.FINAL
        }
        val sourceText = rawText.replace(STATUS_MARKER, "").trim()
        val calls = mutableListOf<SingleToolCall>()
        val removedRanges = mutableListOf<IntRange>()

        for (match in FENCED_BLOCK.findAll(sourceText)) {
            val body = match.groupValues[1].trim()
            val parsed = parseJsonPayload(body)
            val header = match.value.substringBefore("\n").lowercase()
            val isToolProtocolBlock = header.startsWith("```tool_calls") ||
                header.startsWith("```tool_call") ||
                header.startsWith("```tools") ||
                header.startsWith("```tool")

            if (parsed.isNotEmpty()) calls.addAll(parsed)

            // Never expose malformed or empty tool protocol blocks to the chat UI.
            if (parsed.isNotEmpty() || isToolProtocolBlock) {
                removedRanges.add(match.range)
            }
        }

        // Some providers omit fences; scan balanced JSON objects/arrays.
        var i = 0
        while (i < sourceText.length) {
            val c = sourceText[i]
            if (c != '{' && c != '[') {
                i++
                continue
            }
            val end = findJsonEnd(sourceText, i)
            if (end < 0) {
                i++
                continue
            }
            val candidate = sourceText.substring(i, end + 1)
            val parsed = parseJsonPayload(candidate)
            if (parsed.isNotEmpty()) {
                calls.addAll(parsed)
                removedRanges.add(i..end)
                i = end + 1
            } else {
                i++
            }
        }

        val deduped = calls.distinctBy { it.toolName + "|" + it.toolParams.toSortedMap() }
        val cleaned = buildString {
            var cursor = 0
            for (range in removedRanges.sortedBy { it.first }) {
                if (range.first < cursor) continue
                append(sourceText.substring(cursor, range.first))
                cursor = range.last + 1
            }
            if (cursor < sourceText.length) append(sourceText.substring(cursor))
        }.trim()

        val cleanReply = cleaned.replace(Regex("\\n{3,}"), "\n\n").trim()
        val rawLower = rawText.lowercase()
        val containedToolProtocol = rawLower.contains("```tool_calls") ||
            rawLower.contains("```tool_call") ||
            rawLower.contains("```tools") ||
            rawLower.contains("```tool")

        return LlmCallResult(
            textReply = if (deduped.isEmpty() && cleanReply.isBlank() && containedToolProtocol) {
                "I couldn't form a valid action request. Please try again."
            } else {
                cleanReply
            },
            toolCalls = deduped,
            directive = directive
        )
    }

    private fun parseJsonPayload(payload: String): List<SingleToolCall> {
        val trimmed = payload.trim()
        if (trimmed.isEmpty()) return emptyList()
        val sanitized = TRAILING_COMMA.replace(trimmed, "$1")
        return try {
            when {
                sanitized.startsWith("[") -> {
                    val array = JSONArray(sanitized)
                    (0 until array.length()).mapNotNull { index ->
                        array.optJSONObject(index)?.let(::parseSingleToolObject)
                    }
                }
                sanitized.startsWith("{") -> {
                    val obj = JSONObject(sanitized)
                    val nestedCalls = obj.optJSONArray("tool_calls")
                    if (nestedCalls != null) {
                        (0 until nestedCalls.length()).mapNotNull { index ->
                            nestedCalls.optJSONObject(index)?.let(::parseSingleToolObject)
                        }
                    } else {
                        listOfNotNull(parseSingleToolObject(obj))
                    }
                }
                else -> emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun findJsonEnd(text: String, start: Int): Int {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> stack.addLast('}')
                '[' -> stack.addLast(']')
                '}', ']' -> {
                    if (stack.isEmpty() || stack.removeLast() != c) return -1
                    if (stack.isEmpty()) return i
                }
            }
        }
        return -1
    }

    private fun parseSingleToolObject(obj: JSONObject): SingleToolCall? {
        val suppliedParams = obj.optJSONObject("params")
            ?: obj.optJSONObject("arguments")
            ?: obj.optJSONObject("parameters")
            ?: obj.optJSONObject("args")
            ?: obj.optJSONObject("input")

        val explicitTool = obj.optString("tool").trim()
        // A generic JSON object with a "name" field is NOT automatically a tool call.
        // Accept the "name" alias only when an explicit parameter object is present.
        val toolName = explicitTool.ifBlank {
            if (suppliedParams != null) obj.optString("name").trim() else ""
        }
        if (toolName.isBlank()) return null

        val map = mutableMapOf<String, String>()
        if (suppliedParams != null) {
            extractParams(suppliedParams, map)
        } else if (explicitTool.isNotBlank()) {
            // Support flat tool shape: {"tool": "toggle_torch", "state": "on"}
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (key == "tool" || key == "name" || key == "type") continue
                val value = obj.opt(key)
                map[key] = valueToString(value)
            }
        }
        return SingleToolCall(toolName = toolName, toolParams = map)
    }

    private fun extractParams(params: JSONObject, out: MutableMap<String, String>) {
        val keys = params.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = valueToString(params.opt(key))
        }
    }

    private fun valueToString(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is JSONObject, is JSONArray -> value.toString()
        is Number -> {
            val number = value.toDouble()
            if (number.isFinite() && number % 1.0 == 0.0) number.toLong().toString()
            else value.toString()
        }
        else -> value.toString()
    }
}
