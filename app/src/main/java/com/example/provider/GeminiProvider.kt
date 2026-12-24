package com.example.provider

import com.example.tools.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class GeminiProvider(
    private val apiKey: String,
    private val modelName: String = "gemini-2.5-flash"
) : LlmProvider {

    private val client = LlmHttpClient.instance

    override suspend fun generateResponse(context: PromptContext): Result<LlmCallResult> {
        return withContext(Dispatchers.IO) {
            try {
                if (apiKey.isBlank()) {
                    return@withContext Result.failure(
                        IllegalStateException("Gemini API key is not configured. Please add it in Settings.")
                    )
                }

                val effectiveModel = if (modelName.isBlank()) "gemini-2.5-flash" else modelName
                val url = "https://generativelanguage.googleapis.com/v1beta/models/$effectiveModel:generateContent?key=$apiKey"
                val useThinkingOff = effectiveModel.contains("2.5", ignoreCase = true)

                val firstAttempt = executeRequest(url, context, useNativeTools = true, disableThinking = useThinkingOff)
                if (firstAttempt.isSuccess) return@withContext firstAttempt

                val errMsg = firstAttempt.exceptionOrNull()?.message.orEmpty()
                // Retry cleanly if an older/custom Gemini model rejects thinkingConfig or native tools
                if (useThinkingOff && errMsg.contains("thinking", ignoreCase = true)) {
                    val retryNoThink = executeRequest(url, context, useNativeTools = true, disableThinking = false)
                    if (retryNoThink.isSuccess) return@withContext retryNoThink
                }
                if (errMsg.contains("function_declarations", ignoreCase = true) ||
                    errMsg.contains("tools", ignoreCase = true) ||
                    errMsg.contains("schema", ignoreCase = true)
                ) {
                    return@withContext executeRequest(url, context, useNativeTools = false, disableThinking = false)
                }
                firstAttempt
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun executeRequest(
        url: String,
        context: PromptContext,
        useNativeTools: Boolean,
        disableThinking: Boolean
    ): Result<LlmCallResult> {
        val fullSystemInstruction = buildString {
            append(context.systemPrompt)
            if (context.permanentMemory.isNotBlank()) {
                append("\n\n[USER MEMORY]:\n")
                append(context.permanentMemory)
            }
            if (context.rollingSummary.isNotBlank()) {
                append("\n\n[RECENT SUMMARY]:\n")
                append(context.rollingSummary)
            }
            if (!useNativeTools && context.availableTools.isNotEmpty()) {
                append("\n\nAvailable Android tools:\n")
                context.availableTools.forEach { tool ->
                    val paramList = tool.parameters.joinToString(", ") { "${it.name} (${it.type}): ${it.description}" }
                    append("- ${tool.name}($paramList): ${tool.description}\n")
                }
                append("\nEmit tool calls inside ```tool_calls [{\"tool\":\"name\",\"params\":{...}}] ``` only when needed.")
            }
        }

        val rootJson = JSONObject()
        rootJson.put(
            "system_instruction",
            JSONObject().put("parts", JSONArray().put(JSONObject().put("text", fullSystemInstruction)))
        )

        val contentsArray = JSONArray()
        context.recentMessages.takeLast(8).forEach { msg ->
            if (msg.content.isBlank()) return@forEach
            val role = if (msg.role == "user") "user" else "model"
            contentsArray.put(JSONObject().apply {
                put("role", role)
                put("parts", JSONArray().put(JSONObject().put("text", msg.content)))
            })
        }
        contentsArray.put(JSONObject().apply {
            put("role", "user")
            put("parts", JSONArray().put(JSONObject().put("text", context.currentUserMessage)))
        })
        rootJson.put("contents", contentsArray)

        if (useNativeTools && context.availableTools.isNotEmpty()) {
            val declarations = JSONArray()
            context.availableTools
                .filter { it.name != "call_again" }
                .forEach { tool -> declarations.put(toFunctionDeclaration(tool)) }
            rootJson.put("tools", JSONArray().put(JSONObject().put("function_declarations", declarations)))
        }

        val genConfig = JSONObject().apply {
            put("temperature", 0.4)
            put("maxOutputTokens", 1024)
            if (disableThinking) {
                put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
            }
        }
        rootJson.put("generationConfig", genConfig)

        val body = rootJson.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url(url).post(body).build()

        client.newCall(request).execute().use { response ->
            val responseBody = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                val errMsg = try {
                    JSONObject(responseBody).optJSONObject("error")?.optString("message") ?: "HTTP ${response.code}"
                } catch (_: Exception) {
                    "HTTP ${response.code}: ${responseBody.take(240)}"
                }
                return Result.failure(Exception(errMsg))
            }
            return Result.success(parseModelOutput(responseBody))
        }
    }

    private fun toFunctionDeclaration(tool: ToolDefinition): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        tool.parameters.forEach { param ->
            val jsonType = when (param.type.lowercase()) {
                "number", "integer", "int", "long" -> "INTEGER"
                "float", "double" -> "NUMBER"
                "boolean", "bool" -> "BOOLEAN"
                else -> "STRING"
            }
            properties.put(param.name, JSONObject().apply {
                put("type", jsonType)
                put("description", param.description)
            })
            if (param.required) required.put(param.name)
        }
        val paramsSchema = JSONObject().apply {
            put("type", "OBJECT")
            put("properties", properties)
            if (required.length() > 0) put("required", required)
        }
        return JSONObject().apply {
            put("name", tool.name)
            put("description", tool.description)
            put("parameters", paramsSchema)
        }
    }

    private fun parseModelOutput(responseJsonStr: String): LlmCallResult {
        val root = JSONObject(responseJsonStr)
        val candidates = root.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            return LlmCallResult(textReply = "I am here, but received an empty response.")
        }
        val parts = candidates.getJSONObject(0).optJSONObject("content")?.optJSONArray("parts")
        if (parts == null || parts.length() == 0) {
            return LlmCallResult(textReply = "I could not get a usable response from the AI provider. Please try again.")
        }

        val nativeCalls = mutableListOf<SingleToolCall>()
        val textBuffer = StringBuilder()

        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val fnCall = part.optJSONObject("functionCall")
            if (fnCall != null) {
                val fnName = fnCall.optString("name").trim()
                if (fnName.isNotEmpty()) {
                    val argsObj = fnCall.optJSONObject("args") ?: JSONObject()
                    nativeCalls.add(SingleToolCall(fnName, jsonObjectToStringMap(argsObj)))
                }
                continue
            }
            // Skip internal thought summaries if returned by any Gemini variant
            if (part.optBoolean("thought", false)) continue
            val partText = part.optString("text")
            if (partText.isNotBlank()) {
                if (textBuffer.isNotEmpty()) textBuffer.append("\n")
                textBuffer.append(partText)
            }
        }

        val text = textBuffer.toString().trim()
        if (nativeCalls.isNotEmpty()) {
            val cleanText = ToolCallParser.parse(text).textReply
            return LlmCallResult(
                textReply = cleanText,
                toolCalls = nativeCalls.distinctBy { it.toolName + "|" + it.toolParams.toSortedMap() },
                directive = TurnDirective.FINAL
            )
        }

        if (text.isBlank()) {
            return LlmCallResult(textReply = "I could not get a usable text response from the AI provider. Please try again.")
        }
        return ToolCallParser.parse(text)
    }

    private fun jsonObjectToStringMap(obj: JSONObject): Map<String, String> {
        val map = mutableMapOf<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.opt(key)
            map[key] = when (value) {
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
        return map
    }
}
