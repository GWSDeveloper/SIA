package com.example.tools

import android.content.Context
import com.example.provider.LlmCallResult
import com.example.provider.PromptContext
import com.example.provider.ProviderFactory
import com.example.provider.SingleToolCall
import com.example.provider.TurnDirective

/**
 * Fast, shared tool-execution loop for the main screen and floating overlay.
 *
 * Improvements over the old single-step loop:
 * - Executes all independent tool calls returned in one round instead of forcing 1 call per LLM round-trip.
 * - Skips redundant follow-up LLM calls when all executed calls are self-contained instant device actions
 *   (torch, volume, brightness, open_app, camera, media controls, etc.) and succeeded.
 * - Removes mandatory `call_again` round-trip spam and fixes literal newline escapes.
 * - Preserves completed tool results even if a follow-up synthesis request fails.
 */
class ToolExecutionCoordinator(
    context: Context,
    private val executor: AndroidActionExecutor = AndroidActionExecutor(context.applicationContext),
    private val customToolHandler: (suspend (String, Map<String, String>) -> ToolExecutionResult)? = null
) {
    private val appContext = context.applicationContext

    data class Outcome(
        val executionResults: List<Pair<SingleToolCall, ToolExecutionResult>>,
        val finalOutput: LlmCallResult,
        val roundLimitReached: Boolean,
        val followUpFailed: Boolean
    )

    suspend fun execute(
        initialOutput: LlmCallResult,
        planningContext: PromptContext,
        originalUserText: String,
        maxRounds: Int = 4
    ): Outcome {
        val executionResults = mutableListOf<Pair<SingleToolCall, ToolExecutionResult>>()
        val attemptsBySignature = mutableMapOf<String, Int>()
        val allowedTools = planningContext.availableTools.map { it.name }.toSet()
        var pendingCalls = initialOutput.toolCalls
        var finalOutput = initialOutput
        var rounds = 0
        var followUpFailed = false

        fun signature(call: SingleToolCall): String =
            call.toolName + "|" + call.toolParams.toSortedMap().toString()

        while ((pendingCalls.isNotEmpty() || finalOutput.directive == TurnDirective.CONTINUE) && rounds < maxRounds) {
            rounds++
            // Execute all unique independent calls in this round (preserving duplicate playback guards).
            val callsToRun = pendingCalls
                .distinctBy(::signature)
                .distinctBy { call -> if (call.toolName == "play_music") "play_music" else signature(call) }
                .filter { call ->
                    val key = signature(call)
                    val previous = executionResults.lastOrNull { signature(it.first) == key }?.second
                    when {
                        previous == null && call.toolName == "play_music" &&
                            executionResults.any { it.first.toolName == "play_music" && it.second.status == ToolResultStatus.SUCCESS } -> false
                        previous == null -> true
                        previous.status == ToolResultStatus.RETRYABLE_ERROR -> (attemptsBySignature[key] ?: 1) < 3
                        else -> false
                    }
                }

            if (callsToRun.isEmpty() && finalOutput.directive != TurnDirective.CONTINUE) break

            for (call in callsToRun) {
                val key = signature(call)
                attemptsBySignature[key] = (attemptsBySignature[key] ?: 0) + 1
                val definition = planningContext.availableTools.firstOrNull { it.name == call.toolName }
                val validationError = definition?.let { validateParameters(call, it) }
                val result = when {
                    definition == null || call.toolName !in allowedTools -> ToolExecutionResult(
                        status = ToolResultStatus.UNSUPPORTED,
                        message = "Tool '${call.toolName}' is not registered for this request."
                    )
                    validationError != null -> ToolExecutionResult(
                        status = ToolResultStatus.PERMANENT_ERROR,
                        message = validationError
                    )
                    call.toolName == "call_again" -> ToolExecutionResult(
                        ToolResultStatus.SUCCESS,
                        "AI follow-up requested: ${call.toolParams["task"]}"
                    )
                    call.toolName == "stop_listening" && customToolHandler != null ->
                        customToolHandler.invoke(call.toolName, call.toolParams)
                    else -> executor.executeTool(call.toolName, call.toolParams)
                }
                executionResults.add(call to result)
            }

            val requestedFollowUpTask = callsToRun.firstOrNull { it.toolName == "call_again" }
                ?.toolParams?.get("task")?.trim()?.takeIf { it.isNotBlank() }

            val executedKeys = callsToRun.map(::signature).toSet()
            pendingCalls = pendingCalls.filterNot { signature(it) in executedKeys }

            // Fast exit: if every executed call succeeded, is a self-contained instant device action,
            // no extra calls remain, and the model didn't explicitly ask to continue, skip the
            // slow second LLM round-trip entirely.
            val allSucceededInstant = executionResults.isNotEmpty() &&
                pendingCalls.isEmpty() &&
                requestedFollowUpTask == null &&
                finalOutput.directive != TurnDirective.CONTINUE &&
                executionResults.all { (call, res) ->
                    res.status == ToolResultStatus.SUCCESS &&
                        FastCommandRouter.isSelfContainedInstantTool(call.toolName)
                }
            if (allSucceededInstant) {
                finalOutput = LlmCallResult(
                    textReply = finalOutput.textReply,
                    toolCalls = emptyList(),
                    directive = TurnDirective.FINAL
                )
                break
            }

            val outcomes = executionResults.joinToString("\n") { (call, result) ->
                "Tool: ${call.toolName}; arguments: ${call.toolParams}; status: ${result.status}; result: ${result.message}"
            }
            val followUpContext = PromptContext(
                systemPrompt = planningContext.systemPrompt +
                    "\nUse the actual tool outcomes below to answer the user directly and honestly. " +
                    "Do not repeat successful calls. Only emit another tool call if genuinely needed to complete " +
                    "an unfinished part of the request or recover from a fixable error. " +
                    "For informational tools (web_search, list_music, get_task_status, user_perma_memory list), " +
                    "answer the user's question directly from the returned data. Never claim failed actions succeeded.",
                permanentMemory = planningContext.permanentMemory,
                rollingSummary = planningContext.rollingSummary,
                recentMessages = planningContext.recentMessages,
                currentUserMessage = buildString {
                    append("Original request: ").append(originalUserText).append("\n\n")
                    append("Tool outcomes so far:\n").append(outcomes).append("\n\n")
                    if (requestedFollowUpTask != null) {
                        append("Next step requested: ").append(requestedFollowUpTask).append("\n\n")
                    }
                    append("Now give the concise final answer in the user's language, or call another tool only if needed.")
                },
                availableTools = planningContext.availableTools
            )
            val followUp = ProviderFactory.createProvider(appContext).generateResponse(followUpContext)
            if (followUp.isFailure) {
                // Preserve completed execution results so ViewModel/Overlay can confirm what succeeded.
                finalOutput = LlmCallResult(textReply = "", toolCalls = emptyList())
                followUpFailed = true
                break
            }
            finalOutput = followUp.getOrThrow()
            pendingCalls = (pendingCalls + finalOutput.toolCalls).distinctBy(::signature)
        }

        val executableCallsRemain = pendingCalls.distinctBy(::signature).any { call ->
            val key = signature(call)
            val previous = executionResults.lastOrNull { signature(it.first) == key }?.second
            previous == null ||
                (previous.status == ToolResultStatus.RETRYABLE_ERROR && (attemptsBySignature[key] ?: 1) < 3)
        }

        return Outcome(
            executionResults = executionResults,
            finalOutput = finalOutput,
            roundLimitReached = rounds >= maxRounds && (executableCallsRemain || finalOutput.directive == TurnDirective.CONTINUE),
            followUpFailed = followUpFailed
        )
    }

    private fun validateParameters(call: SingleToolCall, definition: ToolDefinition): String? {
        val parameters = definition.parameters.associateBy { it.name }
        val unknown = call.toolParams.keys.filter { it !in parameters }
        if (unknown.isNotEmpty()) {
            return "Unknown parameter(s) for ${call.toolName}: ${unknown.joinToString(", ")}. " +
                "Allowed parameters: ${parameters.keys.joinToString(", ").ifBlank { "none" }}."
        }

        val missing = definition.parameters.filter { parameter ->
            parameter.required && call.toolParams[parameter.name].isNullOrBlank()
        }.map { it.name }
        if (missing.isNotEmpty()) {
            return "Missing required parameter(s) for ${call.toolName}: ${missing.joinToString(", ")}."
        }

        for ((name, value) in call.toolParams) {
            val parameter = parameters[name] ?: continue
            if (value.isBlank() && !parameter.required) continue
            when (parameter.type.lowercase()) {
                "number" -> if (value.toLongOrNull() == null) {
                    return "Parameter '$name' for ${call.toolName} must be a whole number."
                }
                "boolean" -> if (!value.equals("true", true) && !value.equals("false", true)) {
                    return "Parameter '$name' for ${call.toolName} must be true or false."
                }
            }
        }
        return null
    }
}
