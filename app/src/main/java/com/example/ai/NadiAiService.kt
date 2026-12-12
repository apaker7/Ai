package com.example.ai

import android.graphics.Bitmap
import android.util.Log
import com.example.data.ChatMessage
import com.example.data.ImageAspectPreset
import com.example.data.MemoryCategory
import com.example.data.NadiMode
import com.example.data.PendingAttachment
import com.example.data.PreferredLanguage
import com.example.data.UserMemory
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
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
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "NadiAiService"
private const val PRIMARY_MODEL_NAME = "gemini-4-hydrogen"
private const val FALLBACK_MODEL_NAME = "gemini-3.5-flash-lite"
private const val IMAGE_MODEL_NAME = "gemini-nano-banana-2.1"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L
private const val IMAGE_TIMEOUT_MS = 60_000L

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
    "deadline exceeded"
)

data class ExtractedMemoryCandidate(
    val fact: String,
    val category: MemoryCategory
)

class NadiAiService {

    private val memoryExtractionSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "memories" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "fact" to Schema.string(description = "A concise, durable personal fact worth remembering about the user (under 180 chars)."),
                            "category" to Schema.enumeration(
                                values = listOf("STUDY", "CODING", "LANGUAGE", "PREFERENCE", "GENERAL"),
                                description = "The best category for this memory."
                            )
                        )
                    ),
                    description = "0 to 3 durable user facts learned from the conversation."
                )
            )
        )
    }

    private val primaryMemoryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = PRIMARY_MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = memoryExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fallbackMemoryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = FALLBACK_MODEL_NAME,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = memoryExtractionSchema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val imageModel by lazy {
        Firebase.ai.generativeModel(
            modelName = IMAGE_MODEL_NAME,
            generationConfig = generationConfig {
                responseModalities = listOf(ResponseModality.IMAGE)
            }
        )
    }

    private fun createChatModel(
        modelName: String,
        level: ThinkingLevel,
        systemPrompt: String
    ): GenerativeModel = Firebase.ai.generativeModel(
        modelName = modelName,
        generationConfig = generationConfig {
            thinkingConfig = thinkingConfig {
                thinkingLevel = level
            }
        },
        systemInstruction = content { text(systemPrompt) }
    )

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
        block: suspend (GenerativeModel) -> T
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

    fun buildSystemInstruction(
        mode: NadiMode,
        preferredLanguage: PreferredLanguage,
        activeMemories: List<UserMemory>,
        translateSource: String,
        translateTarget: String,
        translateTone: String
    ): String {
        val sb = StringBuilder()
        sb.appendLine("You are Nadi AI (also known as OmniAI), a crisp, friendly, and highly capable AI assistant crafted specifically for students, software developers, and Malaysians.")
        sb.appendLine("Formatting guidelines: Be clear, structured, and concise. Use Markdown headings, bullet points, bold highlights, and properly tagged fenced code blocks (```kotlin, ```python, etc.) when showing code.")
        sb.appendLine(
            when (preferredLanguage) {
                PreferredLanguage.BM -> "Language preference: Reply primarily in natural, clear Bahasa Melayu unless the user writes in another language or asks otherwise."
                PreferredLanguage.MANGLISH -> "Language preference: Reply in friendly, helpful Malaysian English / light Manglish that remains clear and accurate for technical or study concepts."
                PreferredLanguage.ZH -> "Language preference: Reply primarily in clear Simplified Chinese unless the user writes in another language."
                PreferredLanguage.TA -> "Language preference: Reply primarily in clear Tamil unless the user writes in another language."
                PreferredLanguage.EN -> "Language preference: Reply in crisp English, seamlessly understanding Bahasa Melayu, Manglish, and Malaysian context (SPM, STPM, Matriculation, UPU, local universities, MYR/RM)."
            }
        )

        when (mode) {
            NadiMode.CHAT -> {
                sb.appendLine("Active Mode: General Chat & Study Tutor. Break down academic concepts step-by-step, give worked examples, and adapt to Malaysian student and everyday needs.")
            }
            NadiMode.CODE -> {
                sb.appendLine("Active Mode: Code Studio. Act as a senior software engineer & CS mentor. Provide clean, idiomatic, bug-free code in fenced code blocks with language tags, explain root causes clearly, mention time/space complexity when relevant, and include quick edge-case checks.")
            }
            NadiMode.TRANSLATE -> {
                sb.appendLine("Active Mode: Precision Translator.")
                sb.appendLine("Translate the user's text from $translateSource to $translateTarget using a '$translateTone' tone.")
                sb.appendLine("Output format: First provide the clean translated text. Then, if helpful, add a short 'Notes & Nuance' section explaining key idioms, formal vs santai choices, or cultural context.")
            }
            NadiMode.FILE -> {
                sb.appendLine("Active Mode: File & Image Analyst. Inspect the user's attached PDF, source code, notes, or photo carefully. Extract key findings, answer specific questions, fix errors, or produce structured study summaries.")
            }
            NadiMode.IMAGE -> {
                sb.appendLine("Active Mode: Image Studio assistant.")
            }
        }

        if (activeMemories.isNotEmpty()) {
            sb.appendLine("\nPersistent User Memory Bank (use naturally to personalize answers without awkwardly repeating them unless relevant):")
            activeMemories.take(20).forEach { memory ->
                sb.appendLine("- [${memory.category}] ${memory.fact}")
            }
        }

        return sb.toString()
    }

    suspend fun streamChatReply(
        historyMessages: List<ChatMessage>,
        userPrompt: String,
        attachment: PendingAttachment?,
        mode: NadiMode,
        preferredLanguage: PreferredLanguage,
        activeMemories: List<UserMemory>,
        translateSource: String,
        translateTarget: String,
        translateTone: String,
        onChunk: (String) -> Unit
    ): String {
        val systemInstruction = buildSystemInstruction(
            mode = mode,
            preferredLanguage = preferredLanguage,
            activeMemories = activeMemories,
            translateSource = translateSource,
            translateTarget = translateTarget,
            translateTone = translateTone
        )

        val primary = createChatModel(PRIMARY_MODEL_NAME, ThinkingLevel.LOW, systemInstruction)
        val fallback = createChatModel(FALLBACK_MODEL_NAME, ThinkingLevel.MINIMAL, systemInstruction)

        // Keep recent 16 turns so context stays fast and relevant
        val chatHistory: List<Content> = historyMessages
            .takeLast(16)
            .filter { it.text.isNotBlank() }
            .map { msg ->
                val role = if (msg.role == "model") "model" else "user"
                content(role) { text(msg.text) }
            }

        val currentTurnContent = buildUserTurnContent(userPrompt, attachment)

        return runWithFallback(primary, fallback) { model ->
            val chat = model.startChat(history = chatHistory)
            val accumulated = StringBuilder()
            chat.sendMessageStream(currentTurnContent).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    accumulated.append(delta)
                    onChunk(accumulated.toString())
                }
            }
            accumulated.toString()
        }
    }

    private fun buildUserTurnContent(
        prompt: String,
        attachment: PendingAttachment?
    ): Content = content("user") {
        if (attachment != null) {
            when {
                attachment.bitmap != null -> {
                    image(attachment.bitmap)
                }
                attachment.rawBytes != null && attachment.mimeType.equals("application/pdf", ignoreCase = true) -> {
                    inlineData(attachment.rawBytes, "application/pdf")
                }
                !attachment.extractedText.isNullOrBlank() -> {
                    text(
                        "Attached file: ${attachment.displayName} (${attachment.mimeType})\n" +
                            "```\n${attachment.extractedText}\n```"
                    )
                }
            }
        }
        val effectivePrompt = prompt.ifBlank {
            if (attachment != null) {
                "Please analyze the attached file (${attachment.displayName}) and give a clear, structured summary and key takeaways."
            } else {
                ""
            }
        }
        if (effectivePrompt.isNotBlank()) {
            text(effectivePrompt)
        }
    }

    suspend fun generateImage(
        prompt: String,
        aspectPreset: ImageAspectPreset
    ): Bitmap {
        val aspectHint = when (aspectPreset) {
            ImageAspectPreset.SQUARE -> "Square 1:1 composition."
            ImageAspectPreset.LANDSCAPE -> "Wide 16:9 cinematic horizontal composition."
            ImageAspectPreset.PORTRAIT -> "Vertical 3:4 portrait composition."
        }
        val fullPrompt = "$prompt. $aspectHint High quality, crisp lighting, clean details."

        return withTimeout(IMAGE_TIMEOUT_MS) {
            val response = imageModel.generateContent(fullPrompt)
            val imagePart = response.candidates.firstOrNull()
                ?.content?.parts
                ?.filterIsInstance<ImagePart>()
                ?.firstOrNull()
            imagePart?.image
                ?: throw IllegalStateException("No image was returned by the model. Please try refining your prompt.")
        }
    }

    suspend fun extractMemoriesFromConversation(
        recentMessages: List<ChatMessage>,
        existingMemories: List<UserMemory>
    ): List<ExtractedMemoryCandidate> {
        if (recentMessages.isEmpty()) return emptyList()

        val transcript = recentMessages.takeLast(12).joinToString("\n") { msg ->
            "${msg.role.uppercase()}: ${msg.text.take(600)}"
        }
        val existingList = existingMemories.joinToString("\n") { "- ${it.fact}" }.ifBlank { "(none)" }

        val prompt = """
            Review this conversation and extract 0 to 3 durable, helpful personal facts about the user (e.g., their school/university/course, coding languages/frameworks, exam goals like SPM/STPM/MUET, preferred response style/language, or ongoing projects).
            Do NOT duplicate facts already in Existing Memories. Do NOT extract ephemeral one-off questions.

            Existing Memories:
            $existingList

            Conversation:
            $transcript
        """.trimIndent()

        val jsonString = runWithFallback(primaryMemoryModel, fallbackMemoryModel) { model ->
            val buffer = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                buffer.append(chunk.text.orEmpty())
            }
            buffer.toString()
        }

        if (jsonString.isBlank()) return emptyList()

        val root = JSONObject(jsonString)
        val array = root.optJSONArray("memories") ?: return emptyList()
        val results = mutableListOf<ExtractedMemoryCandidate>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val fact = item.optString("fact").trim()
            val catRaw = item.optString("category").trim()
            if (fact.length >= 2) {
                results.add(
                    ExtractedMemoryCandidate(
                        fact = fact.take(280),
                        category = MemoryCategory.fromKey(catRaw)
                    )
                )
            }
        }
        return results
    }
}
