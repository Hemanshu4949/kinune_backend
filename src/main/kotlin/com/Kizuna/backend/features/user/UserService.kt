package com.kizuna.backend.features.user

import com.kizuna.backend.features.user.dto.UserDto
import com.kizuna.backend.features.user.dto.UserSummaryDto
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
class UserService(
    private val userRepository: UserRepository
) {

    fun getUserById(id: UUID): UserDto? {
        return userRepository.findById(id).map { it.toDto() }.orElse(null)
    }

    fun getAllUsers(): List<UserDto> {
        return userRepository.findAll().map { it.toDto() }
    }

    @Transactional(readOnly = true)
    fun getAvailableUsers(currentUserId: UUID): List<UserSummaryDto> {
        return userRepository.findAllByIdNot(currentUserId).map { it.toSummaryDto() }
    }

    private fun UserEntity.toDto() = UserDto(
        id = id,
        username = username,
        phoneNumber = phoneNumber,
        displayName = displayName,
        avatarUrl = avatarUrl,
        isActive = isActive
    )

    private fun UserEntity.toSummaryDto() = UserSummaryDto(
        id = id ?: throw IllegalStateException("User ID cannot be null"),
        username = username,
        displayName = displayName,
        avatarUrl = avatarUrl
    )

    fun updateFcmToken(userId: UUID, token: String) {
        val user = userRepository.findById(userId).orElseThrow { IllegalArgumentException("User not found") }
        user.fcmToken = token
        userRepository.save(user)
    }

    fun removeFcmToken(userId: UUID) {
        val user = userRepository.findById(userId).orElseThrow { IllegalArgumentException("User not found") }
        user.fcmToken = null
        userRepository.save(user)
    }
}
