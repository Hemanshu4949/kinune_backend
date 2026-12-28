package com.kizuna.backend.features.message

import com.kizuna.backend.features.message.dto.MessageDto
import com.kizuna.backend.features.message.dto.SendMessagePayload
import com.github.f4b6a3.uuid.UuidCreator
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.util.UUID

import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture

@Service
class MessageService(
    private val messageRepository: MessageRepository,
    private val messagingTemplate: SimpMessagingTemplate,
    private val mediaStorageService: com.kizuna.backend.features.chat.MediaStorageService,
    private val chatParticipantRepository: com.kizuna.backend.features.chat.Repository.ChatParticipantRepository,
    private val userRepository: com.kizuna.backend.features.user.UserRepository,
    private val fcmNotificationService: com.kizuna.backend.features.notification.FcmNotificationService
) {
    private val logger = LoggerFactory.getLogger(MessageService::class.java)

    @Transactional
    fun sendMessage(payload: SendMessagePayload, currentUserId: UUID): MessageDto {
        val message = MessageEntity(
            id = UuidCreator.getTimeOrderedEpoch(),
            chatId = payload.chatId,
            senderId = currentUserId,
            type = payload.type ?: MessageType.TEXT,
            content = payload.content,
            mediaUrl = payload.mediaUrl,
            metadata = payload.metadata,
            createdAt = Instant.now()
        )

        val savedMessage = messageRepository.save(message)
        val messageDto = MessageDto.fromEntity(savedMessage, currentUserId, mediaStorageService, payload.clientTempId)

        // WebSocket broadcast for active UI subscribers
        messagingTemplate.convertAndSend("/topic/chat.${payload.chatId}", messageDto)
        
        // Asynchronous silent FCM data push for background sync
        CompletableFuture.runAsync {
            try {
                val participants = chatParticipantRepository.findParticipantsForChats(listOf(payload.chatId))
                val sender = userRepository.findById(currentUserId).orElse(null)
                val senderName = sender?.displayName ?: "Someone"
                
                val preview = payload.content?.takeIf { it.isNotBlank() } ?: when (payload.type) {
                    MessageType.IMAGE -> "📷 Photo"
                    MessageType.VIDEO -> "🎥 Video"
                    MessageType.AUDIO -> "🎵 Voice message"
                    MessageType.DOCUMENT -> "📄 Document"
                    else -> "Sent an attachment"
                }

                val recipientIds = participants.filter { it.userId != currentUserId }.map { it.userId }
                if (recipientIds.isNotEmpty()) {
                    fcmNotificationService.sendSilentPushToUsers(
                        userIds = recipientIds,
                        chatId = payload.chatId.toString(),
                        senderName = senderName,
                        preview = preview
                    )
                }
            } catch (e: Exception) {
                logger.error("Failed to dispatch background silent push for chatId: ${payload.chatId}", e)
            }
        }

        return messageDto
    }
}
