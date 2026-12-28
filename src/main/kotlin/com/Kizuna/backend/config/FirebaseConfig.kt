package com.kizuna.backend.config

import com.google.auth.oauth2.GoogleCredentials
import com.google.auth.oauth2.ServiceAccountCredentials
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Configuration
import org.springframework.core.io.ClassPathResource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Base64

@Configuration
class FirebaseConfig {
    private val logger = LoggerFactory.getLogger(FirebaseConfig::class.java)

    @Value("\${firebase.credentials:\${FIREBASE_CREDENTIALS:}}")
    private var firebaseCredentialsEnv: String = ""

    @Value("\${firebase.credentials-path:\${FIREBASE_CREDENTIALS_PATH:}}")
    private var firebaseCredentialsPathEnv: String = ""

    fun isInitialized(): Boolean = FirebaseApp.getApps().isNotEmpty()

    fun getProjectId(): String? {
        return if (isInitialized()) {
            FirebaseApp.getInstance().options.projectId
        } else {
            null
        }
    }

    @PostConstruct
    fun initFirebase() {
        if (FirebaseApp.getApps().isNotEmpty()) {
            logger.info("Firebase App already initialized.")
            return
        }

        try {
            val credentialsStream = resolveCredentialsStream()
            if (credentialsStream == null) {
                logger.warn("⚠️ Firebase credentials not found! Push notifications will be disabled.")
                logger.warn("To enable, set FIREBASE_CREDENTIALS (raw JSON or Base64) or place serviceAccountKey.json in the project root / classpath.")
                return
            }

            credentialsStream.use { stream ->
                val credentials = GoogleCredentials.fromStream(stream)
                val projectId = (credentials as? ServiceAccountCredentials)?.projectId

                val optionsBuilder = FirebaseOptions.builder()
                    .setCredentials(credentials)

                if (!projectId.isNullOrBlank()) {
                    optionsBuilder.setProjectId(projectId)
                }

                val options = optionsBuilder.build()
                FirebaseApp.initializeApp(options)
                logger.info("🚀 Firebase Admin SDK initialized successfully for project: ${options.projectId ?: "unknown"}")
            }
        } catch (e: Exception) {
            logger.error("❌ Failed to initialize Firebase Admin SDK", e)
        }
    }

    private fun resolveCredentialsStream(): InputStream? {
        // 1. Explicit file path via FIREBASE_CREDENTIALS_PATH or GOOGLE_APPLICATION_CREDENTIALS
        val explicitPath = firebaseCredentialsPathEnv.ifBlank {
            System.getenv("FIREBASE_CREDENTIALS_PATH")
                ?: System.getenv("GOOGLE_APPLICATION_CREDENTIALS")
                ?: System.getProperty("FIREBASE_CREDENTIALS_PATH")
                ?: System.getProperty("GOOGLE_APPLICATION_CREDENTIALS")
        }
        if (!explicitPath.isNullOrBlank()) {
            val file = File(explicitPath.trim())
            if (file.exists() && file.isFile) {
                logger.info("Initializing Firebase using credentials file from path: {}", file.absolutePath)
                return FileInputStream(file)
            } else {
                logger.warn("Specified credentials path does not exist: {}", explicitPath)
            }
        }

        // 2. FIREBASE_CREDENTIALS environment variable or property (file path, raw JSON, or Base64)
        val envCredentials = firebaseCredentialsEnv.ifBlank {
            System.getenv("FIREBASE_CREDENTIALS") ?: System.getProperty("FIREBASE_CREDENTIALS")
        }

        if (!envCredentials.isNullOrBlank()) {
            val trimmed = envCredentials.trim()

            // 2a. Check if it's an existing file path on the filesystem
            val pathFile = File(trimmed)
            if (pathFile.exists() && pathFile.isFile) {
                logger.info("Initializing Firebase using file path from FIREBASE_CREDENTIALS: {}", pathFile.absolutePath)
                return FileInputStream(pathFile)
            }

            // 2b. Check if it's raw JSON
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                logger.info("Initializing Firebase using raw JSON from FIREBASE_CREDENTIALS...")
                return ByteArrayInputStream(trimmed.toByteArray(StandardCharsets.UTF_8))
            }

            // 2c. Attempt Base64 decode
            try {
                val sanitized = trimmed.replace("\r", "").replace("\n", "").trim('"', '\'')
                val decodedBytes = Base64.getDecoder().decode(sanitized)
                val decodedString = String(decodedBytes, StandardCharsets.UTF_8).trim()
                if (decodedString.startsWith("{") && decodedString.endsWith("}")) {
                    logger.info("Initializing Firebase using Base64-decoded JSON from FIREBASE_CREDENTIALS...")
                    return ByteArrayInputStream(decodedBytes)
                }
            } catch (_: IllegalArgumentException) {
                // Not valid Base64
            }

            // 2d. Fallback for raw JSON without strict ending bracket check
            if (trimmed.startsWith("{")) {
                logger.info("Initializing Firebase using raw JSON bytes from FIREBASE_CREDENTIALS...")
                return ByteArrayInputStream(trimmed.toByteArray(StandardCharsets.UTF_8))
            }
        }

        // 3. Fallback: Search local directory for any adminsdk or service account JSON files
        val localFiles = File(".").listFiles { _, name ->
            name.endsWith(".json", ignoreCase = true) &&
                (name.contains("firebase", ignoreCase = true) ||
                 name.contains("adminsdk", ignoreCase = true) ||
                 name.contains("serviceAccountKey", ignoreCase = true))
        }
        if (!localFiles.isNullOrEmpty()) {
            val foundFile = localFiles.first()
            logger.info("Initializing Firebase using detected local credentials file: {}", foundFile.name)
            return FileInputStream(foundFile)
        }

        // 4. Fallback: Classpath resources
        for (resourceName in listOf("serviceAccountKey.json", "firebase-adminsdk.json")) {
            val resource = ClassPathResource(resourceName)
            if (resource.exists()) {
                logger.info("Initializing Firebase using classpath:{}...", resourceName)
                return resource.inputStream
            }
        }

        return null
    }
}
