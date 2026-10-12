package com.kizuna.backend.features.user.dto

import java.util.UUID

data class UserSummaryDto(
    val id: UUID,
    val username: String,
    val avatarUrl: String?
)
