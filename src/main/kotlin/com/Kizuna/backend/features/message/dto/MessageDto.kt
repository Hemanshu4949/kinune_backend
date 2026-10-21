package com.kizuna.backend.features.message.dto

import com.kizuna.backend.features.message.MessageEntity
import com.kizuna.backend.features.message.MessageType
import java.util.UUID

data class MessageDto(
    val id: UUID,
    val clientTempId: String? = null,
    val chatId: UUID,
    val senderId: UUID?,
    val type: MessageType,
    val content: String?,
    val mediaUrl: String?,
    val metadata: Map<String, Any>?,
    val createdAt: String,
    val isOutgoing: Boolean
) {
    companion object {
        fun fromEntity(
            entity: MessageEntity, 
            currentUserId: UUID,
            mediaStorageService: com.kizuna.backend.features.chat.MediaStorageService? = null,
            clientTempId: String? = null
        ): MessageDto {
            val resolvedMediaUrl = entity.mediaUrl?.let { url ->
                mediaStorageService?.generatePreSignedGetUrl(url) ?: url
            }
            
            return MessageDto(
                id = entity.id,
                clientTempId = clientTempId,
                chatId = entity.chatId,
                senderId = entity.senderId,
                type = entity.type,
                content = entity.content,
                mediaUrl = resolvedMediaUrl,
                metadata = entity.metadata,
                createdAt = entity.createdAt.toString(),
                isOutgoing = entity.senderId == currentUserId
            )
        }
    }
}

data class MessageAckDto(
    val clientTempId: String?,
    val realId: UUID,
    val status: String = "SENT",
    val createdAt: String
)
