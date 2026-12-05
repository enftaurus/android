package software.royya.watch.features.call

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Power
import androidx.compose.material.icons.filled.PowerOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dagger.hilt.android.AndroidEntryPoint
import software.royya.watch.audio.player.PlaybackState
import software.royya.watch.core.design.RoyyaAccentLime
import software.royya.watch.core.design.RoyyaCritical
import software.royya.watch.core.design.RoyyaPrimaryDark
import software.royya.watch.core.design.RoyyaWatchTheme

@AndroidEntryPoint
class EmergencyCallActivity : ComponentActivity() {

    private val viewModel: EmergencyCallViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenOverlay()
        if (savedInstanceState == null) {
            handleIntentExtras(intent)
        }

        setContent {
            RoyyaWatchTheme {
                val uiState by viewModel.uiState.collectAsState()

                LaunchedEffect(uiState.shouldDismiss) {
                    if (uiState.shouldDismiss) {
                        finish()
                    }
                }

                EmergencyCallScreen(
                    uiState = uiState,
                    onAnswer = { viewModel.answerCall() },
                    onPressKey = { key -> viewModel.pressKeypad(key) },
                    onDismiss = { viewModel.dismissCall() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    private fun handleIntentExtras(intent: Intent?) {
        val alertId = intent?.getStringExtra(EXTRA_ALERT_ID) ?: "active"
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "అత్యవసర హెచ్చరిక: తక్కువ ఆక్సిజన్"
        val message = intent?.getStringExtra(EXTRA_MESSAGE)
            ?: "నమస్కారం! రొయ్య వాచ్ నుండి అత్యవసర హెచ్చరిక. మీ రొయ్యల చెరువులో ఆక్సిజన్ స్థాయి ప్రమాదకరంగా తగ్గిపోయింది. వెంటనే ఏరేటర్ ఆన్ చేయడానికి 1 నొక్కండి, ఏరేటర్ ఆఫ్ చేయడానికి 2 నొక్కండి."
        val doValue = if (intent?.hasExtra(EXTRA_DO_VALUE) == true) {
            intent.getFloatExtra(EXTRA_DO_VALUE, -1f).takeIf { it >= 0f }
        } else {
            null
        }
        val audioUrl = intent?.getStringExtra(EXTRA_AUDIO_URL)

        viewModel.initializeAlert(
            alertId = alertId,
            title = title,
            message = message,
            dissolvedOxygen = doValue,
            audioUrl = audioUrl
        )
    }

    private fun configureLockScreenOverlay() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            keyguardManager?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        viewModel.stopAudioOnExit()
        if (isFinishing) {
            androidx.core.app.NotificationManagerCompat.from(this).cancel(9001)
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_ALERT_ID = "extra_alert_id"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MESSAGE = "extra_message"
        const val EXTRA_DO_VALUE = "extra_do_value"
        const val EXTRA_AUDIO_URL = "extra_audio_url"

        fun createIntent(
            context: Context,
            alertId: String,
            title: String,
            message: String,
            dissolvedOxygen: Float?,
            audioUrl: String?
        ): Intent {
            return Intent(context, EmergencyCallActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                putExtra(EXTRA_ALERT_ID, alertId)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                if (dissolvedOxygen != null) {
                    putExtra(EXTRA_DO_VALUE, dissolvedOxygen)
                }
                if (!audioUrl.isNullOrBlank()) {
                    putExtra(EXTRA_AUDIO_URL, audioUrl)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Call screen: incoming-call look -> answer -> Telugu voice -> big 1 / 2 buttons -> confirmation
// ---------------------------------------------------------------------------------------------

private val CallBg = Color(0xFF0F2A25)
private val CallBgDeep = Color(0xFF0A1F1B)
private val CallMuted = Color(0xFFB8D4C8)
private val CallText = Color(0xFFE8F1EC)
private val CallGreen = Color(0xFF16A34A)
private val CallSlate = Color(0xFF475569)
private val CallRed = Color(0xFFDC2626)

@Composable
private fun EmergencyCallScreen(
    uiState: EmergencyCallUiState,
    onAnswer: () -> Unit,
    onPressKey: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val isRinging = uiState.callStage == CallStage.RINGING
    val isSpeaking = !isRinging && uiState.selectedKey == null &&
        (uiState.playbackState is PlaybackState.Playing || uiState.playbackState is PlaybackState.Loading)
    val done = uiState.resultAeratorOn != null

    val status = when {
        isRinging -> "హెచ్చరిక కాల్ వస్తోంది…"
        done -> uiState.actionFeedback ?: ""
        uiState.isSubmitting -> "పంపుతోంది…"
        uiState.actionFeedback != null -> uiState.actionFeedback
        isSpeaking -> "రొయ్య వాచ్ మాట్లాడుతోంది…"
        uiState.waitingForKey -> "1 లేదా 2 నొక్కండి"
        else -> "కాల్ కనెక్ట్ అయింది"
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(CallBg, CallBgDeep)))
            .padding(horizontal = 24.dp, vertical = 32.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(28.dp))
            Text(
                text = status,
                color = if (done) RoyyaAccentLime else CallMuted,
                fontSize = 18.sp,
                fontWeight = if (done) FontWeight.Bold else FontWeight.Normal,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))

            CallerAvatar(pulsing = isRinging || isSpeaking, speaking = isSpeaking)

            Spacer(Modifier.height(18.dp))
            Text("Royya Watch", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
            Text("Pond 01", color = RoyyaAccentLime, fontSize = 18.sp, modifier = Modifier.padding(top = 2.dp))

            if (uiState.dissolvedOxygen != null) {
                Spacer(Modifier.height(12.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(CallRed.copy(alpha = 0.18f))
                        .border(1.dp, CallRed.copy(alpha = 0.5f), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "DO ${"%.1f".format(uiState.dissolvedOxygen)} mg/L",
                        color = Color(0xFFFCA5A5),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(Modifier.height(18.dp))
            Text(
                text = uiState.message,
                color = CallText,
                fontSize = 18.sp,
                lineHeight = 26.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
            )

            Spacer(Modifier.weight(1f))

            if (isRinging) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    RoundCallButton(
                        label = "వద్దు",
                        color = CallRed,
                        icon = Icons.Filled.CallEnd,
                        modifier = Modifier.weight(1f),
                        onClick = onDismiss
                    )
                    RoundCallButton(
                        label = "ఎత్తండి",
                        color = CallGreen,
                        icon = Icons.Filled.Call,
                        modifier = Modifier.weight(1f),
                        onClick = onAnswer
                    )
                }
            } else {
                val auto = uiState.callMode == CallMode.AUTO
                val enabled = !uiState.isSubmitting && !done
                KeyButton(
                    label = if (auto) "1  •  ఆన్‌లోనే ఉంచండి" else "1  •  ఏరేటర్ ఆన్ చేయండి",
                    color = CallGreen,
                    selected = uiState.selectedKey == "1",
                    enabled = enabled,
                    onClick = { onPressKey("1") }
                )
                Spacer(Modifier.height(14.dp))
                KeyButton(
                    label = if (auto) "2  •  ఆఫ్ చేయండి" else "2  •  వద్దు",
                    color = CallSlate,
                    selected = uiState.selectedKey == "2",
                    enabled = enabled,
                    onClick = { onPressKey("2") }
                )
                Spacer(Modifier.height(22.dp))
                Button(
                    onClick = onDismiss,
                    enabled = !uiState.isSubmitting && !done,
                    colors = ButtonDefaults.buttonColors(containerColor = CallRed, disabledContainerColor = CallRed.copy(alpha = 0.35f)),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier.fillMaxWidth().height(60.dp)
                ) {
                    Icon(Icons.Filled.CallEnd, contentDescription = null, tint = Color.White)
                    Spacer(Modifier.width(10.dp))
                    Text("కాల్ ముగించండి", color = Color.White, fontSize = 18.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun CallerAvatar(pulsing: Boolean, speaking: Boolean) {
    val transition = rememberInfiniteTransition(label = "pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = if (pulsing) 1.18f else 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulseScale"
    )
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(132.dp)) {
        Box(
            modifier = Modifier
                .size(120.dp)
                .scale(pulse)
                .clip(CircleShape)
                .background(RoyyaAccentLime.copy(alpha = 0.14f))
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(92.dp)
                .clip(CircleShape)
                .background(RoyyaPrimaryDark)
                .border(2.dp, RoyyaAccentLime.copy(alpha = 0.7f), CircleShape)
        ) {
            Icon(
                imageVector = if (speaking) Icons.Filled.VolumeUp else Icons.Filled.PhoneInTalk,
                contentDescription = null,
                tint = RoyyaAccentLime,
                modifier = Modifier.size(42.dp)
            )
        }
    }
}

@Composable
private fun RoundCallButton(
    label: String,
    color: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = color),
        shape = RoundedCornerShape(50),
        modifier = modifier.height(92.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(label, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun KeyButton(
    label: String,
    color: Color,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = color,
            disabledContainerColor = if (selected) color else color.copy(alpha = 0.35f)
        ),
        shape = RoundedCornerShape(50),
        modifier = Modifier
            .fillMaxWidth()
            .height(104.dp)
            .then(if (selected) Modifier.border(3.dp, RoyyaAccentLime, RoundedCornerShape(50)) else Modifier)
    ) {
        if (selected && !enabled) {
            CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        Text(label, color = Color.White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
    }
}
