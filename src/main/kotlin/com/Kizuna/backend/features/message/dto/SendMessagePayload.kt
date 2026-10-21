package com.kizuna.backend.features.message.dto

import com.kizuna.backend.features.message.MessageType
import java.util.UUID

data class SendMessagePayload(
    val chatId: UUID,
    val senderId: UUID,
    val type: MessageType? = null,
    val content: String? = null,
    val mediaUrl: String? = null,
    val metadata: Map<String, Any>? = null,
    val clientTempId: String? = null
)
