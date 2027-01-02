package com.kizuna.backend.core.common.config

import org.slf4j.LoggerFactory
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.stomp.StompCommand
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.stereotype.Component
import java.security.Principal
import java.util.UUID

/**
 * Extracts and attaches an authenticated Principal (user UUID string) on STOMP CONNECT.
 *
 * JWT integration point: replace [resolveAuthenticatedUserId] with JWT signature/claims
 * verification once Spring Security / JWT is introduced.
 */
@Component
class StompAuthChannelInterceptor : ChannelInterceptor {

    private val logger = LoggerFactory.getLogger(StompAuthChannelInterceptor::class.java)

    override fun preSend(message: Message<*>, channel: MessageChannel): Message<*>? {
        val accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java)
            ?: return message

        if (accessor.command == StompCommand.CONNECT) {
            val userId = resolveAuthenticatedUserId(accessor)
                ?: run {
                    logger.warn("Rejecting unauthenticated STOMP CONNECT: missing or invalid X-User-Id header")
                    throw MessageDeliveryException(message, "Missing or invalid X-User-Id header")
                }

            accessor.user = StompUserPrincipal(userId.toString())
        }

        return message
    }

    /**
     * Resolves the caller's user ID from the STOMP CONNECT headers.
     * Isolated here so real JWT verification can be dropped in without touching callers.
     */
    internal fun resolveAuthenticatedUserId(accessor: StompHeaderAccessor): UUID? {
        val rawHeader = accessor.getFirstNativeHeader("X-User-Id")
            ?: accessor.getFirstNativeHeader("x-user-id")
            ?: return null

        val trimmed = rawHeader.trim()
        if (trimmed.isEmpty()) return null

        return runCatching { UUID.fromString(trimmed) }.getOrNull()
    }
}

private data class StompUserPrincipal(private val userId: String) : Principal {
    override fun getName(): String = userId
}

