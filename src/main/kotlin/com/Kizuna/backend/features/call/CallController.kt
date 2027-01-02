package com.kizuna.backend.features.call

import com.kizuna.backend.features.call.dto.CallActionPayload
import com.kizuna.backend.features.call.dto.CallAnswerPayload
import com.kizuna.backend.features.call.dto.CallOfferPayload
import com.kizuna.backend.features.call.dto.CallRejectPayload
import com.kizuna.backend.features.call.dto.IceCandidatePayload
import com.kizuna.backend.features.call.dto.IceServerDto
import com.kizuna.backend.features.call.dto.PendingCallOfferResponse
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.messaging.handler.annotation.MessageMapping
import org.springframework.messaging.handler.annotation.Payload
import org.springframework.web.bind.annotation.CrossOrigin
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.security.Principal
import java.util.UUID

@RestController
@RequestMapping("/api/calls")
@CrossOrigin(origins = ["*"])
class CallController(
    private val callSignalingService: CallSignalingService,
    @Value("\${webrtc.stun-url:stun:stun.l.google.com:19302}")
    private val stunUrl: String,
    @Value("\${webrtc.turn-urls:}")
    private val turnUrls: String,
    @Value("\${webrtc.turn-username:}")
    private val turnUsername: String,
    @Value("\${webrtc.turn-credential:}")
    private val turnCredential: String
) {

    @MessageMapping("/call.initiate")
    fun handleInitiate(@Payload payload: CallOfferPayload, principal: Principal?) {
        val callerId = requirePrincipalUserId(principal) ?: return
        callSignalingService.initiateCall(callerId, payload)
    }

    @MessageMapping("/call.offer")
    fun handleOffer(@Payload payload: CallOfferPayload, principal: Principal?) {
        val callerId = requirePrincipalUserId(principal) ?: return
        callSignalingService.initiateCall(callerId, payload)
    }

    @MessageMapping("/call.answer")
    fun handleAnswer(@Payload payload: CallAnswerPayload, principal: Principal?) {
        val senderId = requirePrincipalUserId(principal) ?: return
        callSignalingService.handleAnswer(senderId, payload)
    }

    @MessageMapping("/call.ice")
    fun handleIceCandidate(@Payload payload: IceCandidatePayload, principal: Principal?) {
        val senderId = requirePrincipalUserId(principal) ?: return
        callSignalingService.handleIceCandidate(senderId, payload)
    }

    @MessageMapping("/call.reject")
    fun handleReject(@Payload payload: CallRejectPayload, principal: Principal?) {
        val senderId = requirePrincipalUserId(principal) ?: return
        callSignalingService.handleReject(senderId, payload)
    }

    @MessageMapping("/call.cancel")
    fun handleCancel(@Payload payload: CallActionPayload, principal: Principal?) {
        val senderId = requirePrincipalUserId(principal) ?: return
        callSignalingService.handleCancel(senderId, payload)
    }

    @MessageMapping("/call.end")
    fun handleEnd(@Payload payload: CallActionPayload, principal: Principal?) {
        val senderId = requirePrincipalUserId(principal) ?: return
        callSignalingService.handleEnd(senderId, payload)
    }

    /**
     * Returns ICE (STUN/TURN) server configuration from environment variables.
     * Defaults to public Google STUN if TURN env vars are not set. Never hardcodes credentials.
     */
    @GetMapping("/ice-servers")
    fun getIceServers(
        principal: Principal?,
        @RequestHeader("X-User-Id", required = false) userIdHeader: String?
    ): ResponseEntity<Map<String, List<IceServerDto>>> {
        // Resolve authenticated caller identity (Principal once JWT/Security is wired; X-User-Id placeholder for now)
        val userId = resolveRestUserId(principal, userIdHeader)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        // Explicitly acknowledge authenticated caller check
        @Suppress("UNUSED_EXPRESSION") userId

        val servers = mutableListOf<IceServerDto>()
        val trimmedStun = stunUrl.trim().ifBlank { "stun:stun.l.google.com:19302" }
        servers.add(IceServerDto(urls = listOf(trimmedStun)))

        val parsedTurnUrls = turnUrls.split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        if (parsedTurnUrls.isNotEmpty() && turnUsername.isNotBlank() && turnCredential.isNotBlank()) {
            servers.add(
                IceServerDto(
                    urls = parsedTurnUrls,
                    username = turnUsername.trim(),
                    credential = turnCredential.trim()
                )
            )
        }

        return ResponseEntity.ok(mapOf("iceServers" to servers))
    }

    /**
     * Cold-start wake-up endpoint: callee fetches buffered CALL_OFFER and early ICE candidates
     * after receiving a data-only FCM INCOMING_CALL push and reconnecting.
     */
    @GetMapping("/{callId}/pending")
    fun getPendingCallOffer(
        @PathVariable callId: UUID,
        principal: Principal?,
        @RequestHeader("X-User-Id", required = false) userIdHeader: String?
    ): ResponseEntity<PendingCallOfferResponse> {
        val requesterId = resolveRestUserId(principal, userIdHeader)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        val pending = callSignalingService.getPendingOffer(callId, requesterId)
            ?: return ResponseEntity.notFound().build()

        return ResponseEntity.ok(pending)
    }

    private fun requirePrincipalUserId(principal: Principal?): UUID? {
        val name = principal?.name?.trim() ?: return null
        return runCatching { UUID.fromString(name) }.getOrNull()
    }

    private fun resolveRestUserId(principal: Principal?, userIdHeader: String?): UUID? {
        val raw = principal?.name?.trim() ?: userIdHeader?.trim() ?: return null
        if (raw.isEmpty()) return null
        return runCatching { UUID.fromString(raw) }.getOrNull()
    }
}

