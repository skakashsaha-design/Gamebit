package com.example.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

private const val TAG = "GeminiCoachVM"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val PRIMARY_MODEL = "gemini-4-hydrogen"
private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"

private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
    "unavailable",
    "overloaded",
    "high demand",
    "resource exhausted",
    "resource_exhausted",
    "quota",
    "rate limit",
    "too many requests",
    "deadline exceeded",
)

data class GeminiCoachMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
)

sealed interface GeminiCoachUiState {
    data object Idle : GeminiCoachUiState
    data object Loading : GeminiCoachUiState
    data class Streaming(val text: String) : GeminiCoachUiState
    data class Success(val text: String) : GeminiCoachUiState
    data class Error(val message: String) : GeminiCoachUiState
}

data class GeminiStructuredAnalysis(
    val assessment: String,
    val advantageSide: String,
    val keyThreats: List<String>,
    val candidatePlans: List<String>,
    val tacticalMotifs: List<String>,
    val studyTip: String,
)

sealed interface GeminiStructuredUiState {
    data object Idle : GeminiStructuredUiState
    data object Loading : GeminiStructuredUiState
    data class Success(val report: GeminiStructuredAnalysis) : GeminiStructuredUiState
    data class Error(val message: String) : GeminiStructuredUiState
}

class GeminiChessCoachViewModel : ViewModel() {

    private val coachSystemInstruction: Content by lazy {
        content {
            text(
                "You are an insightful chess grandmaster coach integrated inside the Gamebit chess app. " +
                    "Analyze exact FEN positions, candidate moves, tactical motifs, pawn structure, and endgame ideas accurately and concisely. " +
                    "Reference standard algebraic notation (SAN) and concrete squares. Never invent illegal moves or ungrounded claims.",
            )
        }
    }

    private val analysisSchema: Schema by lazy {
        Schema.obj(
            properties = mapOf(
                "assessment" to Schema.string(description = "1-2 sentence evaluation of who stands better and why"),
                "advantageSide" to Schema.enumeration(
                    values = listOf("White", "Black", "Equal", "Unclear"),
                    description = "Side holding the initiative or advantage",
                ),
                "keyThreats" to Schema.array(
                    items = Schema.string(),
                    description = "Immediate tactical or positional threats on the board",
                ),
                "candidatePlans" to Schema.array(
                    items = Schema.string(),
                    description = "Top 2-3 strategic or tactical plans with concrete moves",
                ),
                "tacticalMotifs" to Schema.array(
                    items = Schema.string(),
                    description = "Relevant tactical themes or endgame concepts",
                ),
                "studyTip" to Schema.string(description = "Actionable takeaway for the player"),
            ),
            optionalProperties = listOf("tacticalMotifs"),
        )
    }

    private fun createTextModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = coachSystemInstruction,
        )

    private fun createStructuredModel(modelName: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = modelName,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = analysisSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = level
                }
            },
            systemInstruction = coachSystemInstruction,
        )

    private val primaryTextModel by lazy {
        createTextModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }

    private val fallbackTextModel by lazy {
        createTextModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    private val primaryStructuredModel by lazy {
        createStructuredModel(PRIMARY_MODEL, ThinkingLevel.LOW)
    }

    private val fallbackStructuredModel by lazy {
        createStructuredModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL)
    }

    private val _coachState = MutableStateFlow<GeminiCoachUiState>(GeminiCoachUiState.Idle)
    val coachState: StateFlow<GeminiCoachUiState> = _coachState.asStateFlow()

    private val _structuredState = MutableStateFlow<GeminiStructuredUiState>(GeminiStructuredUiState.Idle)
    val structuredState: StateFlow<GeminiStructuredUiState> = _structuredState.asStateFlow()

    private val _messages = MutableStateFlow<List<GeminiCoachMessage>>(emptyList())
    val messages: StateFlow<List<GeminiCoachMessage>> = _messages.asStateFlow()

    private val chatHistory = mutableListOf<Content>()

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallback) }
    }

    fun explainPositionStream(
        fen: String,
        pgnMoves: String,
        engineEvalSummary: String,
        promptTitle: String = "Explain this position",
    ) {
        val fullPrompt = buildString {
            appendLine("Task: $promptTitle")
            appendLine("Current FEN: $fen")
            if (pgnMoves.isNotBlank()) appendLine("Moves played so far: $pgnMoves")
            if (engineEvalSummary.isNotBlank()) appendLine("Local engine telemetry: $engineEvalSummary")
            appendLine("Explain who is better, key weaknesses/threats, and the concrete next plan in 3-5 clear bullet points.")
        }
        askCoachInChat(displayPrompt = promptTitle, modelPrompt = fullPrompt)
    }

    fun suggestBestMoveAndPlan(
        fen: String,
        pgnMoves: String,
        engineEvalSummary: String,
    ) {
        val fullPrompt = buildString {
            appendLine("Task: Suggest the best candidate move and winning/defensive plan")
            appendLine("Current FEN: $fen")
            if (pgnMoves.isNotBlank()) appendLine("Moves played so far: $pgnMoves")
            if (engineEvalSummary.isNotBlank()) appendLine("Local engine telemetry: $engineEvalSummary")
            appendLine("Recommend the strongest legal move in SAN with a crisp 2-3 move continuation, tactical justification, and main pitfall to avoid.")
        }
        askCoachInChat(displayPrompt = "Suggest best move", modelPrompt = fullPrompt)
    }

    fun askFollowUpQuestion(
        fen: String,
        pgnMoves: String,
        engineEvalSummary: String,
        question: String,
    ) {
        val cleanQuestion = question.trim()
        if (cleanQuestion.isBlank()) return
        val fullPrompt = buildString {
            appendLine("Position context FEN: $fen")
            if (pgnMoves.isNotBlank()) appendLine("Moves: $pgnMoves")
            if (engineEvalSummary.isNotBlank()) appendLine("Engine eval: $engineEvalSummary")
            appendLine("Student question: $cleanQuestion")
        }
        askCoachInChat(displayPrompt = cleanQuestion, modelPrompt = fullPrompt)
    }

    private fun askCoachInChat(displayPrompt: String, modelPrompt: String) {
        viewModelScope.launch {
            val userMsg = GeminiCoachMessage(
                id = "u_${System.currentTimeMillis()}",
                isUser = true,
                text = displayPrompt,
            )
            _messages.value = _messages.value + userMsg
            _coachState.value = GeminiCoachUiState.Loading
            try {
                val historySnapshot = chatHistory.toList()
                val fullText = runWithFallback(
                    primary = primaryTextModel,
                    fallback = fallbackTextModel,
                ) { model ->
                    val chat = model.startChat(history = historySnapshot)
                    val buffer = StringBuilder()
                    chat.sendMessageStream(modelPrompt).collect { chunk ->
                        val delta = chunk.text
                        if (!delta.isNullOrEmpty()) {
                            buffer.append(delta)
                            _coachState.value = GeminiCoachUiState.Streaming(buffer.toString())
                        }
                    }
                    buffer.toString()
                }
                if (fullText.isNotBlank()) {
                    chatHistory.add(content("user") { text(modelPrompt) })
                    chatHistory.add(content("model") { text(fullText) })
                    _messages.value = _messages.value + GeminiCoachMessage(
                        id = "m_${System.currentTimeMillis()}",
                        isUser = false,
                        text = fullText,
                    )
                    _coachState.value = GeminiCoachUiState.Success(fullText)
                } else {
                    _coachState.value = GeminiCoachUiState.Error("Gemini Coach returned an empty response.")
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Gemini streaming timed out after fallback attempt", e)
                _coachState.value = GeminiCoachUiState.Error(formatGeminiError(e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Gemini Coach generation failed", e)
                _coachState.value = GeminiCoachUiState.Error(formatGeminiError(e))
            }
        }
    }

    fun generateStructuredPlan(
        fen: String,
        pgnMoves: String,
        engineEvalSummary: String,
    ) {
        val prompt = buildString {
            appendLine("Produce a structured chess coaching report for this position.")
            appendLine("FEN: $fen")
            if (pgnMoves.isNotBlank()) appendLine("Moves: $pgnMoves")
            if (engineEvalSummary.isNotBlank()) appendLine("Local Engine: $engineEvalSummary")
        }
        viewModelScope.launch {
            _structuredState.value = GeminiStructuredUiState.Loading
            try {
                val jsonString = runWithFallback(
                    primary = primaryStructuredModel,
                    fallback = fallbackStructuredModel,
                ) { model ->
                    val buffer = StringBuilder()
                    model.generateContentStream(prompt).collect { chunk ->
                        buffer.append(chunk.text.orEmpty())
                    }
                    buffer.toString()
                }
                if (jsonString.isBlank()) {
                    _structuredState.value = GeminiStructuredUiState.Error("Gemini returned empty JSON.")
                    return@launch
                }
                val parsed = parseStructuredAnalysis(jsonString)
                _structuredState.value = GeminiStructuredUiState.Success(parsed)
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "Structured analysis timed out after fallback attempt", e)
                _structuredState.value = GeminiStructuredUiState.Error(formatGeminiError(e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to generate or parse structured chess analysis", e)
                _structuredState.value = GeminiStructuredUiState.Error(formatGeminiError(e))
            }
        }
    }

    fun resetSession() {
        chatHistory.clear()
        _messages.value = emptyList()
        _coachState.value = GeminiCoachUiState.Idle
        _structuredState.value = GeminiStructuredUiState.Idle
    }

    companion object {
        internal fun formatGeminiError(error: Throwable): String {
            val root = generateSequence(error) { it.cause }.lastOrNull() ?: error
            val msg = (error.message.orEmpty() + " " + root.message.orEmpty()).lowercase()
            return when {
                error is TimeoutCancellationException || error is RequestTimeoutException || "timeout" in msg ->
                    "Gemini Coach timed out. Check your connection and tap Retry."
                error is QuotaExceededException || "quota" in msg || "429" in msg || "resource_exhausted" in msg ->
                    "Gemini AI rate limit or quota reached temporarily. Please try again in a moment."
                root is UnknownHostException || root is ConnectException || root is IOException && ("network" in msg || "unable to resolve" in msg) ->
                    "No internet connection detected. Gemini Coach requires online access; local engine analysis remains available offline."
                "app check" in msg || "403" in msg ->
                    "Gemini Firebase App Check or API access is restricted on this build. Ensure Firebase AI Logic is active on the project."
                "not initialized" in msg || "firebaseapp" in msg ->
                    "Firebase is not initialized yet for Gemini Coach."
                else -> error.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Gemini Coach request failed. Please try again."
            }
        }
        internal fun parseStructuredAnalysis(rawJson: String): GeminiStructuredAnalysis {
            val json = JSONObject(rawJson)
            val assessment = json.optString("assessment").ifBlank { "Balanced position." }
            val advantageSide = json.optString("advantageSide").ifBlank { "Equal" }
            val keyThreats = json.optJSONArray("keyThreats")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            val candidatePlans = json.optJSONArray("candidatePlans")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            val tacticalMotifs = json.optJSONArray("tacticalMotifs")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }
            }.orEmpty()
            val studyTip = json.optString("studyTip").ifBlank { "Check opponent captures and checks before finalizing a plan." }
            return GeminiStructuredAnalysis(
                assessment = assessment,
                advantageSide = advantageSide,
                keyThreats = keyThreats,
                candidatePlans = candidatePlans,
                tacticalMotifs = tacticalMotifs,
                studyTip = studyTip,
            )
        }
    }
}
