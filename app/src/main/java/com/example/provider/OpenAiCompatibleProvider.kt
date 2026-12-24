package com.example.provider

import com.example.tools.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class OpenAiCompatibleProvider(
    private val apiKey: String,
    private val baseUrl: String,
    private val modelName: String,
    private val providerName: String
) : LlmProvider {

    private val client = LlmHttpClient.instance

    override suspend fun generateResponse(context: PromptContext): Result<LlmCallResult> {
        return withContext(Dispatchers.IO) {
            try {
                if (apiKey.isBlank()) {
                    return@withContext Result.failure(
                        IllegalStateException("$providerName API key is missing. Please enter it in Settings.")
                    )
                }

                val endpoint = if (baseUrl.endsWith("/")) "${baseUrl}chat/completions" else "$baseUrl/chat/completions"
                val firstAttempt = executeRequest(endpoint, context, useNativeTools = true)
                if (firstAttempt.isSuccess) return@withContext firstAttempt

                val err = firstAttempt.exceptionOrNull()?.message.orEmpty()
                // Some custom/older OpenAI-compatible models reject the native `tools` schema.
                // Automatically fall back to the text-based tool protocol so commands still work.
                if (err.contains("tool", ignoreCase = true) ||
                    err.contains("function", ignoreCase = true) ||
                    err.contains("HTTP 400", ignoreCase = true) ||
                    err.contains("not supported", ignoreCase = true)
                ) {
                    return@withContext executeRequest(endpoint, context, useNativeTools = false)
                }
                firstAttempt
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    private fun executeRequest(
        endpoint: String,
        context: PromptContext,
        useNativeTools: Boolean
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
                context.availableTools.filter { it.name != "call_again" }.forEach { tool ->
                    val paramList = tool.parameters.joinToString(", ") { "${it.name} (${it.type}): ${it.description}" }
                    append("- ${tool.name}($paramList): ${tool.description}\n")
                }
                append("\nWhen actions are needed, emit one fenced block:\n```tool_calls\n[{\"tool\": \"tool_name\", \"params\": {\"param_name\": \"value\"}}]\n```\n")
            }
        }

        val messagesArray = JSONArray()
        messagesArray.put(JSONObject().apply {
            put("role", "system")
            put("content", fullSystemInstruction)
        })
        context.recentMessages.takeLast(8).forEach { msg ->
            if (msg.content.isBlank()) return@forEach
            messagesArray.put(JSONObject().apply {
                put("role", if (msg.role == "user") "user" else "assistant")
                put("content", msg.content)
            })
        }
        messagesArray.put(JSONObject().apply {
            put("role", "user")
            put("content", context.currentUserMessage)
        })

        val rootJson = JSONObject().apply {
            put("model", modelName)
            put("messages", messagesArray)
            put("temperature", 0.4)
            put("max_tokens", 1024)
            if (useNativeTools && context.availableTools.isNotEmpty()) {
                val toolsArr = JSONArray()
                context.availableTools
                    .filter { it.name != "call_again" }
                    .forEach { toolsArr.put(toOpenAiTool(it)) }
                put("tools", toolsArr)
                put("tool_choice", "auto")
            }
        }

        val body = rootJson.toString().toRequestBody("application/json".toMediaType())
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(body)
            .addHeader("Authorization", "Bearer $apiKey")

        if (providerName.contains("OpenRouter", ignoreCase = true)) {
            requestBuilder.addHeader("HTTP-Referer", "https://github.com/GWSDeveloper/SIA")
            requestBuilder.addHeader("X-Title", "SIA Assistant")
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            val responseBody = response.body?.string() ?: ""
            if (!response.isSuccessful) {
                val errMsg = try {
                    JSONObject(responseBody).optJSONObject("error")?.optString("message") ?: "HTTP ${response.code}"
                } catch (_: Exception) {
                    "HTTP ${response.code}: ${responseBody.take(240)}"
                }
                return Result.failure(Exception(errMsg))
            }

            val rootObj = JSONObject(responseBody)
            val choices = rootObj.optJSONArray("choices")
            if (choices == null || choices.length() == 0) {
                return Result.success(LlmCallResult("No response received from $providerName."))
            }
            val msg = choices.getJSONObject(0).optJSONObject("message")
            val nativeCalls = parseNativeToolCalls(msg?.optJSONArray("tool_calls"))
            val text = msg?.optString("content")?.takeUnless { it == "null" }.orEmpty()

            if (nativeCalls.isNotEmpty()) {
                val cleanText = ToolCallParser.parse(text).textReply
                return Result.success(
                    LlmCallResult(
                        textReply = cleanText,
                        toolCalls = nativeCalls.distinctBy { it.toolName + "|" + it.toolParams.toSortedMap() },
                        directive = TurnDirective.FINAL
                    )
                )
            }
            return Result.success(ToolCallParser.parse(text))
        }
    }

    private fun toOpenAiTool(tool: ToolDefinition): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        tool.parameters.forEach { param ->
            val jsonType = when (param.type.lowercase()) {
                "number", "integer", "int", "long" -> "integer"
                "float", "double" -> "number"
                "boolean", "bool" -> "boolean"
                else -> "string"
            }
            properties.put(param.name, JSONObject().apply {
                put("type", jsonType)
                put("description", param.description)
            })
            if (param.required) required.put(param.name)
        }
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", tool.name)
                put("description", tool.description)
                put("parameters", JSONObject().apply {
                    put("type", "object")
                    put("properties", properties)
                    if (required.length() > 0) put("required", required)
                })
            })
        }
    }

    private fun parseNativeToolCalls(toolCallsArray: JSONArray?): List<SingleToolCall> {
        if (toolCallsArray == null || toolCallsArray.length() == 0) return emptyList()
        val list = mutableListOf<SingleToolCall>()
        for (i in 0 until toolCallsArray.length()) {
            val item = toolCallsArray.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function") ?: continue
            val fnName = fn.optString("name").trim()
            if (fnName.isEmpty()) continue

            val argsRaw = fn.opt("arguments")
            val argsObj = when (argsRaw) {
                is JSONObject -> argsRaw
                is String -> try {
                    val trimmed = argsRaw.trim()
                    if (trimmed.isEmpty()) JSONObject() else JSONObject(trimmed)
                } catch (_: Exception) {
                    JSONObject()
                }
                else -> JSONObject()
            }
            val map = mutableMapOf<String, String>()
            val keys = argsObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = argsObj.opt(key)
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
            list.add(SingleToolCall(fnName, map))
        }
        return list
    }
}
