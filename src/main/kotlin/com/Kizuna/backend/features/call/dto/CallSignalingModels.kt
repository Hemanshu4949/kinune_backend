package com.kizuna.backend.features.call.dto

import com.fasterxml.jackson.annotation.JsonInclude
import java.util.UUID

enum class CallType {
    VOICE,
    VIDEO
}

enum class CallState {
    RINGING,
    ACTIVE,
    ENDED
}

enum class CallCancelReason {
    CANCELLED,
    TIMEOUT,
    ANSWERED_ELSEWHERE
}

enum class CallSignalType {
    INCOMING_CALL,
    CALL_OFFER,
    CALL_ANSWER,
    ICE_CANDIDATE,
    CALL_REJECT,
    CALL_CANCEL,
    CALL_END,
    CALL_BUSY,
    CALL_TIMEOUT,
    CALL_ERROR
}

data class CallOfferPayload(
    val callId: UUID? = null,
    val calleeId: UUID,
    val callType: CallType,
    val sdp: String
)

data class CallAnswerPayload(
    val callId: UUID,
    val sdp: String
)

data class IceCandidatePayload(
    val callId: UUID,
    val candidate: String,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null
)

data class CallRejectPayload(
    val callId: UUID,
    val reason: String? = "REJECTED"
)

data class CallActionPayload(
    val callId: UUID
)

data class BufferedIceCandidate(
    val fromUserId: UUID,
    val candidate: String,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CallSignalEvent(
    val type: CallSignalType,
    val callId: UUID? = null,
    val callerId: UUID? = null,
    val calleeId: UUID? = null,
    val fromUserId: UUID? = null,
    val callType: CallType? = null,
    val sdp: String? = null,
    val candidate: String? = null,
    val sdpMid: String? = null,
    val sdpMLineIndex: Int? = null,
    val reason: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

data class PendingCallOfferResponse(
    val callId: UUID,
    val callerId: UUID,
    val calleeId: UUID,
    val callType: CallType,
    val sdp: String,
    val earlyIceCandidates: List<BufferedIceCandidate>,
    val createdAtMillis: Long
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class IceServerDto(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null
)

