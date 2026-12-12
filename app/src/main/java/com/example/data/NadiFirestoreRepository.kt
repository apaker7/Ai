package com.example.data

import android.content.Context
import com.example.R
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await

class NadiFirestoreRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private fun requireUserId(expectedUid: String? = null): String {
        val uid = auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
        if (expectedUid != null) {
            check(uid == expectedUid) { "Signed-in user changed; refusing cross-user operation." }
        }
        return uid
    }

    fun observeProfile(userId: String): Flow<UserProfile?> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid"
        emitAll(
            db.collection("users").document(uid)
                .snapshots()
                .map { snapshot ->
                    if (snapshot.exists()) {
                        snapshot.toObject(
                            UserProfile::class.java,
                            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                        )
                    } else null
                }
                .catch { error ->
                    handleStreamError(error, OperationType.GET, path, uid)
                    throw error
                }
        )
    }

    suspend fun ensureUserProfile(userId: String, displayName: String): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            val docRef = db.collection("users").document(uid)
            val snapshot = docRef.get().await()
            if (!snapshot.exists()) {
                val safeName = displayName.trim().ifBlank { "Nadi User" }.take(80)
                val payload = mapOf(
                    "userId" to uid,
                    "displayName" to safeName,
                    "preferredLanguage" to PreferredLanguage.EN.key,
                    "darkTheme" to false,
                    "createdAt" to FieldValue.serverTimestamp(),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
                docRef.set(payload).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, path)
            Result.failure(e)
        }
    }

    suspend fun updatePreferences(
        userId: String,
        preferredLanguage: PreferredLanguage,
        darkTheme: Boolean
    ): Result<Unit> {
        val path = "users/$userId"
        return try {
            val uid = requireUserId(userId)
            db.collection("users").document(uid).update(
                mapOf(
                    "preferredLanguage" to preferredLanguage.key,
                    "darkTheme" to darkTheme,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    fun observeChats(userId: String): Flow<List<ChatSession>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/chats"
        emitAll(
            db.collection("users").document(uid).collection("chats")
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatSession::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    ).sortedWith(
                        compareByDescending<ChatSession> { it.pinned }
                            .thenByDescending { it.updatedAt?.seconds ?: Long.MAX_VALUE }
                    )
                }
                .catch { error ->
                    handleStreamError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeMessages(userId: String, chatId: String): Flow<List<ChatMessage>> = flow {
        val uid = requireUserId(userId)
        require(chatId.isNotBlank()) { "Chat ID cannot be blank" }
        val path = "users/$uid/chats/$chatId/messages"
        emitAll(
            db.collection("users").document(uid)
                .collection("chats").document(chatId)
                .collection("messages")
                .orderBy("createdAt", Query.Direction.ASCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ChatMessage::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    handleStreamError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    fun observeMemories(userId: String): Flow<List<UserMemory>> = flow {
        val uid = requireUserId(userId)
        val path = "users/$uid/memories"
        emitAll(
            db.collection("users").document(uid).collection("memories")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        UserMemory::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
                }
                .catch { error ->
                    handleStreamError(error, OperationType.LIST, path, uid)
                    throw error
                }
        )
    }

    suspend fun createChat(
        userId: String,
        title: String,
        mode: NadiMode,
        lastMessagePreview: String = ""
    ): Result<String> {
        var docPath = "users/$userId/chats"
        return try {
            val uid = requireUserId(userId)
            val safeTitle = title.trim().ifBlank { "New Chat" }.take(120)
            val safePreview = lastMessagePreview.trim().take(240)
            val docRef = db.collection("users").document(uid).collection("chats").document()
            docPath = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "title" to safeTitle,
                "mode" to mode.key,
                "lastMessagePreview" to safePreview,
                "messageCount" to 0L,
                "pinned" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun addMessage(
        userId: String,
        chatId: String,
        role: String,
        text: String,
        mode: NadiMode,
        attachmentName: String? = null,
        attachmentMime: String? = null,
        hasGeneratedImage: Boolean = false,
        imagePrompt: String? = null,
        updateTitle: String? = null,
        newMessageCount: Long
    ): Result<String> {
        var docPath = "users/$userId/chats/$chatId/messages"
        return try {
            val uid = requireUserId(userId)
            require(chatId.isNotBlank()) { "Chat ID must not be blank" }
            require(role == "user" || role == "model") { "Invalid message role: $role" }

            val chatRef = db.collection("users").document(uid).collection("chats").document(chatId)
            val msgRef = chatRef.collection("messages").document()
            docPath = msgRef.path

            val safeText = text.take(32000)
            val safePreview = safeText.replace('\n', ' ').trim().take(240)

            val rawMessagePayload = mapOf(
                "userId" to uid,
                "chatId" to chatId,
                "role" to role,
                "text" to safeText,
                "mode" to mode.key,
                "attachmentName" to attachmentName?.trim()?.take(256)?.takeIf { it.isNotEmpty() },
                "attachmentMime" to attachmentMime?.trim()?.take(128)?.takeIf { it.isNotEmpty() },
                "hasGeneratedImage" to hasGeneratedImage,
                "imagePrompt" to imagePrompt?.trim()?.take(1000)?.takeIf { it.isNotEmpty() },
                "createdAt" to FieldValue.serverTimestamp()
            )
            @Suppress("UNCHECKED_CAST")
            val messagePayload = rawMessagePayload.filterValues { it != null } as Map<String, Any>

            val chatUpdate = mutableMapOf<String, Any>(
                "mode" to mode.key,
                "lastMessagePreview" to safePreview,
                "messageCount" to newMessageCount.coerceIn(0L, 10000L),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (!updateTitle.isNullOrBlank()) {
                chatUpdate["title"] = updateTitle.trim().take(120)
            }

            val batch = db.batch()
            batch.set(msgRef, messagePayload)
            batch.update(chatRef, chatUpdate)
            batch.commit().await()
            Result.success(msgRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docPath)
            Result.failure(e)
        }
    }

    suspend fun renameChat(userId: String, chatId: String, newTitle: String): Result<Unit> {
        val path = "users/$userId/chats/$chatId"
        return try {
            val uid = requireUserId(userId)
            require(chatId.isNotBlank()) { "Chat ID cannot be blank" }
            val safeTitle = newTitle.trim().take(120)
            require(safeTitle.isNotEmpty()) { "Chat title cannot be empty" }
            db.collection("users").document(uid).collection("chats").document(chatId).update(
                mapOf(
                    "title" to safeTitle,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun togglePinChat(userId: String, chatId: String, pinned: Boolean): Result<Unit> {
        val path = "users/$userId/chats/$chatId"
        return try {
            val uid = requireUserId(userId)
            require(chatId.isNotBlank()) { "Chat ID cannot be blank" }
            db.collection("users").document(uid).collection("chats").document(chatId).update(
                mapOf(
                    "pinned" to pinned,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteChat(userId: String, chatId: String): Result<Unit> {
        val path = "users/$userId/chats/$chatId"
        return try {
            val uid = requireUserId(userId)
            require(chatId.isNotBlank()) { "Chat ID cannot be blank" }
            val chatRef = db.collection("users").document(uid).collection("chats").document(chatId)
            val messages = chatRef.collection("messages").get().await()
            val batch = db.batch()
            for (doc in messages.documents) {
                batch.delete(doc.reference)
            }
            batch.delete(chatRef)
            batch.commit().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    suspend fun addMemory(
        userId: String,
        fact: String,
        category: MemoryCategory
    ): Result<String> {
        var docPath = "users/$userId/memories"
        return try {
            val uid = requireUserId(userId)
            val cleanFact = fact.trim().take(300)
            require(cleanFact.length >= 2) { "Memory fact must be at least 2 characters." }
            val docRef = db.collection("users").document(uid).collection("memories").document()
            docPath = docRef.path
            val payload = mapOf(
                "userId" to uid,
                "fact" to cleanFact,
                "category" to category.key,
                "active" to true,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docPath)
            Result.failure(e)
        }
    }

    suspend fun updateMemory(
        userId: String,
        memoryId: String,
        fact: String,
        category: MemoryCategory,
        active: Boolean
    ): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID cannot be blank" }
            val cleanFact = fact.trim().take(300)
            require(cleanFact.length >= 2) { "Memory fact must be at least 2 characters." }
            db.collection("users").document(uid).collection("memories").document(memoryId).update(
                mapOf(
                    "fact" to cleanFact,
                    "category" to category.key,
                    "active" to active,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun toggleMemoryActive(
        userId: String,
        memoryId: String,
        active: Boolean
    ): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID cannot be blank" }
            db.collection("users").document(uid).collection("memories").document(memoryId).update(
                mapOf(
                    "active" to active,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, path)
            Result.failure(e)
        }
    }

    suspend fun deleteMemory(userId: String, memoryId: String): Result<Unit> {
        val path = "users/$userId/memories/$memoryId"
        return try {
            val uid = requireUserId(userId)
            require(memoryId.isNotBlank()) { "Memory ID cannot be blank" }
            db.collection("users").document(uid).collection("memories").document(memoryId)
                .delete()
                .await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, path)
            Result.failure(e)
        }
    }

    private fun handleStreamError(
        error: Throwable,
        operationType: OperationType,
        path: String,
        uid: String
    ) {
        val firestoreError = generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) {
            throw error
        }
        val exceptionToLog = firestoreError ?: (error as? Exception)
        if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, operationType, path)
        }
    }
}
