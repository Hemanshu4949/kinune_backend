package com.kizuna.backend.features.notification

import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.kizuna.backend.features.user.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class FcmNotificationService(
    private val userRepository: UserRepository
) {
    private val logger = LoggerFactory.getLogger(FcmNotificationService::class.java)

    /**
     * Dispatches a silent FCM data message to a user device to trigger background sync.
     * Note: Data message ONLY (no notification payload) so it is delivered directly to
     * KizunaMessagingService.onMessageReceived() on Android.
     */
    fun sendSilentPush(
        userId: UUID, 
        chatId: String, 
        senderName: String? = null, 
        preview: String? = null
    ) {
        if (FirebaseApp.getApps().isEmpty()) {
            logger.debug("Skipping silent push: FirebaseApp is not initialized")
            return
        }

        try {
            val user = userRepository.findById(userId).orElse(null)
            val token = user?.fcmToken
            if (token.isNullOrBlank()) {
                logger.debug("No FCM token found for user {}; skipping silent push", userId)
                return
            }

            val messageBuilder = Message.builder()
                .setToken(token.trim())
                .putData("type", "NEW_MESSAGE")
                .putData("chatId", chatId)

            if (!senderName.isNullOrBlank()) {
                messageBuilder.putData("senderName", senderName)
            }
            if (!preview.isNullOrBlank()) {
                messageBuilder.putData("messagePreview", preview)
            }

            val message = messageBuilder.build()

            // Asynchronous non-blocking dispatch
            val apiFuture = FirebaseMessaging.getInstance().sendAsync(message)
            apiFuture.addListener({
                try {
                    val response = apiFuture.get()
                    val masked = if (token.length > 8) "...${token.takeLast(8)}" else "***"
                    logger.info("Successfully sent silent FCM sync message {} to user {} (token: {})", response, userId, masked)
                } catch (e: Exception) {
                    logger.warn("Async silent FCM push failed for user {}: {}", userId, e.message)
                }
            }, Runnable::run)

        } catch (e: Exception) {
            // Anti-breakage condition: Never let FCM failure affect message flow
            logger.error("Error creating/dispatching silent FCM push for user {}, chatId {}", userId, chatId, e)
        }
    }

    /**
     * Dispatches silent push to multiple users.
     */
    fun sendSilentPushToUsers(
        userIds: List<UUID>, 
        chatId: String, 
        senderName: String? = null, 
        preview: String? = null
    ) {
        userIds.forEach { userId ->
            sendSilentPush(userId, chatId, senderName, preview)
        }
    }
}
