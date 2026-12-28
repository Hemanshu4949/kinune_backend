package com.kizuna.backend.features.notification

import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.*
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

            val androidConfig = AndroidConfig.builder()
                .setPriority(AndroidConfig.Priority.HIGH)
                .setNotification(
                    AndroidNotification.builder()
                        .setSound("default")
                        .setChannelId("chat_messages")
                        .setClickAction("FLUTTER_NOTIFICATION_CLICK")
                        .build()
                )
                .build()

            val apnsConfig = ApnsConfig.builder()
                .putHeader("apns-priority", "10")
                .setAps(
                    Aps.builder()
                        .setSound("default")
                        .setBadge(1)
                        .build()
                )
                .build()

            val message = Message.builder()
                .setToken(recipientToken)
                .setNotification(notification)
                .setAndroidConfig(androidConfig)
                .setApnsConfig(apnsConfig)
                .putData("chatId", chatId)
                .putData("senderName", senderName)
                .putData("messagePreview", messagePreview)
                .putData("type", "chat")
                .putData("click_action", "FLUTTER_NOTIFICATION_CLICK")
                .build()

            val response = FirebaseMessaging.getInstance().send(message)
            val maskedToken = if (recipientToken.length > 8) "...${recipientToken.takeLast(8)}" else "***"
            logger.info("Successfully sent FCM message $response to token $maskedToken")
        } catch (e: FirebaseMessagingException) {
            val maskedToken = if (recipientToken.length > 8) "...${recipientToken.takeLast(8)}" else "***"
            if (e.messagingErrorCode == MessagingErrorCode.UNREGISTERED || e.messagingErrorCode == MessagingErrorCode.INVALID_ARGUMENT) {
                logger.warn("FCM token $maskedToken is invalid or unregistered (code: {}). Client should refresh token.", e.messagingErrorCode)
            } else {
                logger.error("FirebaseMessagingException sending notification to token $maskedToken: ${e.message}")
            }
        } catch (e: Exception) {
            logger.error("Error sending FCM notification for chatId: $chatId", e)
        }
    }

    fun sendMulticastNotification(
        recipientTokens: List<String>,
        senderName: String,
        messagePreview: String,
        chatId: String
    ) {
        val validTokens = recipientTokens.filter { it.isNotBlank() }
        if (validTokens.isEmpty()) return

        if (FirebaseApp.getApps().isEmpty()) {
            logger.debug("Skipping multicast FCM send: FirebaseApp is not initialized")
            return
        }

        try {
            val notification = Notification.builder()
                .setTitle(senderName)
                .setBody(messagePreview)
                .build()

            val androidConfig = AndroidConfig.builder()
                .setPriority(AndroidConfig.Priority.HIGH)
                .setNotification(
                    AndroidNotification.builder()
                        .setSound("default")
                        .setChannelId("chat_messages")
                        .setClickAction("FLUTTER_NOTIFICATION_CLICK")
                        .build()
                )
                .build()

            val apnsConfig = ApnsConfig.builder()
                .putHeader("apns-priority", "10")
                .setAps(
                    Aps.builder()
                        .setSound("default")
                        .setBadge(1)
                        .build()
                )
                .build()

            // Firebase multicast supports up to 500 tokens per batch
            validTokens.chunked(500).forEach { batch ->
                val multicastMessage = MulticastMessage.builder()
                    .addAllTokens(batch)
                    .setNotification(notification)
                    .setAndroidConfig(androidConfig)
                    .setApnsConfig(apnsConfig)
                    .putData("chatId", chatId)
                    .putData("senderName", senderName)
                    .putData("messagePreview", messagePreview)
                    .putData("type", "chat")
                    .putData("click_action", "FLUTTER_NOTIFICATION_CLICK")
                    .build()

                val batchResponse = FirebaseMessaging.getInstance().sendEachForMulticast(multicastMessage)
                logger.info("Multicast FCM sent: ${batchResponse.successCount} succeeded, ${batchResponse.failureCount} failed out of ${batch.size}")
            }
        } catch (e: Exception) {
            logger.error("Error sending multicast FCM notification for chatId: $chatId", e)
        }
    }

    fun sendTestNotification(token: String, title: String, body: String): String {
        if (FirebaseApp.getApps().isEmpty()) {
            throw IllegalStateException("Firebase is not initialized. Please configure credentials.")
        }

        val notification = Notification.builder()
            .setTitle(title)
            .setBody(body)
            .build()

        val message = Message.builder()
            .setToken(token.trim())
            .setNotification(notification)
            .putData("type", "test")
            .build()

        return FirebaseMessaging.getInstance().send(message)
    }
}
