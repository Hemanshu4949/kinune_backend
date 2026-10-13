package com.kizuna.backend.features.notification

import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.google.firebase.messaging.Notification
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service

@Service
class PushNotificationService {
    private val logger = LoggerFactory.getLogger(PushNotificationService::class.java)

    fun sendChatNotification(recipientToken: String, senderName: String, messagePreview: String, chatId: String) {
        if (recipientToken.isBlank()) {
            logger.warn("Skipping FCM send: recipientToken is blank")
            return
        }

        if (FirebaseApp.getApps().isEmpty()) {
            logger.debug("Skipping FCM send: FirebaseApp is not initialized")
            return
        }

        try {
            val notification = Notification.builder()
                .setTitle(senderName)
                .setBody(messagePreview)
                .build()

            val message = Message.builder()
                .setToken(recipientToken)
                .setNotification(notification)
                .putData("chatId", chatId)
                .putData("senderName", senderName)
                .build()

            val response = FirebaseMessaging.getInstance().send(message)
            val maskedToken = if (recipientToken.length > 8) "...${recipientToken.takeLast(8)}" else "***"
            logger.info("Successfully sent FCM message $response to token $maskedToken")
        } catch (e: Exception) {
            logger.error("Error sending FCM notification for chatId: $chatId", e)
        }
    }
}
