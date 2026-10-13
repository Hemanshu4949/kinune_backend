package com.kizuna.backend.features.user

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository
import java.util.Optional
import java.util.UUID

@Repository
interface UserRepository : JpaRepository<UserEntity, UUID> {

    // Returns only the 5 fields needed for a profile settings page
    fun findProfileViewById(id: UUID): Optional<ProfileSettingsView>
    
    // Standard lookup
    fun findByUsernameIgnoreCase(username: String): Optional<UserEntity>

    // Query all active registered users excluding current user
    @org.springframework.data.jpa.repository.Query("SELECT u FROM UserEntity u WHERE u.id != :currentUserId AND u.isActive = true ORDER BY u.displayName ASC, u.username ASC")
    fun findAllByIdNot(@org.springframework.data.repository.query.Param("currentUserId") currentUserId: UUID): List<UserEntity>
}
