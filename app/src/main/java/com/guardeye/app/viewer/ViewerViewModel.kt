package com.guardeye.app.viewer

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guardeye.app.GuardEyeApplication
import com.guardeye.app.model.DeviceLocation
import com.guardeye.app.model.GuardDevice
import com.guardeye.app.webrtc.NetworkMonitor
import com.guardeye.app.webrtc.WebRtcClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

data class ViewerUiState(
    val connectionState: String = "IDLE",
    val statusText: String = "Ready to connect",
    val isTalkEnabled: Boolean = false,
    val isSpeakerEnabled: Boolean = true,
    val isRendererReady: Boolean = false,
    val remoteLocation: DeviceLocation? = null,
    val cameraStatus: String = "offline",
    val errorMessage: String? = null
)

class ViewerViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as GuardEyeApplication
    private val audioManager = application.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val networkMonitor = NetworkMonitor(application)

    private val _uiState = MutableStateFlow(ViewerUiState())
    val uiState: StateFlow<ViewerUiState> = _uiState.asStateFlow()

    private var webRtcClient: WebRtcClient? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var attachedSink: VideoSink? = null
    private var activeSessionId: String? = null
    private var answerApplied = false

    private var callJob: Job? = null
    private var deviceWatchJob: Job? = null
    private var turnRefreshJob: Job? = null
    private var networkWatchJob: Job? = null

    fun getEglContext(): EglBase.Context? = webRtcClient?.eglBase?.eglBaseContext

    fun attachVideoSink(sink: VideoSink) {
        attachedSink = sink
        remoteVideoTrack?.addSink(sink)
    }

    fun detachVideoSink(sink: VideoSink) {
        remoteVideoTrack?.removeSink(sink)
        if (attachedSink === sink) {
            attachedSink = null
        }
    }

    fun connect(viewerDevice: GuardDevice, targetCamera: GuardDevice) {
        if (!app.isFirebaseConfigured) {
            _uiState.update { it.copy(errorMessage = "Firebase is not configured.") }
            return
        }
        disconnect()

        watchCameraDevice(viewerDevice.ownerUid, targetCamera.deviceId)
        configureAudioForCall(speakerOn = _uiState.value.isSpeakerEnabled)

        callJob = viewModelScope.launch {
            try {
                _uiState.update {
                    it.copy(
                        connectionState = "CONNECTING",
                        statusText = "Fetching Cloudflare TURN credentials...",
                        errorMessage = null
                    )
                }

                val iceServers = app.turnCredentialsProvider.fetchIceServers()

                val client = WebRtcClient(app)
                webRtcClient = client
                answerApplied = false
                _uiState.update { it.copy(isRendererReady = true) }

                client.createPeerConnection(
                    iceServers = iceServers,
                    onIceCandidate = { candidate ->
                        val sid = activeSessionId ?: return@createPeerConnection
                        viewModelScope.launch(Dispatchers.IO) {
                            runCatching {
                                app.signalingClient.addIceCandidate(
                                    sessionId = sid,
                                    isCaller = true,
                                    candidate = candidate
                                )
                            }
                        }
                    },
                    onConnectionStateChange = { state ->
                        _uiState.update {
                            it.copy(
                                connectionState = state.name,
                                statusText = when (state) {
                                    PeerConnection.PeerConnectionState.CONNECTED -> "Live stream connected"
                                    PeerConnection.PeerConnectionState.CONNECTING -> "Negotiating peer connection..."
                                    PeerConnection.PeerConnectionState.DISCONNECTED -> "Reconnecting..."
                                    PeerConnection.PeerConnectionState.FAILED -> "Connection failed"
                                    PeerConnection.PeerConnectionState.CLOSED -> "Disconnected"
                                    else -> state.name
                                }
                            )
                        }
                    },
                    onRemoteVideoTrack = { track ->
                        remoteVideoTrack = track
                        attachedSink?.let { sink -> track.addSink(sink) }
                    }
                )

                client.addReceiveVideoTransceiver()
                client.attachLocalAudioTrack(initiallyEnabled = _uiState.value.isTalkEnabled)

                val offer = client.createOffer()
                val sessionId = app.signalingClient.createSessionWithOffer(
                    ownerUid = viewerDevice.ownerUid,
                    callerDeviceId = viewerDevice.deviceId,
                    calleeDeviceId = targetCamera.deviceId,
                    offer = offer
                )
                activeSessionId = sessionId
                _uiState.update { it.copy(statusText = "Waiting for camera answer...") }

                launch {
                    app.signalingClient.observeSession(sessionId).collect { session ->
                        val answer = session?.answer ?: return@collect
                        if (!answerApplied) {
                            answerApplied = true
                            client.setRemoteDescription(answer)
                        }
                    }
                }

                launch {
                    app.signalingClient.observeRemoteCandidates(sessionId, listenForCaller = false)
                        .collect { candidate ->
                            client.addIceCandidate(candidate)
                        }
                }

                startTurnRefreshLoop(client)
                startNetworkReconnectWatcher(client)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(
                        connectionState = "FAILED",
                        statusText = "Connection error",
                        errorMessage = t.localizedMessage ?: t::class.java.simpleName
                    )
                }
            }
        }
    }

    fun toggleTwoWayTalk() {
        val next = !_uiState.value.isTalkEnabled
        _uiState.update { it.copy(isTalkEnabled = next) }
        webRtcClient?.setLocalMicrophoneEnabled(next)
    }

    fun toggleSpeaker() {
        val next = !_uiState.value.isSpeakerEnabled
        _uiState.update { it.copy(isSpeakerEnabled = next) }
        audioManager.isSpeakerphoneOn = next
    }

    fun triggerManualIceRestart() {
        val client = webRtcClient ?: return
        val sessionId = activeSessionId ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(statusText = "Restarting ICE connection...") }
            runCatching {
                val refreshed = app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
                client.updateIceServers(refreshed)
                answerApplied = false
                val newOffer = client.createOffer(iceRestart = true)
                app.signalingClient.writeOffer(sessionId, newOffer)
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.localizedMessage) }
            }
        }
    }

    private fun startTurnRefreshLoop(client: WebRtcClient) {
        turnRefreshJob?.cancel()
        turnRefreshJob = viewModelScope.launch {
            while (isActive) {
                delay(50 * 60 * 1000L)
                runCatching {
                    val refreshed = app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
                    client.updateIceServers(refreshed)
                }
            }
        }
    }

    private fun startNetworkReconnectWatcher(client: WebRtcClient) {
        networkWatchJob?.cancel()
        networkWatchJob = viewModelScope.launch {
            networkMonitor.observeNetworkChanges().collect {
                val sessionId = activeSessionId ?: return@collect
                runCatching {
                    val refreshed = app.turnCredentialsProvider.fetchIceServers(forceRefresh = true)
                    client.updateIceServers(refreshed)
                    answerApplied = false
                    val restartOffer = client.createOffer(iceRestart = true)
                    app.signalingClient.writeOffer(sessionId, restartOffer)
                }
            }
        }
    }

    private fun watchCameraDevice(ownerUid: String, cameraDeviceId: String) {
        deviceWatchJob?.cancel()
        deviceWatchJob = viewModelScope.launch {
            app.pairingRepository.observeOwnedDevices(ownerUid).collect { devices ->
                val cam = devices.firstOrNull { it.deviceId == cameraDeviceId } ?: return@collect
                _uiState.update {
                    it.copy(
                        remoteLocation = cam.location,
                        cameraStatus = cam.status
                    )
                }
            }
        }
    }

    private fun configureAudioForCall(speakerOn: Boolean) {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager.isSpeakerphoneOn = speakerOn
        }
    }

    fun disconnect() {
        turnRefreshJob?.cancel()
        networkWatchJob?.cancel()
        deviceWatchJob?.cancel()
        callJob?.cancel()

        val sid = activeSessionId
        activeSessionId = null
        if (sid != null && app.isFirebaseConfigured) {
            viewModelScope.launch(Dispatchers.IO) {
                app.signalingClient.endSession(sid)
            }
        }

        attachedSink?.let { sink -> remoteVideoTrack?.removeSink(sink) }
        remoteVideoTrack = null
        webRtcClient?.release()
        webRtcClient = null

        runCatching {
            audioManager.mode = AudioManager.MODE_NORMAL
            audioManager.isSpeakerphoneOn = false
        }
    }

    override fun onCleared() {
        disconnect()
        super.onCleared()
    }
}
