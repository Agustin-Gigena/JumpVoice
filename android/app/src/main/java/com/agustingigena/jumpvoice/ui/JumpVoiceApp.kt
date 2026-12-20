@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agustingigena.jumpvoice.BuildConfig
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.monetization.AdScreenState
import com.agustingigena.jumpvoice.monetization.MonetizationViewModel
import com.agustingigena.jumpvoice.monetization.shouldRequestAdConsent
import com.agustingigena.jumpvoice.monetization.shouldShowHomeBanner
import com.agustingigena.jumpvoice.session.SessionPhase
import com.agustingigena.jumpvoice.ui.monetization.HomeAdBanner
import com.agustingigena.jumpvoice.ui.monetization.SupportScreen
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
fun JumpVoiceApp(
    viewModel: JumpVoiceViewModel = viewModel(),
    monetizationViewModel: MonetizationViewModel = viewModel(),
    onRequestConsent: () -> Unit = {},
    onBuyPremium: () -> Unit = {},
) {
    val state by viewModel.state.collectAsState()
    val monetization by monetizationViewModel.state.collectAsState()
    var route by rememberSaveable { mutableStateOf("home") }
    var showSupport by rememberSaveable { mutableStateOf(false) }
    var permissionsVisible by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = route != "home" || showSupport) {
        when {
            showSupport -> showSupport = false
            else -> route = when (route) {
                "advanced", "triggers", "internet" -> "settings"
                else -> "home"
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        permissionsVisible = false
        viewModel.refreshPermissions()
        viewModel.refreshBondedDevices()
    }
    val requestPermissions: (List<String>) -> Unit = { permissions ->
        permissionsVisible = true
        permissionLauncher.launch(permissions.distinct().toTypedArray())
    }
    LaunchedEffect(route, showSupport, state.onboarded) {
        viewModel.refreshPermissions()
        viewModel.refreshBondedDevices()
    }
    LaunchedEffect(state.tapConfirmationAddress, state.audioCaptureEnabled) {
        if (state.tapConfirmationAddress != null && state.audioCaptureEnabled) {
            viewModel.acceptPendingConfirmation()
        }
    }

    val sessionActive = state.session.phase == SessionPhase.ACTIVE
    val onboardingVisible = !state.loading && !state.onboarded
    val homeVisible = !state.loading &&
        state.onboarded &&
        route == "home" &&
        !showSupport &&
        !sessionActive
    val adState = AdScreenState(
        homeVisible = homeVisible,
        onboardingVisible = onboardingVisible,
        permissionsVisible = permissionsVisible,
        sessionActive = sessionActive,
        premium = monetization.premium,
        adsAllowedByConsent = monetization.adsAllowed,
    )
    val showBanner = shouldShowHomeBanner(adState)
    LaunchedEffect(shouldRequestAdConsent(adState)) {
        if (shouldRequestAdConsent(adState)) {
            onRequestConsent()
        }
    }

    when {
        state.loading -> LoadingScreen()
        !state.onboarded -> OnboardingScreen(state, viewModel, onRequestPermissions = requestPermissions)
        showSupport -> SupportScreen(
            state = monetization,
            onBack = { showSupport = false },
            onBuy = onBuyPremium,
            onRestore = monetizationViewModel::restorePremium,
            onClearMessage = monetizationViewModel::clearMessage,
        )
        route == "settings" -> SettingsScreen(
            state = state,
            viewModel = viewModel,
            onBack = { route = "home" },
            onOpenAdvanced = { route = "advanced" },
            onOpenTriggers = { route = "triggers" },
            onOpenInternet = { route = "internet" },
            onOpenSupport = { showSupport = true },
            onRequestPermissions = requestPermissions,
        )
        route == "advanced" -> AdvancedSettingsScreen(
            state = state,
            viewModel = viewModel,
            onBack = { route = "settings" },
        )
        route == "triggers" -> TriggersScreen(
            state = state,
            viewModel = viewModel,
            onBack = { route = "settings" },
            onRequestPermissions = requestPermissions,
        )
        route == "internet" -> InternetScreen(
            state = state,
            viewModel = viewModel,
            onBack = { route = "settings" },
        )
        else -> HomeScreen(
            state,
            viewModel,
            showBanner = showBanner,
            onOpenSettings = { route = "settings" },
            onRequestPermissions = requestPermissions,
        )
    }
}

@Composable
private fun LoadingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}

@Composable
private fun OnboardingScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onRequestPermissions: (List<String>) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(state.displayName) }
    var presetName by rememberSaveable { mutableStateOf(state.preset.name) }
    val preset = AudioPreset.valueOf(presetName)
    val permissionsLoaded = state.permissions.isNotEmpty()
    val missingPermissions = state.permissions.flatMap { it.missing }.distinct()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
    ) {
        Text(
            text = stringResource(R.string.onboarding_title),
            style = MaterialTheme.typography.headlineMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.onboarding_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.display_name_label)) },
            placeholder = { Text(stringResource(R.string.display_name_placeholder)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.audio_preset_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(8.dp))
        AudioPreset.entries.forEach { option ->
            PresetOption(
                preset = option,
                selected = preset == option,
                onClick = { presetName = option.name },
            )
        }
        Spacer(Modifier.height(24.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = stringResource(R.string.onboarding_permissions_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.onboarding_permissions_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (permissionsLoaded && missingPermissions.isEmpty()) {
                    Text(
                        text = stringResource(R.string.onboarding_permissions_all_granted),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else if (permissionsLoaded) {
                    state.permissions.filterNot { it.enabled }.forEach { permission ->
                        Text(
                            text = stringResource(capabilityMessage(permission.capability)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { onRequestPermissions(missingPermissions) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.grant_all_permissions))
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = {
                if (permissionsLoaded && missingPermissions.isNotEmpty()) {
                    onRequestPermissions(missingPermissions)
                }
                viewModel.completeOnboarding(name, preset)
            },
            enabled = name.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.continue_label))
        }
    }
}

@Composable
private fun HomeScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    showBanner: Boolean,
    onOpenSettings: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    var joinCode by rememberSaveable { mutableStateOf("") }
    val scanPrompt = stringResource(R.string.scan_qr_prompt)
    val scannerLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        result.contents?.let { scanned -> viewModel.joinGroup(scanned) }
    }
    val launchScanner = {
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    TextButton(onClick = onOpenSettings) {
                        Text(stringResource(R.string.settings))
                    }
                },
            )
        },
        bottomBar = {
            if (showBanner) {
                HomeAdBanner(adUnitId = BuildConfig.ADMOB_BANNER_UNIT_ID)
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            Text(
                text = stringResource(
                    if (state.inviteCode != null) R.string.status_group else R.string.status_idle,
                ),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(12.dp))
            SessionControls(
                state = state,
                onStart = viewModel::startSession,
                onStop = viewModel::stopSession,
                onToggleMute = viewModel::toggleMute,
                onArm = viewModel::armHandsFree,
                onDisarm = viewModel::disarm,
                onRequestPermissions = onRequestPermissions,
            )
            Spacer(Modifier.height(12.dp))
            PermissionsPanel(state.permissions, onRequestPermissions)
            Spacer(Modifier.height(12.dp))

            val inviteCode = state.inviteCode
            val groupId = state.groupId
            if (inviteCode != null && groupId != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.group_id),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = groupId,
                            style = MaterialTheme.typography.bodyLarge,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.invite_code),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = inviteCode,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.invite_qr_hint),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        QrCodeImage(
                            code = inviteCode,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(220.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                clipboard?.setPrimaryClip(ClipData.newPlainText("JumpVoice", inviteCode))
                                Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                            }) {
                                Text(stringResource(R.string.copy))
                            }
                            OutlinedButton(onClick = { viewModel.createGroup() }) {
                                Text(stringResource(R.string.new_group))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(onClick = { viewModel.leaveGroup() }) {
                            Text(stringResource(R.string.leave_group))
                        }
                    }
                }
            } else {
                Button(
                    onClick = { viewModel.createGroup() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.create_group))
                }
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.join_group_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = joinCode,
                onValueChange = {
                    joinCode = it
                    viewModel.clearMessages()
                },
                label = { Text(stringResource(R.string.join_code_label)) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { viewModel.joinGroup(joinCode) },
                enabled = joinCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.join))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    if (context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        launchScanner()
                    } else {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.scan_qr))
            }

            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.notice?.let { notice ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = notice,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }

            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun QrCodeImage(
    code: String,
    modifier: Modifier = Modifier,
) {
    val bitmap = remember(code) {
        val size = 512
        val matrix = QRCodeWriter().encode(
            code,
            BarcodeFormat.QR_CODE,
            size,
            size,
            mapOf(EncodeHintType.MARGIN to 2),
        )
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val rowOffset = y * size
            for (x in 0 until size) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) {
                    android.graphics.Color.BLACK
                } else {
                    android.graphics.Color.WHITE
                }
            }
        }
        Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(
        bitmap = bitmap,
        contentDescription = stringResource(R.string.invite_code),
        contentScale = ContentScale.Fit,
        modifier = modifier.background(Color.White),
    )
}

@Composable
internal fun PresetOption(
    preset: AudioPreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(
                text = presetTitle(preset),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = presetDescription(preset),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun presetTitle(preset: AudioPreset): String {
    return stringResource(
        when (preset) {
            AudioPreset.LATENCY -> R.string.preset_latency
            AudioPreset.BALANCED -> R.string.preset_balanced
            AudioPreset.QUALITY -> R.string.preset_quality
        },
    )
}

@Composable
internal fun presetDescription(preset: AudioPreset): String {
    return stringResource(
        when (preset) {
            AudioPreset.LATENCY -> R.string.preset_latency_desc
            AudioPreset.BALANCED -> R.string.preset_balanced_desc
            AudioPreset.QUALITY -> R.string.preset_quality_desc
        },
    )
}
