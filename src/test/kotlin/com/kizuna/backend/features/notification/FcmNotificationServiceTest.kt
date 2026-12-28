package com.kizuna.backend.features.notification

import com.kizuna.backend.features.user.UserEntity
import com.kizuna.backend.features.user.UserRepository
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.util.Optional
import java.util.UUID

class FcmNotificationServiceTest {

    private val userRepository = mock(UserRepository::class.java)
    private val fcmNotificationService = FcmNotificationService(userRepository)

    @Test
    fun `sendSilentPush does not crash when user has null token`() {
        val userId = UUID.randomUUID()
        val user = UserEntity(
            id = userId,
            username = "testuser",
            displayName = "Test User",
            fcmToken = null
        )
        `when`(userRepository.findById(userId)).thenReturn(Optional.of(user))

        assertDoesNotThrow {
            fcmNotificationService.sendSilentPush(userId, UUID.randomUUID().toString())
        }
    }

    @Test
    fun `sendSilentPush does not crash when user does not exist`() {
        val userId = UUID.randomUUID()
        `when`(userRepository.findById(userId)).thenReturn(Optional.empty())

        assertDoesNotThrow {
            fcmNotificationService.sendSilentPush(userId, UUID.randomUUID().toString())
        }
    }

    @Test
    fun `sendSilentPush does not crash when repository throws an unexpected error`() {
        val userId = UUID.randomUUID()
        `when`(userRepository.findById(userId)).thenThrow(RuntimeException("DB connection failed"))

        assertDoesNotThrow {
            fcmNotificationService.sendSilentPush(userId, UUID.randomUUID().toString())
        }
    }
}
