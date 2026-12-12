package com.example.viewmodel

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.ai.NadiAiService
import com.example.data.ChatMessage
import com.example.data.ChatSession
import com.example.data.ImageAspectPreset
import com.example.data.MemoryCategory
import com.example.data.NadiFirestoreRepository
import com.example.data.NadiMode
import com.example.data.PendingAttachment
import com.example.data.PreferredLanguage
import com.example.data.UserMemory
import com.example.data.UserProfile
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

private const val TAG = "NadiViewModel"
private const val STOP_TIMEOUT_MILLIS = 5000L

sealed interface DataState<out T> {
    data object Loading : DataState<Nothing>
    data class Success<T>(val data: T) : DataState<T>
    data class Error(val message: String) : DataState<Nothing>
}

sealed interface GenerationUiState {
    data object Idle : GenerationUiState
    data object Thinking : GenerationUiState
    data class Streaming(val partialText: String) : GenerationUiState
    data class GeneratingImage(val prompt: String) : GenerationUiState
    data class Error(val message: String) : GenerationUiState
}

data class NadiUiControls(
    val activeMode: NadiMode = NadiMode.CHAT,
    val composerText: String = "",
    val searchQuery: String = "",
    val pendingAttachment: PendingAttachment? = null,
    val translateSource: String = "Auto Detect",
    val translateTarget: String = "Bahasa Melayu",
    val translateTone: String = "Natural & Clear",
    val imageAspectPreset: ImageAspectPreset = ImageAspectPreset.SQUARE,
    val extractingMemories: Boolean = false,
    val snackbarMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class NadiViewModel(
    private val repository: NadiFirestoreRepository,
    private val aiService: NadiAiService,
    private val currentUserId: String,
    private val initialDisplayName: String,
    private val imagesDir: File
) : ViewModel() {

    private val _activeChatId = MutableStateFlow<String?>(null)
    val activeChatId: StateFlow<String?> = _activeChatId.asStateFlow()

    private val _controls = MutableStateFlow(NadiUiControls())
    val controls: StateFlow<NadiUiControls> = _controls.asStateFlow()

    private val _generationState = MutableStateFlow<GenerationUiState>(GenerationUiState.Idle)
    val generationState: StateFlow<GenerationUiState> = _generationState.asStateFlow()

    private val _generatedBitmaps = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val generatedBitmaps: StateFlow<Map<String, Bitmap>> = _generatedBitmaps.asStateFlow()

    private var activeGenerationJob: Job? = null

    val profileState: StateFlow<UserProfile?> = repository.observeProfile(currentUserId)
        .catch { error ->
            unwrapFirestoreError(error, "profile")
            emit(null)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = null
        )

    val chatsState: StateFlow<DataState<List<ChatSession>>> = repository.observeChats(currentUserId)
        .map<List<ChatSession>, DataState<List<ChatSession>>> { DataState.Success(it) }
        .catch { error ->
            val msg = unwrapFirestoreError(error, "chats")
            emit(DataState.Error(msg))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = DataState.Loading
        )

    val memoriesState: StateFlow<DataState<List<UserMemory>>> = repository.observeMemories(currentUserId)
        .map<List<UserMemory>, DataState<List<UserMemory>>> { DataState.Success(it) }
        .catch { error ->
            val msg = unwrapFirestoreError(error, "memories")
            emit(DataState.Error(msg))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = DataState.Loading
        )

    val messagesState: StateFlow<DataState<List<ChatMessage>>> = _activeChatId
        .flatMapLatest { chatId ->
            if (chatId.isNullOrBlank()) {
                flowOf(DataState.Success(emptyList()))
            } else {
                repository.observeMessages(currentUserId, chatId)
                    .map<List<ChatMessage>, DataState<List<ChatMessage>>> { messages ->
                        preloadGeneratedImages(messages)
                        DataState.Success(messages)
                    }
                    .catch { error ->
                        val msg = unwrapFirestoreError(error, "messages")
                        emit(DataState.Error(msg))
                    }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
            initialValue = DataState.Success(emptyList())
        )

    init {
        viewModelScope.launch {
            repository.ensureUserProfile(currentUserId, initialDisplayName)
        }
    }

    private fun unwrapFirestoreError(error: Throwable, label: String): String {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) {
            throw error
        }
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing $label", rootError)
        return rootError.localizedMessage ?: "Failed to sync $label"
    }

    private fun preloadGeneratedImages(messages: List<ChatMessage>) {
        val needed = messages.filter { it.hasGeneratedImage && it.id.isNotBlank() && !_generatedBitmaps.value.containsKey(it.id) }
        if (needed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = mutableMapOf<String, Bitmap>()
            for (msg in needed) {
                val file = File(imagesDir, "${msg.id}.png")
                if (file.exists()) {
                    BitmapFactory.decodeFile(file.absolutePath)?.let { bmp ->
                        loaded[msg.id] = bmp
                    }
                }
            }
            if (loaded.isNotEmpty()) {
                _generatedBitmaps.update { it + loaded }
            }
        }
    }

    fun updateComposerText(text: String) {
        _controls.update { it.copy(composerText = text) }
    }

    fun updateSearchQuery(query: String) {
        _controls.update { it.copy(searchQuery = query) }
    }

    fun selectMode(mode: NadiMode) {
        _controls.update { it.copy(activeMode = mode) }
    }

    fun updateTranslateConfig(source: String, target: String, tone: String) {
        _controls.update {
            it.copy(
                translateSource = source,
                translateTarget = target,
                translateTone = tone
            )
        }
    }

    fun swapTranslateLanguages() {
        _controls.update { current ->
            val newSource = if (current.translateSource == "Auto Detect") current.translateTarget else current.translateTarget
            val newTarget = if (current.translateSource == "Auto Detect") "English" else current.translateSource
            current.copy(translateSource = newSource, translateTarget = newTarget)
        }
    }

    fun selectImageAspect(preset: ImageAspectPreset) {
        _controls.update { it.copy(imageAspectPreset = preset) }
    }

    fun setPendingAttachment(attachment: PendingAttachment?) {
        _controls.update {
            it.copy(
                pendingAttachment = attachment,
                activeMode = if (attachment != null && it.activeMode == NadiMode.IMAGE) NadiMode.FILE else it.activeMode
            )
        }
    }

    fun clearGenerationError() {
        if (_generationState.value is GenerationUiState.Error) {
            _generationState.value = GenerationUiState.Idle
        }
    }

    fun consumeSnackbar() {
        _controls.update { it.copy(snackbarMessage = null) }
    }

    fun showMessage(msg: String) {
        _controls.update { it.copy(snackbarMessage = msg) }
    }

    fun startNewChat(mode: NadiMode = _controls.value.activeMode) {
        stopGeneration()
        _activeChatId.value = null
        _generationState.value = GenerationUiState.Idle
        _controls.update { it.copy(activeMode = mode, pendingAttachment = null) }
    }

    fun selectChat(chat: ChatSession) {
        stopGeneration()
        _activeChatId.value = chat.id
        _generationState.value = GenerationUiState.Idle
        _controls.update { it.copy(activeMode = NadiMode.fromKey(chat.mode), pendingAttachment = null) }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        if (_generationState.value !is GenerationUiState.Idle) {
            _generationState.value = GenerationUiState.Idle
        }
    }

    fun sendStarterPrompt(prompt: String, mode: NadiMode) {
        _controls.update { it.copy(activeMode = mode, composerText = prompt) }
        sendPrompt()
    }

    fun sendPrompt() {
        if (_generationState.value is GenerationUiState.Thinking ||
            _generationState.value is GenerationUiState.Streaming ||
            _generationState.value is GenerationUiState.GeneratingImage
        ) {
            return
        }

        val state = _controls.value
        val prompt = state.composerText.trim()
        val attachment = state.pendingAttachment
        if (prompt.isEmpty() && attachment == null) return

        val mode = if (attachment != null && state.activeMode == NadiMode.CHAT) NadiMode.FILE else state.activeMode
        val existingMessages = (messagesState.value as? DataState.Success)?.data.orEmpty()
        val activeMemories = (memoriesState.value as? DataState.Success)?.data.orEmpty().filter { it.active }
        val preferredLanguage = PreferredLanguage.fromKey(profileState.value?.preferredLanguage)

        _controls.update { it.copy(composerText = "", pendingAttachment = null) }

        activeGenerationJob = viewModelScope.launch {
            try {
                // 1. Ensure a persisted chat session exists
                var chatId = _activeChatId.value
                val derivedTitle = buildChatTitle(prompt, attachment?.displayName, mode)
                if (chatId.isNullOrBlank()) {
                    val createdResult = repository.createChat(
                        userId = currentUserId,
                        title = derivedTitle,
                        mode = mode,
                        lastMessagePreview = prompt.ifBlank { attachment?.displayName ?: "Attachment" }
                    )
                    chatId = createdResult.getOrElse { err ->
                        _generationState.value = GenerationUiState.Error(
                            err.localizedMessage ?: "Failed to create chat session."
                        )
                        return@launch
                    }
                    _activeChatId.value = chatId
                }

                // 2. Persist user turn
                val userVisibleText = prompt.ifBlank { "Analyze ${attachment?.displayName ?: "attachment"}" }
                val countAfterUser = existingMessages.size.toLong() + 1L
                val userMsgResult = repository.addMessage(
                    userId = currentUserId,
                    chatId = chatId,
                    role = "user",
                    text = userVisibleText,
                    mode = mode,
                    attachmentName = attachment?.displayName,
                    attachmentMime = attachment?.mimeType,
                    hasGeneratedImage = false,
                    updateTitle = if (existingMessages.isEmpty()) derivedTitle else null,
                    newMessageCount = countAfterUser
                )
                if (userMsgResult.isFailure) {
                    _generationState.value = GenerationUiState.Error(
                        userMsgResult.exceptionOrNull()?.localizedMessage ?: "Could not save message."
                    )
                    return@launch
                }

                // 3. Execute Gemini AI call
                if (mode == NadiMode.IMAGE) {
                    _generationState.value = GenerationUiState.GeneratingImage(userVisibleText)
                    val bitmap = aiService.generateImage(
                        prompt = userVisibleText,
                        aspectPreset = state.imageAspectPreset
                    )
                    val replyText = "Generated image for: \"$userVisibleText\" (${state.imageAspectPreset.label})"
                    val modelMsgResult = repository.addMessage(
                        userId = currentUserId,
                        chatId = chatId,
                        role = "model",
                        text = replyText,
                        mode = mode,
                        hasGeneratedImage = true,
                        imagePrompt = userVisibleText,
                        newMessageCount = countAfterUser + 1L
                    )
                    val modelMsgId = modelMsgResult.getOrNull()
                    if (!modelMsgId.isNullOrBlank()) {
                        saveBitmapLocally(modelMsgId, bitmap)
                        _generatedBitmaps.update { it + (modelMsgId to bitmap) }
                    }
                    _generationState.value = GenerationUiState.Idle
                } else {
                    _generationState.value = GenerationUiState.Thinking
                    val fullReply = aiService.streamChatReply(
                        historyMessages = existingMessages,
                        userPrompt = prompt,
                        attachment = attachment,
                        mode = mode,
                        preferredLanguage = preferredLanguage,
                        activeMemories = activeMemories,
                        translateSource = state.translateSource,
                        translateTarget = state.translateTarget,
                        translateTone = state.translateTone,
                        onChunk = { accumulated ->
                            _generationState.value = GenerationUiState.Streaming(accumulated)
                        }
                    )

                    if (fullReply.isBlank()) {
                        _generationState.value = GenerationUiState.Error("Nadi AI returned an empty response. Please try again.")
                    } else {
                        repository.addMessage(
                            userId = currentUserId,
                            chatId = chatId,
                            role = "model",
                            text = fullReply,
                            mode = mode,
                            hasGeneratedImage = false,
                            newMessageCount = countAfterUser + 1L
                        )
                        _generationState.value = GenerationUiState.Idle
                    }
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI generation timed out", e)
                val msg = if (mode == NadiMode.IMAGE) {
                    "Image generation timed out after 60 seconds. Please try a simpler prompt."
                } else {
                    "Response timed out. Please check your connection and try again."
                }
                _generationState.value = GenerationUiState.Error(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI generation failed", e)
                _generationState.value = GenerationUiState.Error(
                    e.localizedMessage ?: "Something went wrong while contacting Nadi AI."
                )
            } finally {
                activeGenerationJob = null
            }
        }
    }

    private suspend fun saveBitmapLocally(messageId: String, bitmap: Bitmap) {
        withContext(Dispatchers.IO) {
            runCatching {
                if (!imagesDir.exists()) imagesDir.mkdirs()
                val file = File(imagesDir, "$messageId.png")
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
            }.onFailure { err ->
                Log.w(TAG, "Failed to cache generated image locally", err)
            }
        }
    }

    private fun buildChatTitle(prompt: String, attachmentName: String?, mode: NadiMode): String {
        val raw = prompt.replace('\n', ' ').trim()
        if (raw.isNotEmpty()) {
            return if (raw.length <= 44) raw else raw.take(44).trimEnd() + "…"
        }
        if (!attachmentName.isNullOrBlank()) {
            return "Analysis: ${attachmentName.take(32)}"
        }
        return "${mode.label} Session"
    }

    fun renameChat(chatId: String, newTitle: String) {
        viewModelScope.launch {
            val res = repository.renameChat(currentUserId, chatId, newTitle)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to rename chat.")
            }
        }
    }

    fun togglePinChat(chatId: String, pinned: Boolean) {
        viewModelScope.launch {
            val res = repository.togglePinChat(currentUserId, chatId, pinned)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to update pin state.")
            }
        }
    }

    fun deleteChat(chatId: String) {
        viewModelScope.launch {
            if (_activeChatId.value == chatId) {
                _activeChatId.value = null
            }
            val res = repository.deleteChat(currentUserId, chatId)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to delete chat.")
            } else {
                showMessage("Conversation deleted.")
            }
        }
    }

    fun addMemory(fact: String, category: MemoryCategory) {
        val clean = fact.trim()
        if (clean.length < 2) {
            showMessage("Please enter at least 2 characters for a memory.")
            return
        }
        viewModelScope.launch {
            val res = repository.addMemory(currentUserId, clean, category)
            if (res.isSuccess) {
                showMessage("Saved to Memory Bank.")
            } else {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to save memory.")
            }
        }
    }

    fun updateMemory(memoryId: String, fact: String, category: MemoryCategory, active: Boolean) {
        viewModelScope.launch {
            val res = repository.updateMemory(currentUserId, memoryId, fact, category, active)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to update memory.")
            }
        }
    }

    fun toggleMemory(memoryId: String, active: Boolean) {
        viewModelScope.launch {
            val res = repository.toggleMemoryActive(currentUserId, memoryId, active)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to toggle memory.")
            }
        }
    }

    fun deleteMemory(memoryId: String) {
        viewModelScope.launch {
            val res = repository.deleteMemory(currentUserId, memoryId)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Failed to delete memory.")
            }
        }
    }

    fun extractMemoriesFromCurrentChat() {
        val messages = (messagesState.value as? DataState.Success)?.data.orEmpty()
        if (messages.isEmpty()) {
            showMessage("Send a few messages first so Nadi AI can extract helpful memories.")
            return
        }
        val existingMemories = (memoriesState.value as? DataState.Success)?.data.orEmpty()
        viewModelScope.launch {
            _controls.update { it.copy(extractingMemories = true) }
            try {
                val extracted = aiService.extractMemoriesFromConversation(messages, existingMemories)
                if (extracted.isEmpty()) {
                    showMessage("No new personal facts found in this chat.")
                } else {
                    var addedCount = 0
                    for (candidate in extracted) {
                        val res = repository.addMemory(currentUserId, candidate.fact, candidate.category)
                        if (res.isSuccess) addedCount++
                    }
                    showMessage("Added $addedCount new ${if (addedCount == 1) "memory" else "memories"} to Memory Bank.")
                }
            } catch (e: TimeoutCancellationException) {
                showMessage("Memory extraction timed out. Please try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Memory extraction failed", e)
                showMessage(e.localizedMessage ?: "Memory extraction failed.")
            } finally {
                _controls.update { it.copy(extractingMemories = false) }
            }
        }
    }

    fun updatePreferences(language: PreferredLanguage, darkTheme: Boolean) {
        viewModelScope.launch {
            val res = repository.updatePreferences(currentUserId, language, darkTheme)
            if (res.isFailure) {
                showMessage(res.exceptionOrNull()?.localizedMessage ?: "Could not update preferences.")
            }
        }
    }

    companion object {
        fun provideFactory(
            databaseId: String,
            currentUserId: String,
            initialDisplayName: String,
            imagesDir: File
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val db = FirebaseFirestore.getInstance(databaseId)
                NadiViewModel(
                    repository = NadiFirestoreRepository(db),
                    aiService = NadiAiService(),
                    currentUserId = currentUserId,
                    initialDisplayName = initialDisplayName,
                    imagesDir = imagesDir
                )
            }
        }
    }
}
