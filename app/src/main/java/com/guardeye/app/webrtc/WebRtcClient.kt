package com.guardeye.app.webrtc

import android.content.Context
import com.guardeye.app.model.IceCandidateData
import com.guardeye.app.model.SessionDescriptionData
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.audio.JavaAudioDeviceModule
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class WebRtcClient(
    context: Context
) {
    val eglBase: EglBase = EglBase.create()

    private val audioDeviceModule = JavaAudioDeviceModule.builder(context)
        .setUseHardwareAcousticEchoCanceler(true)
        .setUseHardwareNoiseSuppressor(true)
        .createAudioDeviceModule()

    private val peerConnectionFactory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private var localVideoSource: VideoSource? = null
    private var localVideoTrack: VideoTrack? = null
    private var localAudioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var surfaceTextureHelper: SurfaceTextureHelper? = null

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
                .setEnableInternalTracer(false)
                .createInitializationOptions()
        )
        peerConnectionFactory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(audioDeviceModule)
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun createPeerConnection(
        iceServers: List<PeerConnection.IceServer>,
        onIceCandidate: (IceCandidateData) -> Unit,
        onConnectionStateChange: (PeerConnection.PeerConnectionState) -> Unit,
        onRemoteVideoTrack: (VideoTrack) -> Unit,
        onRemoteAudioTrack: (AudioTrack) -> Unit = {}
    ): PeerConnection {
        peerConnection?.close()
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                onIceCandidate(
                    IceCandidateData(
                        sdpMid = candidate.sdpMid ?: "",
                        sdpMLineIndex = candidate.sdpMLineIndex,
                        candidate = candidate.sdp
                    )
                )
            }

            override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
                onConnectionStateChange(newState)
            }

            override fun onTrack(transceiver: RtpTransceiver?) {
                val track = transceiver?.receiver?.track()
                when (track) {
                    is VideoTrack -> onRemoteVideoTrack(track)
                    is AudioTrack -> onRemoteAudioTrack(track)
                }
            }

            override fun onSignalingChange(newState: PeerConnection.SignalingState?) = Unit
            override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState?) = Unit
            override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
            override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState?) = Unit
            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) = Unit
            override fun onAddStream(stream: MediaStream?) = Unit
            override fun onRemoveStream(stream: MediaStream?) = Unit
            override fun onDataChannel(dataChannel: DataChannel?) = Unit
            override fun onRenegotiationNeeded() = Unit
            override fun onAddTrack(receiver: RtpReceiver?, mediaStreams: Array<out MediaStream>?) = Unit
        }

        val pc = peerConnectionFactory.createPeerConnection(rtcConfig, observer)
            ?: error("Failed to create PeerConnection.")
        peerConnection = pc
        return pc
    }

    /**
     * Creates a SurfaceTextureHelper wired to a WebRTC VideoTrack so CameraX Preview
     * can stream frames directly into WebRTC without opening a second camera session.
     */
    fun attachCameraVideoTrack(streamId: String = DEFAULT_STREAM_ID): Pair<SurfaceTextureHelper, VideoTrack> {
        val pc = peerConnection ?: error("PeerConnection must be created first.")
        val helper = SurfaceTextureHelper.create("GuardEyeCaptureThread", eglBase.eglBaseContext)
        val source = peerConnectionFactory.createVideoSource(false)
        source.capturerObserver.onCapturerStarted(true)
        helper.startListening { frame ->
            source.capturerObserver.onFrameCaptured(frame)
        }
        val track = peerConnectionFactory.createVideoTrack("guardeye_video", source).apply {
            setEnabled(true)
        }
        val existingTransceiver = pc.transceivers.firstOrNull {
            it.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO &&
                it.sender.track() == null
        }
        if (existingTransceiver != null) {
            existingTransceiver.sender.setTrack(track, false)
            existingTransceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
        } else {
            pc.addTrack(track, listOf(streamId))
        }
        surfaceTextureHelper = helper
        localVideoSource = source
        localVideoTrack = track
        return helper to track
    }

    fun attachLocalAudioTrack(
        streamId: String = DEFAULT_STREAM_ID,
        initiallyEnabled: Boolean = true
    ): AudioTrack {
        val pc = peerConnection ?: error("PeerConnection must be created first.")
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
        }
        val source = peerConnectionFactory.createAudioSource(constraints)
        val track = peerConnectionFactory.createAudioTrack("guardeye_audio", source).apply {
            setEnabled(initiallyEnabled)
        }
        val existingTransceiver = pc.transceivers.firstOrNull {
            it.mediaType == org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO &&
                it.sender.track() == null
        }
        if (existingTransceiver != null) {
            existingTransceiver.sender.setTrack(track, false)
            existingTransceiver.direction = RtpTransceiver.RtpTransceiverDirection.SEND_RECV
        } else {
            pc.addTrack(track, listOf(streamId))
        }
        localAudioSource = source
        localAudioTrack = track
        return track
    }

    /**
     * Viewer side calls this to ensure it negotiates receiving camera video while also
     * being able to transmit two-way talk audio.
     */
    fun addReceiveVideoTransceiver() {
        val pc = peerConnection ?: return
        pc.addTransceiver(
            org.webrtc.MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
        )
    }

    fun setLocalMicrophoneEnabled(enabled: Boolean) {
        localAudioTrack?.setEnabled(enabled)
    }

    fun updateIceServers(iceServers: List<PeerConnection.IceServer>) {
        val pc = peerConnection ?: return
        val updated = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
        }
        pc.setConfiguration(updated)
    }

    suspend fun createOffer(iceRestart: Boolean = false): SessionDescriptionData {
        val pc = peerConnection ?: error("PeerConnection is not initialized.")
        val constraints = MediaConstraints().apply {
            if (iceRestart) {
                mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
            }
        }
        val sdp = suspendCancellableCoroutine<SessionDescription> { cont ->
            pc.createOffer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(description: SessionDescription) {
                    if (cont.isActive) cont.resume(description)
                }

                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(error ?: "Offer failed"))
                }
            }, constraints)
        }
        setLocalDescription(pc, sdp)
        return SessionDescriptionData(sdp = sdp.description, type = sdp.type.canonicalForm())
    }

    suspend fun createAnswer(): SessionDescriptionData {
        val pc = peerConnection ?: error("PeerConnection is not initialized.")
        val sdp = suspendCancellableCoroutine<SessionDescription> { cont ->
            pc.createAnswer(object : SimpleSdpObserver() {
                override fun onCreateSuccess(description: SessionDescription) {
                    if (cont.isActive) cont.resume(description)
                }

                override fun onCreateFailure(error: String?) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException(error ?: "Answer failed"))
                }
            }, MediaConstraints())
        }
        setLocalDescription(pc, sdp)
        return SessionDescriptionData(sdp = sdp.description, type = sdp.type.canonicalForm())
    }

    suspend fun setRemoteDescription(data: SessionDescriptionData) {
        val pc = peerConnection ?: error("PeerConnection is not initialized.")
        val type = SessionDescription.Type.fromCanonicalForm(data.type)
        val sdp = SessionDescription(type, data.sdp)
        suspendCancellableCoroutine<Unit> { cont ->
            pc.setRemoteDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) {
                        cont.resumeWithException(IllegalStateException(error ?: "setRemoteDescription failed"))
                    }
                }
            }, sdp)
        }
    }

    fun addIceCandidate(data: IceCandidateData) {
        peerConnection?.addIceCandidate(
            IceCandidate(data.sdpMid, data.sdpMLineIndex, data.candidate)
        )
    }

    private suspend fun setLocalDescription(pc: PeerConnection, sdp: SessionDescription) {
        suspendCancellableCoroutine<Unit> { cont ->
            pc.setLocalDescription(object : SimpleSdpObserver() {
                override fun onSetSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }

                override fun onSetFailure(error: String?) {
                    if (cont.isActive) {
                        cont.resumeWithException(IllegalStateException(error ?: "setLocalDescription failed"))
                    }
                }
            }, sdp)
        }
    }

    fun release() {
        runCatching { surfaceTextureHelper?.stopListening() }
        runCatching { localVideoSource?.capturerObserver?.onCapturerStopped() }
        runCatching { surfaceTextureHelper?.dispose() }
        runCatching { localVideoTrack?.dispose() }
        runCatching { localVideoSource?.dispose() }
        runCatching { localAudioTrack?.dispose() }
        runCatching { localAudioSource?.dispose() }
        runCatching { peerConnection?.close() }
        runCatching { peerConnection?.dispose() }
        runCatching { audioDeviceModule.release() }
        runCatching { peerConnectionFactory.dispose() }
        runCatching { eglBase.release() }
        surfaceTextureHelper = null
        localVideoTrack = null
        localVideoSource = null
        localAudioTrack = null
        localAudioSource = null
        peerConnection = null
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String?) = Unit
        override fun onSetFailure(error: String?) = Unit
    }

    companion object {
        private const val DEFAULT_STREAM_ID = "guardeye_stream"
    }
}
