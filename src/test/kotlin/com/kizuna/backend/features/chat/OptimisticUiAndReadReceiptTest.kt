package com.kizuna.backend.features.chat

import com.kizuna.backend.features.chat.controller.ChatController
import com.kizuna.backend.features.chat.controller.ReadReceiptPayload
import com.kizuna.backend.features.message.MessageController
import com.kizuna.backend.features.message.MessageService
import com.kizuna.backend.features.message.MessageType
import com.kizuna.backend.features.message.dto.MessageDto
import com.kizuna.backend.features.message.dto.SendMessagePayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import org.springframework.http.HttpStatus
import org.springframework.messaging.simp.SimpMessagingTemplate
import java.time.Instant
import java.util.UUID

class OptimisticUiAndReadReceiptTest {

    private val chatService = mock(ChatService::class.java)
    private val messageService = mock(MessageService::class.java)
    private val messagingTemplate = mock(SimpMessagingTemplate::class.java)

    private val chatController = ChatController(chatService)
    private val messageController = MessageController(messageService, chatService, messagingTemplate)

    @Test
    fun `test STOMP message ack returns permanent UUID and clientTempId`() {
        val chatId = UUID.randomUUID()
        val senderId = UUID.randomUUID()
        val tempId = "temp_12345"
        val realId = UUID.randomUUID()
        val createdAt = Instant.now().toString()

        val payload = SendMessagePayload(
            chatId = chatId,
            senderId = senderId,
            content = "Optimistic message test",
            clientTempId = tempId
        )

        val savedDto = MessageDto(
            id = realId,
            clientTempId = tempId,
            chatId = chatId,
            senderId = senderId,
            type = MessageType.TEXT,
            content = "Optimistic message test",
            mediaUrl = null,
            metadata = null,
            createdAt = createdAt,
            isOutgoing = true
        )

        `when`(messageService.sendMessage(payload, senderId)).thenReturn(savedDto)

        val ack = messageController.handleWebSocketMessage(payload)

        assertEquals(tempId, ack.clientTempId)
        assertEquals(realId, ack.realId)
        assertEquals("SENT", ack.status)
        assertEquals(createdAt, ack.createdAt)
    }

    @Test
    fun `test read receipt with temporary temp_ ID is ignored gracefully with 200 OK`() {
        val chatId = UUID.randomUUID()
        val userId = UUID.randomUUID()
        val payload = ReadReceiptPayload(lastSeenMessageId = "temp_abc123")

        val response = chatController.updateReadReceipt(chatId, userId, payload)

        assertEquals(HttpStatus.OK, response.statusCode)
        verifyNoInteractions(chatService)
    }

    @Test
    fun `test read receipt with invalid non-UUID string is ignored gracefully with 200 OK`() {
        val chatId = UUID.randomUUID()
        val userId = UUID.randomUUID()
        val payload = ReadReceiptPayload(lastSeenMessageId = "not-a-valid-uuid")

        val response = chatController.updateReadReceipt(chatId, userId, payload)

        assertEquals(HttpStatus.OK, response.statusCode)
        verifyNoInteractions(chatService)
    }

    @Test
    fun `test read receipt with valid UUID invokes chatService`() {
        val chatId = UUID.randomUUID()
        val userId = UUID.randomUUID()
        val messageId = UUID.randomUUID()
        val payload = ReadReceiptPayload(lastSeenMessageId = messageId.toString())

        val response = chatController.updateReadReceipt(chatId, userId, payload)

        assertEquals(HttpStatus.OK, response.statusCode)
        verify(chatService, times(1)).updateReadReceipt(chatId, userId, messageId)
    }
}
