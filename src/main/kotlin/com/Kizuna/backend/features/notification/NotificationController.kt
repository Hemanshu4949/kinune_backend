package com.kizuna.backend.features.notification

import com.kizuna.backend.config.FirebaseConfig
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/v1/notifications")
class NotificationController(
    private val firebaseConfig: FirebaseConfig,
    private val pushNotificationService: PushNotificationService
) {

    @GetMapping("/status")
    fun getStatus(): ResponseEntity<Map<String, Any?>> {
        val initialized = firebaseConfig.isInitialized()
        return ResponseEntity.ok(
            mapOf(
                "initialized" to initialized,
                "projectId" to firebaseConfig.getProjectId(),
                "status" to if (initialized) "READY" else "DISABLED"
            )
        )
    }

    @PostMapping("/test")
    fun testNotification(@RequestBody payload: Map<String, String>): ResponseEntity<Map<String, Any>> {
        val token = payload["token"] ?: return ResponseEntity.badRequest().body(mapOf("error" to "Field 'token' is required"))
        val title = payload["title"] ?: "Kizuna Test Notification"
        val body = payload["body"] ?: "Hello from Kizuna backend!"

        return try {
            val response = pushNotificationService.sendTestNotification(token, title, body)
            ResponseEntity.ok(
                mapOf(
                    "success" to true,
                    "messageId" to response,
                    "note" to "Notification sent successfully"
                )
            )
        } catch (e: Exception) {
            ResponseEntity.internalServerError().body(
                mapOf(
                    "success" to false,
                    "error" to (e.message ?: "Failed to send notification")
                )
            )
        }
    }
}
