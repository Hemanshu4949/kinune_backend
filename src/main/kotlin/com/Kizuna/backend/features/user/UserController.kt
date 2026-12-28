package com.kizuna.backend.features.user

import com.kizuna.backend.features.user.dto.UserDto
import com.kizuna.backend.features.user.dto.UserSummaryDto
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.CrossOrigin
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.security.Principal
import java.util.UUID

@RestController
@RequestMapping("/api/users")
@CrossOrigin(origins = ["*"])
class UserController(
    private val userService: UserService
) {

    @GetMapping
    fun getUsers(): ResponseEntity<List<UserDto>> {
        return ResponseEntity.ok(userService.getAllUsers())
    }

    @GetMapping(params = ["currentUserId"])
    fun getAvailableUsersByParam(
        @RequestParam currentUserId: UUID
    ): ResponseEntity<List<UserSummaryDto>> {
        return ResponseEntity.ok(userService.getAvailableUsers(currentUserId))
    }

    @GetMapping("/available")
    fun getAvailableUsers(
        @RequestParam(required = false) currentUserId: UUID?,
        principal: Principal? = null
    ): ResponseEntity<List<UserSummaryDto>> {
        val effectiveUserId = currentUserId
            ?: principal?.name?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            ?: throw IllegalArgumentException("currentUserId query parameter or authenticated principal is required")
        return ResponseEntity.ok(userService.getAvailableUsers(effectiveUserId))
    }

    @GetMapping("/{id}")
    fun getUserById(@PathVariable id: UUID): ResponseEntity<UserDto> {
        val user = userService.getUserById(id) ?: return ResponseEntity.notFound().build()
        return ResponseEntity.ok(user)
    }

    @PostMapping("/{id}/fcm-token")
    fun registerFcmToken(
        @PathVariable id: UUID,
        @RequestBody payload: Map<String, String>
    ): ResponseEntity<Void> {
        val token = payload["token"] ?: payload["fcmToken"] ?: payload["fcm_token"]
            ?: return ResponseEntity.badRequest().build()
        if (token.isBlank()) return ResponseEntity.badRequest().build()
        userService.updateFcmToken(id, token.trim())
        return ResponseEntity.ok().build()
    }

    @PutMapping("/{id}/fcm-token")
    fun updateFcmToken(
        @PathVariable id: UUID,
        @RequestBody payload: Map<String, String>
    ): ResponseEntity<Void> {
        return registerFcmToken(id, payload)
    }

    @PostMapping("/token")
    fun upsertToken(
        @RequestBody payload: Map<String, String>,
        principal: Principal?
    ): ResponseEntity<Map<String, Any>> {
        val userIdStr = payload["userId"] ?: payload["user_id"] ?: principal?.name
            ?: return ResponseEntity.badRequest().body(mapOf("error" to "userId is required"))
        val userId = runCatching { UUID.fromString(userIdStr) }.getOrNull()
            ?: return ResponseEntity.badRequest().body(mapOf("error" to "Invalid userId UUID"))

        val token = payload["token"] ?: payload["fcmToken"] ?: payload["fcm_token"] 
            ?: payload["deviceToken"] ?: payload["device_token"]
            ?: return ResponseEntity.badRequest().body(mapOf("error" to "token is required"))

        if (token.isBlank()) {
            return ResponseEntity.badRequest().body(mapOf("error" to "token cannot be blank"))
        }

        userService.updateFcmToken(userId, token.trim())
        return ResponseEntity.ok(mapOf("success" to true, "message" to "Token upserted successfully"))
    }

    @DeleteMapping("/{id}/fcm-token")
    fun removeFcmToken(@PathVariable id: UUID): ResponseEntity<Void> {
        userService.removeFcmToken(id)
        return ResponseEntity.noContent().build()
    }
}
