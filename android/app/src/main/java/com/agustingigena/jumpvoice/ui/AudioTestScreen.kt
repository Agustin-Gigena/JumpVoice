@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.Capability
import com.agustingigena.jumpvoice.session.computeCalibrationGainDb
import kotlinx.coroutines.delay
import java.util.Locale

private enum class AudioTestStage { INTRO, MIC, PLAYBACK, DONE, ERROR }

@Composable
internal fun AudioTestScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onClose: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    var stage by remember { mutableStateOf(AudioTestStage.INTRO) }
    var round by remember { mutableIntStateOf(0) }
    var liveLevel by remember { mutableFloatStateOf(-120f) }
    var resultGain by remember { mutableStateOf<Float?>(null) }
    var errorText by remember { mutableStateOf<String?>(null) }
    val micState = state.permissions.firstOrNull { it.capability == Capability.AUDIO_CAPTURE }

    fun skip() {
        viewModel.stopMicrophoneProbe()
        viewModel.skipAudioTest()
        onClose()
    }

    BackHandler { skip() }
    DisposableEffect(Unit) {
        onDispose { viewModel.stopMicrophoneProbe() }
    }

    LaunchedEffect(stage) {
        when (stage) {
            AudioTestStage.MIC -> {
                if (!viewModel.startMicrophoneProbe()) {
                    errorText = context.getString(R.string.audio_test_unavailable)
                    stage = AudioTestStage.ERROR
                    return@LaunchedEffect
                }
                delay(300)
                val roundLevels = mutableListOf<Float>()
                for (index in 1..3) {
                    round = index
                    val startedAt = SystemClock.elapsedRealtime()
                    var peak = -120f
                    while (SystemClock.elapsedRealtime() - startedAt < 2_500) {
                        val level = viewModel.micLevelDbfs()
                        liveLevel = level
                        if (level > peak) peak = level
                        delay(50)
                    }
                    roundLevels += peak
                    delay(250)
                }
                viewModel.stopMicrophoneProbe()
                liveLevel = -120f
                val gain = computeCalibrationGainDb(roundLevels)
                if (gain == null) {
                    errorText = context.getString(R.string.audio_test_no_voice)
                    stage = AudioTestStage.ERROR
                } else {
                    resultGain = gain
                    stage = AudioTestStage.PLAYBACK
                }
            }
            AudioTestStage.PLAYBACK -> {
                delay(250)
                playThreeBeeps()
                resultGain?.let { viewModel.finishAudioTest(it) }
                stage = AudioTestStage.DONE
            }
            else -> Unit
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JumpVoiceTopBar(
                title = stringResource(R.string.audio_test_title),
                onBack = { if (stage == AudioTestStage.DONE) onClose() else skip() },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            when (stage) {
                AudioTestStage.INTRO -> {
                    Text(
                        text = stringResource(R.string.audio_test_intro_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!state.audioCaptureEnabled) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.audio_test_mic_permission),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Button(
                        onClick = {
                            errorText = null
                            round = 0
                            resultGain = null
                            stage = AudioTestStage.MIC
                        },
                        enabled = state.audioCaptureEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.audio_test_start))
                    }
                    if (!state.audioCaptureEnabled) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                onRequestPermissions(
                                    micState?.missing?.ifEmpty {
                                        listOf(android.Manifest.permission.RECORD_AUDIO)
                                    } ?: listOf(android.Manifest.permission.RECORD_AUDIO),
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.grant_permission))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { skip() }) {
                        Text(stringResource(R.string.audio_test_skip))
                    }
                }
                AudioTestStage.MIC -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = stringResource(R.string.audio_test_round, round.coerceAtLeast(1)),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.audio_test_round_hint),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(16.dp))
                            LinearProgressIndicator(
                                progress = { round.coerceIn(0, 3) / 3f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = stringResource(
                                    R.string.audio_test_listening,
                                    String.format(Locale.US, "%.0f dB", liveLevel),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { skip() }) {
                        Text(stringResource(R.string.audio_test_skip))
                    }
                }
                AudioTestStage.PLAYBACK -> {
                    Text(
                        text = stringResource(R.string.audio_test_beeps),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                AudioTestStage.DONE -> {
                    Text(
                        text = stringResource(R.string.audio_test_done),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    resultGain?.let { gain ->
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(
                                R.string.audio_test_done_gain,
                                String.format(Locale.US, "%+.1f dB", gain),
                            ),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.audio_test_finish))
                    }
                }
                AudioTestStage.ERROR -> {
                    Text(
                        text = errorText ?: stringResource(R.string.audio_test_unavailable),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                errorText = null
                                stage = AudioTestStage.INTRO
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(stringResource(R.string.audio_test_retry))
                        }
                        TextButton(onClick = { skip() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.audio_test_skip))
                        }
                    }
                }
            }
        }
    }
}

private suspend fun playThreeBeeps() {
    val tone = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 90) }.getOrNull() ?: return
    try {
        repeat(3) {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
            delay(450)
        }
    } finally {
        delay(150)
        runCatching { tone.release() }
    }
}
