package com.kizuna.backend.features.notification

import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.AndroidConfig
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.Message
import com.kizuna.backend.features.user.UserRepository
import jakarta.annotation.PreDestroy
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Service
class FcmNotificationService(
    private val userRepository: UserRepository
) {
    private val logger = LoggerFactory.getLogger(FcmNotificationService::class.java)

    private val fcmExecutor: ExecutorService = ThreadPoolExecutor(
        2,
        4,
        60L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(256),
        ThreadFactory { r ->
            Thread(r, "fcm-async-dispatch").apply { isDaemon = true }
        },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    companion object {
        const val CALL_PUSH_TTL_MILLIS = 30_000L
    }

    @PreDestroy
    fun shutdown() {
        fcmExecutor.shutdown()
    }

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

    /**
     * Dispatches a privacy-first, High-Priority, Data-Only FCM wake-up push for an incoming call.
     * Contains only opaque IDs (no names, avatars, or PII) and uses a 30-second TTL.
     * Runs asynchronously so WebSocket signaling threads never block on DB or Firebase latency.
     */
    fun sendCallWakeUpPush(
        userId: UUID,
        callId: UUID,
        callerId: UUID,
        callType: String,
        timestampMillis: Long = System.currentTimeMillis()
    ) {
        fcmExecutor.execute {
            if (FirebaseApp.getApps().isEmpty()) {
                logger.debug("Skipping call wake-up push: FirebaseApp is not initialized")
                return@execute
            }

            try {
                val token = userRepository.findById(userId).orElse(null)?.fcmToken
                if (token.isNullOrBlank()) {
                    logger.debug("No FCM token found for user {}; skipping call wake-up push", userId)
                    return@execute
                }

                val message = buildCallWakeUpMessage(token.trim(), callId, callerId, callType, timestampMillis)
                dispatchCallMessageAsync(message, token.trim(), userId, "INCOMING_CALL", callId)
            } catch (e: Exception) {
                logger.error("Error dispatching INCOMING_CALL FCM push for user {}, callId {}", userId, callId, e)
            }
        }
    }

    /**
     * Dispatches a High-Priority, Data-Only FCM push notifying the callee that a ringing call
     * was cancelled, timed out, or answered elsewhere. Uses a 30-second TTL.
     */
    fun sendCallCancelledPush(
        userId: UUID,
        callId: UUID,
        reason: String
    ) {
        fcmExecutor.execute {
            if (FirebaseApp.getApps().isEmpty()) {
                logger.debug("Skipping call cancelled push: FirebaseApp is not initialized")
                return@execute
            }

            try {
                val token = userRepository.findById(userId).orElse(null)?.fcmToken
                if (token.isNullOrBlank()) {
                    logger.debug("No FCM token found for user {}; skipping call cancelled push", userId)
                    return@execute
                }

                val message = buildCallCancelledMessage(token.trim(), callId, reason)
                dispatchCallMessageAsync(message, token.trim(), userId, "CALL_CANCELLED", callId)
            } catch (e: Exception) {
                logger.error("Error dispatching CALL_CANCELLED FCM push for user {}, callId {}", userId, callId, e)
            }
        }
    }

    internal fun buildCallWakeUpMessage(
        token: String,
        callId: UUID,
        callerId: UUID,
        callType: String,
        timestampMillis: Long
    ): Message {
        val androidConfig = AndroidConfig.builder()
            .setPriority(AndroidConfig.Priority.HIGH)
            .setTtl(CALL_PUSH_TTL_MILLIS)
            .build()

        return Message.builder()
            .setToken(token)
            .setAndroidConfig(androidConfig)
            .putData("type", "INCOMING_CALL")
            .putData("callId", callId.toString())
            .putData("callerId", callerId.toString())
            .putData("callType", callType)
            .putData("timestamp", timestampMillis.toString())
            .build()
    }

    internal fun buildCallCancelledMessage(
        token: String,
        callId: UUID,
        reason: String
    ): Message {
        val androidConfig = AndroidConfig.builder()
            .setPriority(AndroidConfig.Priority.HIGH)
            .setTtl(CALL_PUSH_TTL_MILLIS)
            .build()

        return Message.builder()
            .setToken(token)
            .setAndroidConfig(androidConfig)
            .putData("type", "CALL_CANCELLED")
            .putData("callId", callId.toString())
            .putData("reason", reason)
            .build()
    }

    private fun dispatchCallMessageAsync(
        message: Message,
        token: String,
        userId: UUID,
        type: String,
        callId: UUID
    ) {
        val apiFuture = FirebaseMessaging.getInstance().sendAsync(message)
        apiFuture.addListener({
            try {
                val response = apiFuture.get()
                val masked = if (token.length > 8) "...${token.takeLast(8)}" else "***"
                logger.info("Sent {} FCM push {} for callId {} to user {} (token: {})", type, response, callId, userId, masked)
            } catch (e: Exception) {
                logger.warn("Async {} FCM push failed for callId {}, user {}: {}", type, callId, userId, e.message)
            }
        }, Runnable::run)
    }
}
