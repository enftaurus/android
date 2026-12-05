package software.royya.watch.features.call

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import software.royya.watch.BuildConfig
import software.royya.watch.audio.player.AudioPlayerManager
import software.royya.watch.audio.player.PlaybackState
import software.royya.watch.data.remote.RoyyaApiService
import software.royya.watch.data.remote.dto.KeypadRequestDto
import software.royya.watch.data.repository.RemotePondRepository
import software.royya.watch.domain.repository.AlertRepository
import javax.inject.Inject

enum class CallStage {
    RINGING,
    ANSWERED
}

/**
 * AUTO  = the system already switched the aerator ON; the call asks "keep it on?"
 * MANUAL = the aerator is off; the call asks "turn it on?"
 */
enum class CallMode { AUTO, MANUAL }

data class EmergencyCallUiState(
    val callStage: CallStage = CallStage.RINGING,
    val callMode: CallMode = CallMode.MANUAL,
    val alertId: String = "",
    val title: String = "అత్యవసర హెచ్చరిక: తక్కువ ఆక్సిజన్",
    val message: String = "మీ రొయ్యల చెరువులో ఆక్సిజన్ స్థాయి ప్రమాదకరంగా తగ్గిపోయింది.",
    val dissolvedOxygen: Float? = null,
    val audioUrl: String = "${software.royya.watch.core.network.BackendUrl.current.trimEnd('/')}/api/voice/alert",
    val playbackState: PlaybackState = PlaybackState.Idle,
    val promptPlays: Int = 0,
    val waitingForKey: Boolean = false,
    val isSubmitting: Boolean = false,
    val selectedKey: String? = null,
    val resultAeratorOn: Boolean? = null,
    val actionFeedback: String? = null,
    val shouldDismiss: Boolean = false
)

@HiltViewModel
class EmergencyCallViewModel @Inject constructor(
    private val apiService: RoyyaApiService,
    private val audioPlayerManager: AudioPlayerManager,
    private val callRinger: EmergencyCallRinger,
    private val alertRepository: AlertRepository,
    private val remotePondRepository: RemotePondRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(EmergencyCallUiState())
    val uiState: StateFlow<EmergencyCallUiState> = _uiState.asStateFlow()

    private val baseUrl = software.royya.watch.core.network.BackendUrl.current.trimEnd('/')
    private var promptJob: Job? = null

    init {
        viewModelScope.launch {
            audioPlayerManager.playbackState.collect { state ->
                _uiState.value = _uiState.value.copy(playbackState = state)
            }
        }
    }

    fun initializeAlert(
        alertId: String,
        title: String,
        message: String,
        dissolvedOxygen: Float?,
        audioUrl: String?
    ) {
        val resolvedAudioUrl = when {
            audioUrl.isNullOrBlank() -> "$baseUrl/api/voice/alert"
            audioUrl.startsWith("/") -> "$baseUrl$audioUrl"
            else -> audioUrl
        }
        promptJob?.cancel()
        audioPlayerManager.stop()
        _uiState.value = EmergencyCallUiState(
            callStage = CallStage.RINGING,
            alertId = alertId,
            title = title,
            message = message,
            dissolvedOxygen = dissolvedOxygen,
            audioUrl = resolvedAudioUrl
        )
        callRinger.startRinging()
    }

    /** Farmer picked up: stop ringing, find out the situation, then speak (up to 3 times). */
    fun answerCall() {
        if (_uiState.value.callStage == CallStage.ANSWERED) return
        callRinger.stopRinging()
        _uiState.value = _uiState.value.copy(callStage = CallStage.ANSWERED)

        promptJob = viewModelScope.launch {
            val mode = try {
                val data = apiService.getSystemData().body()
                if (data != null && data.mode.equals("AUTO", true) && data.aeratorState.equals("ON", true)) {
                    CallMode.AUTO
                } else {
                    CallMode.MANUAL
                }
            } catch (e: Throwable) {
                CallMode.MANUAL
            }
            _uiState.value = _uiState.value.copy(callMode = mode)

            repeat(MAX_PROMPTS) { i ->
                if (_uiState.value.selectedKey != null) return@launch
                _uiState.value = _uiState.value.copy(promptPlays = i + 1, waitingForKey = false)
                audioPlayerManager.play(_uiState.value.audioUrl, useAlarmStream = true)
                awaitPlaybackEnd(PROMPT_TIMEOUT_MS)
                if (_uiState.value.selectedKey != null) return@launch
                _uiState.value = _uiState.value.copy(waitingForKey = true)
                delay(GAP_BETWEEN_PROMPTS_MS)
            }
            // Nobody pressed 1 or 2: close the call (backend records it as "declined")
            if (_uiState.value.selectedKey == null) dismissCall()
        }
    }

    fun pressKeypad(key: String) {
        if (_uiState.value.isSubmitting) return
        promptJob?.cancel()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSubmitting = true, selectedKey = key)
            callRinger.stopRinging()
            audioPlayerManager.stop()

            var aeratorOn = key == "1"
            try {
                val resp = apiService.keypadInput(KeypadRequestDto(key))
                if (!resp.isSuccessful) {
                    _uiState.value = _uiState.value.copy(
                        isSubmitting = false,
                        selectedKey = null,
                        actionFeedback = "సర్వర్ లోపం (${resp.code()}) — మళ్ళీ ప్రయత్నించండి"
                    )
                    return@launch
                }
                resp.body()?.let { aeratorOn = it.aeratorState.equals("ON", true) }
                alertRepository.acknowledgeAlert(_uiState.value.alertId)
                remotePondRepository.refreshNow()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSubmitting = false,
                    selectedKey = null,
                    actionFeedback = "నెట్‌వర్క్ లోపం: ${e.message ?: "కనెక్షన్ లేదు"}"
                )
                return@launch
            }

            _uiState.value = _uiState.value.copy(
                isSubmitting = false,
                resultAeratorOn = aeratorOn,
                actionFeedback = if (aeratorOn) "ఏరేటర్ ఆన్ ✓" else "ఏరేటర్ ఆఫ్ ✓"
            )
            // Spoken confirmation ("సరే అండీ, ఏరేటర్ ఆన్ చేశాను…"), then hang up
            audioPlayerManager.play("$baseUrl/api/voice/confirm", useAlarmStream = true)
            awaitPlaybackEnd(CONFIRM_TIMEOUT_MS)
            delay(600L)
            _uiState.value = _uiState.value.copy(shouldDismiss = true)
        }
    }

    fun dismissCall() {
        if (_uiState.value.isSubmitting) return
        promptJob?.cancel()
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSubmitting = true)
            callRinger.stopRinging()
            audioPlayerManager.stop()
            alertRepository.acknowledgeAlert(_uiState.value.alertId)
            _uiState.value = _uiState.value.copy(isSubmitting = false, shouldDismiss = true)
        }
    }

    fun stopAudioOnExit() {
        promptJob?.cancel()
        callRinger.stopRinging()
        audioPlayerManager.stop()
    }

    /** Waits until the current clip has started and then finished (or failed), with a timeout. */
    private suspend fun awaitPlaybackEnd(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) {
            audioPlayerManager.playbackState.first {
                it is PlaybackState.Playing || it is PlaybackState.Error || it is PlaybackState.Completed
            }
            audioPlayerManager.playbackState.first {
                it is PlaybackState.Completed || it is PlaybackState.Error || it is PlaybackState.Idle
            }
        }
    }

    override fun onCleared() {
        stopAudioOnExit()
        super.onCleared()
    }

    private companion object {
        const val MAX_PROMPTS = 3
        const val PROMPT_TIMEOUT_MS = 40_000L
        const val CONFIRM_TIMEOUT_MS = 12_000L
        const val GAP_BETWEEN_PROMPTS_MS = 2_500L
    }
}
