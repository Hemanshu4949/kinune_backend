package com.kizuna.backend.features.chat.controller

import com.kizuna.backend.features.chat.ChatService
import com.kizuna.backend.features.chat.dto.ChatSummaryDto
import com.kizuna.backend.features.chat.dto.CreateGroupPayload
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*
import java.util.UUID

@RestController
@RequestMapping("/api/chats")
@CrossOrigin(origins = ["*"])
class ChatController(
    private val chatService: ChatService
) {

    @GetMapping
    fun getChats(@RequestParam currentUserId: UUID): ResponseEntity<List<ChatSummaryDto>> {
        val summaries = chatService.getChatSummaries(currentUserId)
        return ResponseEntity.ok(summaries)
    }

    @PostMapping("/direct")
    fun getOrCreateDirectChat(
        @RequestParam currentUserId: UUID,
        @RequestParam targetUserId: UUID
    ): ResponseEntity<Map<String, UUID>> {
        val chatId = chatService.getOrCreateDirectChat(currentUserId, targetUserId)
        return ResponseEntity.ok(mapOf("chatId" to chatId))
    }

    @PostMapping("/group")
    fun createGroupChat(
        @RequestParam currentUserId: UUID,
        @RequestBody payload: CreateGroupPayload
    ): ResponseEntity<Map<String, UUID>> {
        val chatId = chatService.createGroupChat(
            title = payload.title,
            avatarUrl = payload.avatarUrl,
            creatorId = currentUserId,
            participantIds = payload.participantIds
        )
        return ResponseEntity.ok(mapOf("chatId" to chatId))
    }

    @PutMapping("/{chatId}/read-receipt")
    fun updateReadReceipt(
        @PathVariable chatId: UUID,
        @RequestParam currentUserId: UUID,
        @RequestBody payload: ReadReceiptPayload
    ): ResponseEntity<Void> {
        val rawMessageId = payload.lastSeenMessageId?.trim()

        // Gracefully ignore temporary optimistic UI IDs (e.g., "temp_12345") or blank IDs
        if (rawMessageId.isNullOrBlank() || rawMessageId.startsWith("temp_")) {
            return ResponseEntity.ok().build()
        }

        // Gracefully handle unparseable UUID strings without throwing 500 error
        val messageUuid = runCatching { UUID.fromString(rawMessageId) }.getOrNull()
            ?: return ResponseEntity.ok().build()

        try {
            chatService.updateReadReceipt(chatId, currentUserId, messageUuid)
        } catch (e: IllegalArgumentException) {
            // Silently handle if message does not exist or user is not a participant
            return ResponseEntity.ok().build()
        }

        return ResponseEntity.ok().build()
    }
}

data class ReadReceiptPayload(
    val lastSeenMessageId: String? = null
) {
    constructor(uuid: UUID) : this(uuid.toString())
}

