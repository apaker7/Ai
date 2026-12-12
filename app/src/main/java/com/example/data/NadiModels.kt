package com.example.data

import android.graphics.Bitmap
import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class NadiMode(val key: String, val label: String) {
    CHAT("CHAT", "Chat"),
    CODE("CODE", "Code"),
    TRANSLATE("TRANSLATE", "Translate"),
    IMAGE("IMAGE", "Imagine"),
    FILE("FILE", "Analyze");

    companion object {
        fun fromKey(raw: String?): NadiMode =
            entries.firstOrNull { it.key == raw } ?: CHAT
    }
}

enum class PreferredLanguage(val key: String, val label: String) {
    EN("EN", "English"),
    BM("BM", "Bahasa Melayu"),
    MANGLISH("MANGLISH", "Manglish / Santai"),
    ZH("ZH", "中文 (Mandarin)"),
    TA("TA", "தமிழ் (Tamil)");

    companion object {
        fun fromKey(raw: String?): PreferredLanguage =
            entries.firstOrNull { it.key == raw } ?: EN
    }
}

enum class MemoryCategory(val key: String, val label: String) {
    STUDY("STUDY", "Study"),
    CODING("CODING", "Coding"),
    LANGUAGE("LANGUAGE", "Language"),
    PREFERENCE("PREFERENCE", "Preference"),
    GENERAL("GENERAL", "General");

    companion object {
        fun fromKey(raw: String?): MemoryCategory =
            entries.firstOrNull { it.key == raw } ?: GENERAL
    }
}

enum class ImageAspectPreset(val label: String) {
    SQUARE("1:1 Square"),
    LANDSCAPE("16:9 Wide"),
    PORTRAIT("3:4 Portrait")
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
    @DocumentId val id: String = "",
    val userId: String = "",
    val displayName: String = "Nadi User",
    val preferredLanguage: String = PreferredLanguage.EN.key,
    val darkTheme: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatSession(
    @DocumentId val id: String = "",
    val userId: String = "",
    val title: String = "New Chat",
    val mode: String = NadiMode.CHAT.key,
    val lastMessagePreview: String = "",
    val messageCount: Long = 0L,
    val pinned: Boolean = false,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ChatMessage(
    @DocumentId val id: String = "",
    val userId: String = "",
    val chatId: String = "",
    val role: String = "user",
    val text: String = "",
    val mode: String = NadiMode.CHAT.key,
    val attachmentName: String? = null,
    val attachmentMime: String? = null,
    val hasGeneratedImage: Boolean = false,
    val imagePrompt: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class UserMemory(
    @DocumentId val id: String = "",
    val userId: String = "",
    val fact: String = "",
    val category: String = MemoryCategory.GENERAL.key,
    val active: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

data class PendingAttachment(
    val displayName: String,
    val mimeType: String,
    val bitmap: Bitmap? = null,
    val rawBytes: ByteArray? = null,
    val extractedText: String? = null,
    val sizeBytes: Long = 0L
)
