package com.kizuna.backend.config

import com.google.firebase.FirebaseApp
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FirebaseConfigTest {

    @Test
    fun `firebaseConfig initializes successfully with local adminsdk json`() {
        val config = FirebaseConfig()
        config.initFirebase()

        assertTrue(config.isInitialized(), "Firebase should be initialized")
        assertEquals("kizuna-chattingapp", config.getProjectId(), "Project ID should match kizuna-chattingapp")
        assertTrue(FirebaseApp.getApps().isNotEmpty(), "FirebaseApp should have at least one initialized app")
    }
}
