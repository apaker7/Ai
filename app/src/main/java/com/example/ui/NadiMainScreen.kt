package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ViewSidebar
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.auth.signOutUser
import com.example.data.FileAttachmentHelper
import com.example.data.MemoryCategory
import com.example.data.PreferredLanguage
import com.example.ui.components.ChatMessageArea
import com.example.ui.components.MemoryBankSheet
import com.example.ui.components.NadiComposerBar
import com.example.ui.components.NadiSidebarContent
import com.example.viewmodel.DataState
import com.example.viewmodel.GenerationUiState
import com.example.viewmodel.NadiViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun NadiMainScreen(
    viewModel: NadiViewModel,
    userDisplayName: String,
    userEmail: String?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val profile by viewModel.profileState.collectAsStateWithLifecycle()
    val chatsState by viewModel.chatsState.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val memoriesState by viewModel.memoriesState.collectAsStateWithLifecycle()
    val activeChatId by viewModel.activeChatId.collectAsStateWithLifecycle()
    val controls by viewModel.controls.collectAsStateWithLifecycle()
    val generationState by viewModel.generationState.collectAsStateWithLifecycle()
    val generatedBitmaps by viewModel.generatedBitmaps.collectAsStateWithLifecycle()

    val chats = (chatsState as? DataState.Success)?.data.orEmpty()
    val messages = (messagesState as? DataState.Success)?.data.orEmpty()
    val memories = (memoriesState as? DataState.Success)?.data.orEmpty()
    val activeMemoryCount = remember(memories) { memories.count { it.active } }

    val preferredLanguage = PreferredLanguage.fromKey(profile?.preferredLanguage)
    val darkTheme = profile?.darkTheme ?: false
    val activeChat = remember(chats, activeChatId) { chats.firstOrNull { it.id == activeChatId } }
    val userFirstName = remember(userDisplayName) {
        userDisplayName.trim().substringBefore(" ").ifBlank { "Friend" }
    }

    var showMemoryBank by remember { mutableStateOf(false) }
    var wideSidebarVisible by remember { mutableStateOf(true) }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }

    // Surface snackbar messages cleanly
    LaunchedEffect(controls.snackbarMessage) {
        val msg = controls.snackbarMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeSnackbar()
        }
    }

    // Play-policy-compliant Zero-Permission Android Photo Picker
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    FileAttachmentHelper.loadAttachment(context, uri)
                }
                result.onSuccess { attachment ->
                    viewModel.setPendingAttachment(attachment)
                }.onFailure { err ->
                    viewModel.showMessage(err.localizedMessage ?: "Failed to attach photo.")
                }
            }
        }
    }

    // Play-policy-compliant SAF Document Picker (PDF, code, text, images)
    val documentPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    FileAttachmentHelper.loadAttachment(context, uri)
                }
                result.onSuccess { attachment ->
                    viewModel.setPendingAttachment(attachment)
                }.onFailure { err ->
                    viewModel.showMessage(err.localizedMessage ?: "Failed to read file.")
                }
            }
        }
    }

    BackHandler(enabled = showMemoryBank || drawerState.isOpen) {
        when {
            showMemoryBank -> showMemoryBank = false
            drawerState.isOpen -> scope.launch { drawerState.close() }
        }
    }

    val isBusy = generationState is GenerationUiState.Thinking ||
        generationState is GenerationUiState.Streaming ||
        generationState is GenerationUiState.GeneratingImage

    val sidebarComposable: @Composable (Boolean) -> Unit = { closeDrawerOnAction ->
        NadiSidebarContent(
            chats = chats,
            activeChatId = activeChatId,
            searchQuery = controls.searchQuery,
            activeMemoryCount = activeMemoryCount,
            userDisplayName = userDisplayName,
            userEmail = userEmail,
            preferredLanguage = preferredLanguage,
            darkTheme = darkTheme,
            onSearchQueryChange = viewModel::updateSearchQuery,
            onNewChat = {
                viewModel.startNewChat()
                if (closeDrawerOnAction) scope.launch { drawerState.close() }
            },
            onSelectChat = { chat ->
                viewModel.selectChat(chat)
                if (closeDrawerOnAction) scope.launch { drawerState.close() }
            },
            onRenameChat = viewModel::renameChat,
            onTogglePinChat = viewModel::togglePinChat,
            onDeleteChat = viewModel::deleteChat,
            onOpenMemoryBank = {
                showMemoryBank = true
                if (closeDrawerOnAction) scope.launch { drawerState.close() }
            },
            onChangeLanguage = { lang -> viewModel.updatePreferences(lang, darkTheme) },
            onToggleDarkTheme = { viewModel.updatePreferences(preferredLanguage, !darkTheme) },
            onSignOut = {
                viewModel.stopGeneration()
                signOutUser(credentialManager, scope)
            },
            modifier = Modifier.width(292.dp)
        )
    }

    val chatPaneContent: @Composable (Boolean) -> Unit = { isWideLayout ->
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                NadiTopBar(
                    title = activeChat?.title ?: stringResource(R.string.app_name),
                    modeLabel = controls.activeMode.label,
                    activeMemoryCount = activeMemoryCount,
                    isWideLayout = isWideLayout,
                    onToggleSidebar = {
                        if (isWideLayout) {
                            wideSidebarVisible = !wideSidebarVisible
                        } else {
                            scope.launch { drawerState.open() }
                        }
                    },
                    onOpenMemory = { showMemoryBank = true },
                    onNewChat = { viewModel.startNewChat() }
                )
            },
            bottomBar = {
                NadiComposerBar(
                    controls = controls,
                    isBusy = isBusy,
                    onTextChange = viewModel::updateComposerText,
                    onSelectMode = viewModel::selectMode,
                    onUpdateTranslateConfig = viewModel::updateTranslateConfig,
                    onSwapTranslate = viewModel::swapTranslateLanguages,
                    onSelectImageAspect = viewModel::selectImageAspect,
                    onPickPhoto = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onPickDocument = {
                        documentPickerLauncher.launch(
                            arrayOf(
                                "application/pdf",
                                "text/*",
                                "application/json",
                                "application/xml",
                                "image/*"
                            )
                        )
                    },
                    onClearAttachment = { viewModel.setPendingAttachment(null) },
                    onSend = viewModel::sendPrompt,
                    onStop = viewModel::stopGeneration
                )
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                ChatMessageArea(
                    messages = messages,
                    generationState = generationState,
                    generatedBitmaps = generatedBitmaps,
                    userFirstName = userFirstName,
                    activeMemoryCount = activeMemoryCount,
                    onStarterClick = viewModel::sendStarterPrompt,
                    onSaveSnippetToMemory = { snippet ->
                        viewModel.addMemory(snippet, MemoryCategory.GENERAL)
                    },
                    onSaveBitmapToGallery = { bitmap ->
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                FileAttachmentHelper.saveBitmapToGallery(context, bitmap)
                            }
                            res.onSuccess { name ->
                                viewModel.showMessage("Saved image to Gallery ($name)")
                            }.onFailure { err ->
                                viewModel.showMessage(err.localizedMessage ?: "Failed to save image.")
                            }
                        }
                    },
                    onDismissError = viewModel::clearGenerationError
                )
            }
        }
    }

    // Adaptive Layout: Permanent Collapsible Sidebar on Laptops/Tablets (>= 840dp), Drawer on Phones
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWideScreen = maxWidth >= 840.dp
        if (isWideScreen) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (wideSidebarVisible) {
                    sidebarComposable(false)
                    VerticalDivider(color = MaterialTheme.colorScheme.outline)
                }
                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    chatPaneContent(true)
                }
            }
        } else {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ModalDrawerSheet(
                        drawerContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        windowInsets = WindowInsets(0, 0, 0, 0)
                    ) {
                        sidebarComposable(true)
                    }
                }
            ) {
                chatPaneContent(false)
            }
        }
    }

    if (showMemoryBank) {
        MemoryBankSheet(
            memories = memories,
            isExtracting = controls.extractingMemories,
            hasActiveChatMessages = messages.isNotEmpty(),
            onDismiss = { showMemoryBank = false },
            onAddMemory = viewModel::addMemory,
            onToggleMemory = viewModel::toggleMemory,
            onDeleteMemory = viewModel::deleteMemory,
            onAutoExtract = viewModel::extractMemoriesFromCurrentChat
        )
    }
}

@Composable
private fun NadiTopBar(
    title: String,
    modeLabel: String,
    activeMemoryCount: Int,
    isWideLayout: Boolean,
    onToggleSidebar: () -> Unit,
    onOpenMemory: () -> Unit,
    onNewChat: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onToggleSidebar,
                modifier = Modifier.testTag("toggle_sidebar_button")
            ) {
                Icon(
                    imageVector = if (isWideLayout) Icons.AutoMirrored.Outlined.ViewSidebar else Icons.Outlined.Menu,
                    contentDescription = stringResource(R.string.open_menu),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Nadi AI · $modeLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Quick Memory Pill
            Surface(
                onClick = onOpenMemory,
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.testTag("top_memory_pill")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = stringResource(R.string.memory_bank),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "$activeMemoryCount",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.width(4.dp))

            IconButton(
                onClick = onNewChat,
                modifier = Modifier.testTag("top_new_chat_button")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Add,
                    contentDescription = stringResource(R.string.new_chat),
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
