package com.kizuna.backend.features.call

import com.github.f4b6a3.uuid.UuidCreator
import com.kizuna.backend.core.common.config.WebSocketPresenceService
import com.kizuna.backend.features.call.dto.BufferedIceCandidate
import com.kizuna.backend.features.call.dto.CallActionPayload
import com.kizuna.backend.features.call.dto.CallAnswerPayload
import com.kizuna.backend.features.call.dto.CallCancelReason
import com.kizuna.backend.features.call.dto.CallOfferPayload
import com.kizuna.backend.features.call.dto.CallRejectPayload
import com.kizuna.backend.features.call.dto.CallSignalEvent
import com.kizuna.backend.features.call.dto.CallSignalType
import com.kizuna.backend.features.call.dto.CallState
import com.kizuna.backend.features.call.dto.IceCandidatePayload
import com.kizuna.backend.features.call.dto.PendingCallOfferResponse
import com.kizuna.backend.features.notification.FcmNotificationService
import com.kizuna.backend.features.user.UserRepository
import jakarta.annotation.PostConstruct
import org.slf4j.LoggerFactory
import org.springframework.messaging.simp.SimpMessagingTemplate
import org.springframework.stereotype.Service
import java.util.UUID

/**
 * Orchestrates 1:1 WebRTC voice and video call signaling over STOMP WebSockets
 * with privacy-first, high-priority, data-only FCM wake-up for offline callees.
 *
 * Strictly stateless in PostgreSQL during signaling.
 * Optional future hook: persist a lightweight `MessageType.SYSTEM` call-log row
 * in `messages` inside `onCallTerminated(...)` if call history is desired later.
 */
@Service
class CallSignalingService(
    private val callStateManager: CallStateManager,
    private val presenceService: WebSocketPresenceService,
    private val fcmNotificationService: FcmNotificationService,
    private val userRepository: UserRepository,
    private val messagingTemplate: SimpMessagingTemplate
) {

    private val logger = LoggerFactory.getLogger(CallSignalingService::class.java)

    companion object {
        const val USER_CALL_QUEUE = "/queue/calls"
    }

    @PostConstruct
    fun init() {
        presenceService.registerDisconnectListener { userId ->
            handleUserDisconnect(userId)
        }
    }

    /**
     * Handles CALL_INITIATE / CALL_OFFER from the authenticated caller.
     * `callerId` MUST always come from the authenticated WebSocket Principal.
     */
    fun initiateCall(callerId: UUID, payload: CallOfferPayload) {
        if (callerId == payload.calleeId) {
            sendError(callerId, payload.callId, "Cannot call yourself")
            return
        }

        if (payload.sdp.isBlank()) {
            sendError(callerId, payload.callId, "Offer SDP cannot be blank")
            return
        }

        val calleeExists = userRepository.existsById(payload.calleeId)
        if (!calleeExists) {
            sendError(callerId, payload.callId, "Target user not found")
            return
        }

        val callId = payload.callId ?: UuidCreator.getTimeOrderedEpoch()

        val startResult = callStateManager.tryStartCall(
            callId = callId,
            callerId = callerId,
            calleeId = payload.calleeId,
            callType = payload.callType,
            offerSdp = payload.sdp,
            onTimeout = { timedOutSession -> handleRingTimeout(timedOutSession) }
        )

        when (startResult) {
            is StartCallResult.CalleeBusy -> {
                sendToUser(
                    callerId,
                    CallSignalEvent(
                        type = CallSignalType.CALL_BUSY,
                        callId = callId,
                        callerId = callerId,
                        calleeId = payload.calleeId,
                        reason = "USER_BUSY"
                    )
                )
            }
            is StartCallResult.CallerBusy -> {
                sendError(callerId, callId, "You are already in an active or ringing call")
            }
            is StartCallResult.DuplicateCallId -> {
                sendError(callerId, callId, "Duplicate callId")
            }
            is StartCallResult.CapacityExceeded -> {
                sendError(callerId, callId, "Call service is temporarily at capacity")
            }
            is StartCallResult.Created -> {
                val session = startResult.session
                if (presenceService.isUserOnline(session.calleeId)) {
                    logger.debug("Delivering INCOMING_CALL {} directly over WebSocket to callee {}", callId, session.calleeId)
                    sendToUser(
                        session.calleeId,
                        CallSignalEvent(
                            type = CallSignalType.INCOMING_CALL,
                            callId = session.callId,
                            callerId = session.callerId,
                            calleeId = session.calleeId,
                            callType = session.callType,
                            sdp = payload.sdp,
                            timestamp = session.createdAtMillis
                        )
                    )
                } else {
                    logger.debug("Callee {} is offline; dispatching data-only FCM wake-up for callId {}", session.calleeId, callId)
                    fcmNotificationService.sendCallWakeUpPush(
                        userId = session.calleeId,
                        callId = session.callId,
                        callerId = session.callerId,
                        callType = session.callType.name,
                        timestampMillis = session.createdAtMillis
                    )
                }
            }
        }
    }

    fun handleAnswer(senderId: UUID, payload: CallAnswerPayload) {
        val existing = callStateManager.getCall(payload.callId)
        if (existing == null) {
            sendError(senderId, payload.callId, "Call not found or already ended")
            return
        }
        if (existing.calleeId != senderId) {
            logger.warn("Unauthorized CALL_ANSWER from user {} for callId {}", senderId, payload.callId)
            sendError(senderId, payload.callId, "Only the callee can answer this call")
            return
        }

        val activeSession = callStateManager.transitionToActive(payload.callId, senderId)
        if (activeSession == null) {
            sendError(senderId, payload.callId, "Call is no longer ringing")
            return
        }

        sendToUser(
            activeSession.callerId,
            CallSignalEvent(
                type = CallSignalType.CALL_ANSWER,
                callId = activeSession.callId,
                callerId = activeSession.callerId,
                calleeId = activeSession.calleeId,
                fromUserId = senderId,
                sdp = payload.sdp
            )
        )
    }

    fun handleIceCandidate(senderId: UUID, payload: IceCandidatePayload) {
        val session = callStateManager.getCall(payload.callId)
        if (session == null) {
            sendError(senderId, payload.callId, "Call not found or already ended")
            return
        }
        if (!session.isParticipant(senderId)) {
            logger.warn("Unauthorized ICE_CANDIDATE from user {} for callId {}", senderId, payload.callId)
            sendError(senderId, payload.callId, "Unauthorized call participant")
            return
        }

        val targetUserId = session.otherParticipant(senderId)
        if (session.state == CallState.RINGING && targetUserId == session.calleeId && !presenceService.isUserOnline(targetUserId)) {
            // Cold-start buffering: retain early ICE candidates until callee wakes up and fetches pending offer
            callStateManager.bufferEarlyIceCandidate(
                session.callId,
                BufferedIceCandidate(
                    fromUserId = senderId,
                    candidate = payload.candidate,
                    sdpMid = payload.sdpMid,
                    sdpMLineIndex = payload.sdpMLineIndex
                )
            )
            return
        }

        sendToUser(
            targetUserId,
            CallSignalEvent(
                type = CallSignalType.ICE_CANDIDATE,
                callId = session.callId,
                fromUserId = senderId,
                candidate = payload.candidate,
                sdpMid = payload.sdpMid,
                sdpMLineIndex = payload.sdpMLineIndex
            )
        )
    }

    fun handleReject(senderId: UUID, payload: CallRejectPayload) {
        val session = callStateManager.getCall(payload.callId)
        if (session == null) {
            sendError(senderId, payload.callId, "Call not found or already ended")
            return
        }
        if (!session.isParticipant(senderId)) {
            logger.warn("Unauthorized CALL_REJECT from user {} for callId {}", senderId, payload.callId)
            sendError(senderId, payload.callId, "Unauthorized call participant")
            return
        }

        val ended = callStateManager.endCall(payload.callId) ?: return
        val peerId = ended.otherParticipant(senderId)
        sendToUser(
            peerId,
            CallSignalEvent(
                type = CallSignalType.CALL_REJECT,
                callId = ended.callId,
                callerId = ended.callerId,
                calleeId = ended.calleeId,
                fromUserId = senderId,
                reason = payload.reason ?: "REJECTED"
            )
        )
    }

    fun handleCancel(senderId: UUID, payload: CallActionPayload) {
        val session = callStateManager.getCall(payload.callId)
        if (session == null) {
            sendError(senderId, payload.callId, "Call not found or already ended")
            return
        }
        if (!session.isParticipant(senderId)) {
            logger.warn("Unauthorized CALL_CANCEL from user {} for callId {}", senderId, payload.callId)
            sendError(senderId, payload.callId, "Unauthorized call participant")
            return
        }
        if (session.callerId != senderId) {
            sendError(senderId, payload.callId, "Only the caller can cancel a ringing call")
            return
        }

        val ended = callStateManager.endCall(payload.callId) ?: return
        if (presenceService.isUserOnline(ended.calleeId)) {
            sendToUser(
                ended.calleeId,
                CallSignalEvent(
                    type = CallSignalType.CALL_CANCEL,
                    callId = ended.callId,
                    callerId = ended.callerId,
                    calleeId = ended.calleeId,
                    fromUserId = senderId,
                    reason = CallCancelReason.CANCELLED.name
                )
            )
        }
        // Always dispatch cancellation push so any pending wake-up notification is dismissed
        fcmNotificationService.sendCallCancelledPush(
            userId = ended.calleeId,
            callId = ended.callId,
            reason = CallCancelReason.CANCELLED.name
        )
    }

    fun handleEnd(senderId: UUID, payload: CallActionPayload) {
        val session = callStateManager.getCall(payload.callId)
        if (session == null) {
            sendError(senderId, payload.callId, "Call not found or already ended")
            return
        }
        if (!session.isParticipant(senderId)) {
            logger.warn("Unauthorized CALL_END from user {} for callId {}", senderId, payload.callId)
            sendError(senderId, payload.callId, "Unauthorized call participant")
            return
        }

        val ended = callStateManager.endCall(payload.callId) ?: return
        val peerId = ended.otherParticipant(senderId)
        sendToUser(
            peerId,
            CallSignalEvent(
                type = CallSignalType.CALL_END,
                callId = ended.callId,
                callerId = ended.callerId,
                calleeId = ended.calleeId,
                fromUserId = senderId,
                reason = "ENDED"
            )
        )
    }

    /**
     * Allows a callee waking up from a data-only FCM push to retrieve the buffered CALL_OFFER
     * and any early ICE_CANDIDATEs received while offline.
     */
    fun getPendingOffer(callId: UUID, requesterId: UUID): PendingCallOfferResponse? {
        return callStateManager.consumePendingOffer(callId, requesterId)
    }

    /**
     * Evicts any ringing or active call when a participant's last WebSocket session disconnects.
     */
    fun handleUserDisconnect(userId: UUID) {
        val session = callStateManager.endCallForUser(userId) ?: return
        val wasRinging = session.endedFromState == CallState.RINGING
        val peerId = session.otherParticipant(userId)

        logger.debug("Evicting callId {} due to WebSocket disconnect of user {}", session.callId, userId)
        sendToUser(
            peerId,
            CallSignalEvent(
                type = CallSignalType.CALL_END,
                callId = session.callId,
                callerId = session.callerId,
                calleeId = session.calleeId,
                fromUserId = userId,
                reason = "DISCONNECTED"
            )
        )
        if (wasRinging && userId == session.callerId) {
            fcmNotificationService.sendCallCancelledPush(
                userId = session.calleeId,
                callId = session.callId,
                reason = CallCancelReason.CANCELLED.name
            )
        }
    }

    internal fun handleRingTimeout(timedOutSession: CallSession) {
        logger.info("Call {} timed out after ringing without answer", timedOutSession.callId)
        sendToUser(
            timedOutSession.callerId,
            CallSignalEvent(
                type = CallSignalType.CALL_TIMEOUT,
                callId = timedOutSession.callId,
                callerId = timedOutSession.callerId,
                calleeId = timedOutSession.calleeId,
                reason = CallCancelReason.TIMEOUT.name
            )
        )
        fcmNotificationService.sendCallCancelledPush(
            userId = timedOutSession.calleeId,
            callId = timedOutSession.callId,
            reason = CallCancelReason.TIMEOUT.name
        )
    }

    private fun sendToUser(userId: UUID, event: CallSignalEvent) {
        try {
            messagingTemplate.convertAndSendToUser(userId.toString(), USER_CALL_QUEUE, event)
        } catch (e: Exception) {
            logger.error("Failed to send {} signal for callId {} to user {}", event.type, event.callId, userId, e)
        }
    }

    private fun sendError(userId: UUID, callId: UUID?, message: String) {
        sendToUser(
            userId,
            CallSignalEvent(
                type = CallSignalType.CALL_ERROR,
                callId = callId,
                reason = message
            )
        )
    }
}
