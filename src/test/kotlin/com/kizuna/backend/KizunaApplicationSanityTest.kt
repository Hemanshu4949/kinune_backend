package com.kizuna.backend

import com.kizuna.backend.features.user.dto.UserSummaryDto
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.util.UUID

class KizunaApplicationSanityTest {

    @Test
    fun userSummaryDtoMappingTest() {
        val id = UUID.randomUUID()
        val summary = UserSummaryDto(
            id = id,
            username = "alice",
            displayName = "Alice Wonderland",
            avatarUrl = "https://example.com/alice.png"
        )

        assertEquals(id, summary.id)
        assertEquals("alice", summary.username)
        assertEquals("Alice Wonderland", summary.displayName)
        assertNotNull(summary.avatarUrl)
    }
}
