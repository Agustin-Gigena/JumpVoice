@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.SessionPhase
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay

@Composable
internal fun InternetScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    var offerCodeInput by rememberSaveable { mutableStateOf("") }
    var answerCodeInput by rememberSaveable { mutableStateOf("") }
    var scanTarget by rememberSaveable { mutableStateOf("") }
    val scanPrompt = stringResource(R.string.scan_qr_prompt)
    val scannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents ?: return@rememberLauncherForActivityResult
        when (scanTarget) {
            "offer" -> offerCodeInput = contents
            "answer" -> answerCodeInput = contents
        }
    }
    val launchScanner: () -> Unit = {
        scannerLauncher.launch(
            ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt(scanPrompt)
                .setBeepEnabled(false)
                .setOrientationLocked(true)
                .setCaptureActivity(PortraitCaptureActivity::class.java),
        )
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchScanner()
        } else {
            Toast.makeText(context, R.string.camera_permission_needed, Toast.LENGTH_SHORT).show()
        }
    }
    val startScan: (String) -> Unit = { target ->
        scanTarget = target
        if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val sessionActive = state.session.phase == SessionPhase.ACTIVE
    LaunchedEffect(sessionActive) {
        if (sessionActive) {
            while (true) {
                viewModel.refreshInternetState()
                delay(1_000)
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JumpVoiceTopBar(
                title = stringResource(R.string.internet_p2p_title),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.internet_p2p_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(
                    R.string.internet_status_label,
                    internetStateLabel(state.internetState),
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            state.transportNotice?.let { notice ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = notice,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (!sessionActive) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.internet_requires_session),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(16.dp))

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.internet_offer_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.internet_offer_explain),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.startInternetOffer() },
                        enabled = sessionActive && !state.internetBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.internet_create_offer))
                    }
                    state.internetOfferCode?.let { offerCode ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.internet_offer_code),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = offerCode,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        QrCodeImage(
                            code = offerCode,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(220.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            clipboard?.setPrimaryClip(ClipData.newPlainText("JumpVoice offer", offerCode))
                            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                        }) {
                            Text(stringResource(R.string.copy))
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = answerCodeInput,
                            onValueChange = {
                                answerCodeInput = it
                                viewModel.clearMessages()
                            },
                            label = { Text(stringResource(R.string.internet_answer_code)) },
                            minLines = 3,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { viewModel.acceptInternetAnswer(answerCodeInput) },
                                enabled = answerCodeInput.isNotBlank() && !state.internetBusy,
                            ) {
                                Text(stringResource(R.string.internet_connect_answer))
                            }
                            OutlinedButton(onClick = { startScan("answer") }) {
                                Text(stringResource(R.string.internet_scan_answer))
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.internet_join_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.internet_join_explain),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = offerCodeInput,
                        onValueChange = {
                            offerCodeInput = it
                            viewModel.clearMessages()
                        },
                        label = { Text(stringResource(R.string.internet_offer_code)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { viewModel.acceptInternetOffer(offerCodeInput) },
                            enabled = sessionActive && offerCodeInput.isNotBlank() && !state.internetBusy,
                        ) {
                            Text(stringResource(R.string.internet_join_offer))
                        }
                        OutlinedButton(onClick = { startScan("offer") }) {
                            Text(stringResource(R.string.internet_scan_offer))
                        }
                    }
                    state.internetAnswerCode?.let { answerCode ->
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.internet_answer_code),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = answerCode,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        QrCodeImage(
                            code = answerCode,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(220.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            clipboard?.setPrimaryClip(ClipData.newPlainText("JumpVoice answer", answerCode))
                            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                        }) {
                            Text(stringResource(R.string.copy))
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = stringResource(R.string.internet_answer_explain),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = stringResource(R.string.internet_no_turn_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun internetStateLabel(value: String): String {
    return stringResource(
        when (value) {
            "connecting" -> R.string.internet_state_connecting
            "connected" -> R.string.internet_state_connected
            "reconnecting" -> R.string.internet_state_reconnecting
            "unavailable" -> R.string.internet_state_unavailable
            "closed" -> R.string.internet_state_closed
            else -> R.string.internet_state_none
        },
    )
}
