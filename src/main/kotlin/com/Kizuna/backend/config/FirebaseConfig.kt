package com.kizuna.backend.config

import com.google.auth.oauth2.GoogleCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ClassPathResource
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Base64

@Configuration
class FirebaseConfig {
    private val logger = LoggerFactory.getLogger(FirebaseConfig::class.java)

    @Value("\${FIREBASE_CREDENTIALS:}")
    private var firebaseCredentialsEnv: String = ""

    @PostConstruct
    fun initFirebase() {
        if (FirebaseApp.getApps().isNotEmpty()) {
            logger.info("Firebase App already initialized.")
            return
        }

        try {
            val credentialsStream = resolveCredentialsStream()
            if (credentialsStream == null) {
                logger.warn("⚠️ Firebase credentials not configured! Neither 'FIREBASE_CREDENTIALS' env var nor 'classpath:serviceAccountKey.json' found. Push notifications will be disabled.")
                return
            }

            credentialsStream.use { stream ->
                val options = FirebaseOptions.builder()
                    .setCredentials(GoogleCredentials.fromStream(stream))
                    .build()
                FirebaseApp.initializeApp(options)
                logger.info("🚀 Firebase Admin SDK initialized successfully.")
            }
        } catch (e: Exception) {
            logger.error("❌ Failed to initialize Firebase Admin SDK", e)
        }
    }

    private fun resolveCredentialsStream(): InputStream? {
        // 1. Priority: FIREBASE_CREDENTIALS environment variable or property
        val envCredentials = firebaseCredentialsEnv.ifBlank {
            System.getenv("FIREBASE_CREDENTIALS") ?: System.getProperty("FIREBASE_CREDENTIALS")
        }

        if (!envCredentials.isNullOrBlank()) {
            val trimmed = envCredentials.trim()
            logger.info("Initializing Firebase using FIREBASE_CREDENTIALS environment variable...")

            // Check if it's raw JSON
            if (trimmed.startsWith("{")) {
                return ByteArrayInputStream(trimmed.toByteArray(StandardCharsets.UTF_8))
            }

            // Attempt Base64 decode
            try {
                val decodedBytes = Base64.getDecoder().decode(trimmed)
                return ByteArrayInputStream(decodedBytes)
            } catch (e: IllegalArgumentException) {
                logger.warn("FIREBASE_CREDENTIALS does not appear to be valid Base64 or standard JSON. Attempting as raw UTF-8 bytes.")
                return ByteArrayInputStream(trimmed.toByteArray(StandardCharsets.UTF_8))
            }
        }

        // 2. Fallback: classpath:serviceAccountKey.json
        val resource = ClassPathResource("serviceAccountKey.json")
        if (resource.exists()) {
            logger.info("Initializing Firebase using classpath:serviceAccountKey.json...")
            return resource.inputStream
        }

        return null
    }
}
