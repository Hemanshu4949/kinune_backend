package com.kizuna.backend.core.common.config

import org.slf4j.LoggerFactory
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.stereotype.Service
import org.springframework.web.socket.messaging.SessionConnectedEvent
import org.springframework.web.socket.messaging.SessionDisconnectEvent
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Lightweight, in-memory WebSocket session/presence tracker.
 * Supports multiple concurrent sessions per user and notifies listeners when a user's
 * last active WebSocket session disconnects (used for immediate call state eviction).
 */
@Service
class WebSocketPresenceService {

    private val logger = LoggerFactory.getLogger(WebSocketPresenceService::class.java)

    private val sessionToUser = ConcurrentHashMap<String, UUID>()
    private val userToSessions = ConcurrentHashMap<UUID, MutableSet<String>>()
    private val disconnectListeners = CopyOnWriteArrayList<(UUID) -> Unit>()

    fun registerDisconnectListener(listener: (UUID) -> Unit) {
        disconnectListeners.add(listener)
    }

    fun isUserOnline(userId: UUID): Boolean {
        val sessions = userToSessions[userId] ?: return false
        return sessions.isNotEmpty()
    }

    fun onUserConnected(sessionId: String, userId: UUID) {
        sessionToUser[sessionId] = userId
        userToSessions.compute(userId) { _, existing ->
            val set = existing ?: ConcurrentHashMap.newKeySet()
            set.add(sessionId)
            set
        }
        logger.debug("WebSocket session connected: user={}, session={}", userId, sessionId)
    }

    fun onUserDisconnected(sessionId: String) {
        val userId = sessionToUser.remove(sessionId) ?: return
        var becameOffline = false

        userToSessions.computeIfPresent(userId) { _, sessions ->
            sessions.remove(sessionId)
            if (sessions.isEmpty()) {
                becameOffline = true
                null
            } else {
                sessions
            }
        }

        logger.debug("WebSocket session disconnected: user={}, session={}, offline={}", userId, sessionId, becameOffline)

        if (becameOffline) {
            disconnectListeners.forEach { listener ->
                try {
                    listener(userId)
                } catch (e: Exception) {
                    logger.error("Error in WebSocket disconnect listener for user {}", userId, e)
                }
            }
        }
    }

    @EventListener
    fun handleSessionConnected(event: SessionConnectedEvent) {
        val accessor = StompHeaderAccessor.wrap(event.message)
        val sessionId = accessor.sessionId ?: return
        val userId = event.user?.name?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
        onUserConnected(sessionId, userId)
    }

    @EventListener
    fun handleSessionDisconnect(event: SessionDisconnectEvent) {
        val sessionId = event.sessionId ?: return
        onUserDisconnected(sessionId)
    }
}

