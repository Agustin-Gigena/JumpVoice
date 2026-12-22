@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
)

package com.agustingigena.jumpvoice.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.agustingigena.jumpvoice.BuildConfig
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.GroupInviteCodec
import com.agustingigena.jumpvoice.monetization.AdScreenState
import com.agustingigena.jumpvoice.monetization.MonetizationViewModel
import com.agustingigena.jumpvoice.monetization.shouldRequestAdConsent
import com.agustingigena.jumpvoice.monetization.shouldShowHomeBanner
import com.agustingigena.jumpvoice.session.SessionErrorReport
import com.agustingigena.jumpvoice.session.SessionFailure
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
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshErrorConsentPrompt()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var route by rememberSaveable { mutableStateOf("home") }
    var showSupport by rememberSaveable { mutableStateOf(false) }
    var permissionsVisible by rememberSaveable { mutableStateOf(false) }
    var dismissedUpdateTag by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = (route != "home" && route != "audio_test") || showSupport) {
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
    LaunchedEffect(
        state.pendingAudioTest,
        state.onboarded,
        state.loading,
        state.session.phase,
        showSupport,
    ) {
        if (!state.loading &&
            state.onboarded &&
            !showSupport &&
            state.pendingAudioTest &&
            state.session.phase != SessionPhase.ACTIVE
        ) {
            route = "audio_test"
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
        adsConsentDenied = monetization.adsConsentDenied,
    )
    val showBanner = shouldShowHomeBanner(adState)
    LaunchedEffect(shouldRequestAdConsent(adState), monetization.consentRetryToken) {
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
            onOpenAudioTest = viewModel::requestAudioTest,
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
        route == "audio_test" -> AudioTestScreen(
            state = state,
            viewModel = viewModel,
            onClose = { route = "home" },
            onRequestPermissions = requestPermissions,
        )
        else -> HomeScreen(
            state,
            viewModel,
            showBanner = showBanner,
            onOpenSettings = { route = "settings" },
            onRequestPermissions = requestPermissions,
        )
    }
    val update = state.availableUpdate
    if (state.onboarded && state.updaterEnabled && update != null && update.tag != dismissedUpdateTag) {
        AlertDialog(
            onDismissRequest = { dismissedUpdateTag = update.tag },
            title = { Text(stringResource(R.string.update_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.update_message, update.version, state.currentVersion))
                    state.updateError?.let { error ->
                        Spacer(Modifier.height(8.dp))
                        Text(text = error, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (state.updateReady) {
                            viewModel.installDownloadedUpdate()
                        } else {
                            viewModel.downloadAndInstallUpdate()
                        }
                    },
                    enabled = !state.updateDownloading,
                ) {
                    Text(
                        when {
                            state.updateDownloading -> stringResource(R.string.update_downloading)
                            state.updateReady -> stringResource(R.string.update_install)
                            else -> stringResource(R.string.update_now)
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { dismissedUpdateTag = update.tag }) {
                    Text(stringResource(R.string.update_later))
                }
            },
        )
    }
    val showErrorConsent = state.errorReportConsent == ErrorReportConsent.UNSET &&
        (state.error != null || state.errorConsentPromptPending)
    if (showErrorConsent) {
        AlertDialog(
            onDismissRequest = {
                viewModel.setErrorReportConsent(ErrorReportConsent.DENIED)
            },
            title = { Text(stringResource(R.string.error_consent_title)) },
            text = { Text(stringResource(R.string.error_consent_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val message = state.error
                        viewModel.setErrorReportConsent(ErrorReportConsent.GRANTED)
                        if (message != null) {
                            val url = SessionErrorReport.buildIssueUrl(
                                context,
                                SessionFailure(category = "ui_error", message = message),
                            )
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.error_consent_share))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.setErrorReportConsent(ErrorReportConsent.DENIED)
                    },
                ) {
                    Text(stringResource(R.string.error_consent_decline))
                }
            },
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
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 24.dp),
    ) {
        JumpVoiceLogo(markSize = 44.dp)
        Spacer(Modifier.height(24.dp))
        Text(
            text = stringResource(R.string.onboarding_title),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.onboarding_subtitle),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))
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
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.height(8.dp))
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(4.dp)) {
                AudioPreset.entries.forEach { option ->
                    PresetOption(
                        preset = option,
                        selected = preset == option,
                        onClick = { presetName = option.name },
                    )
                }
            }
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
                        color = MaterialTheme.colorScheme.secondary,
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
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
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
    var showCreateGroupDialog by rememberSaveable { mutableStateOf(false) }
    var newGroupName by rememberSaveable { mutableStateOf("") }
    var pendingRemoveGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    val defaultGroupName = stringResource(R.string.default_group_name)
    val sessionActive = state.session.phase == SessionPhase.ACTIVE
    val openCreateGroupDialog = {
        newGroupName = defaultGroupName
        showCreateGroupDialog = true
    }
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { JumpVoiceLogo(markSize = 28.dp) },
                actions = {
                    TextButton(onClick = onOpenSettings) {
                        Text(stringResource(R.string.settings))
                    }
                },
                colors = jumpVoiceTopBarColors(),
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
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = stringResource(R.string.home_hero_title),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.home_hero_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FeatureChip(stringResource(R.string.home_chip_nodes))
                FeatureChip(stringResource(R.string.home_chip_mesh))
                FeatureChip(stringResource(R.string.home_chip_accounts))
            }
            Spacer(Modifier.height(20.dp))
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
            Spacer(Modifier.height(20.dp))

            Text(
                text = stringResource(R.string.group_section_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            val inviteCode = state.inviteCode
            val groupId = state.groupId
            if (inviteCode != null && groupId != null) {
                val groupName = state.groupName ?: defaultGroupName
                val shareCode = remember(inviteCode, groupName) { GroupInviteCodec.encode(inviteCode, groupName) }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = groupName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.group_id),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = groupId,
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = JumpVoiceMono,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.small,
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = stringResource(R.string.invite_code),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                SelectionContainer {
                                    Text(
                                        text = shareCode,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontFamily = JumpVoiceMono,
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = stringResource(R.string.invite_qr_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        QrCodeImage(
                            code = shareCode,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .size(184.dp)
                                .clip(MaterialTheme.shapes.small),
                        )
                        Spacer(Modifier.height(16.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    clipboard?.setPrimaryClip(ClipData.newPlainText("JumpVoice", shareCode))
                                    Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.copy))
                            }
                            OutlinedButton(
                                onClick = openCreateGroupDialog,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.new_group))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = { viewModel.leaveGroup() },
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        ) {
                            Text(stringResource(R.string.leave_group))
                        }
                    }
                }
            } else {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.group_empty_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = openCreateGroupDialog,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Text(stringResource(R.string.create_group))
                        }
                    }
                }
            }

            if (state.groupHistory.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text(
                    text = stringResource(R.string.group_history_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(8.dp))
                if (sessionActive) {
                    Text(
                        text = stringResource(R.string.group_history_blocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        state.groupHistory.forEachIndexed { index, group ->
                            val isCurrent = group.groupId == state.groupId
                            val groupName = group.groupName?.takeIf { it.isNotBlank() } ?: defaultGroupName
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = groupName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isCurrent) {
                                            Text(
                                                text = stringResource(R.string.group_history_current),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                    Text(
                                        text = group.groupId,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontFamily = JumpVoiceMono,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (!isCurrent) {
                                    TextButton(
                                        onClick = { viewModel.selectHistoryGroup(group.groupId) },
                                        enabled = !sessionActive,
                                    ) {
                                        Text(stringResource(R.string.group_history_switch))
                                    }
                                }
                                TextButton(
                                    onClick = { pendingRemoveGroupId = group.groupId },
                                    enabled = !(sessionActive && isCurrent),
                                ) {
                                    Text(stringResource(R.string.group_history_remove))
                                }
                            }
                            if (index < state.groupHistory.lastIndex) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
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
                text = stringResource(R.string.join_group_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    OutlinedTextField(
                        value = joinCode,
                        onValueChange = {
                            joinCode = it
                            viewModel.clearMessages()
                        },
                        label = { Text(stringResource(R.string.join_code_label)) },
                        minLines = 2,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = { viewModel.joinGroup(joinCode) },
                        enabled = joinCode.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.scan_qr))
                    }
                }
            }

            state.error?.let { error ->
                Spacer(Modifier.height(8.dp))
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                text = stringResource(R.string.security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
    if (showCreateGroupDialog) {
        AlertDialog(
            onDismissRequest = { showCreateGroupDialog = false },
            title = { Text(stringResource(R.string.group_name_dialog_title)) },
            text = {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it.take(64) },
                    label = { Text(stringResource(R.string.group_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = newGroupName.trim()
                        if (name.isNotEmpty()) {
                            viewModel.createGroup(name)
                            showCreateGroupDialog = false
                        }
                    },
                    enabled = newGroupName.isNotBlank(),
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateGroupDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    pendingRemoveGroupId?.let { removingId ->
        val isCurrent = removingId == state.groupId
        val pendingName = state.groupHistory
            .firstOrNull { it.groupId == removingId }
            ?.groupName
            ?.takeIf { it.isNotBlank() }
            ?: defaultGroupName
        AlertDialog(
            onDismissRequest = { pendingRemoveGroupId = null },
            title = { Text(stringResource(R.string.group_history_remove_title)) },
            text = {
                Text(
                    stringResource(
                        if (isCurrent) {
                            R.string.group_history_remove_current_body
                        } else {
                            R.string.group_history_remove_body
                        },
                        pendingName,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoveGroupId = null
                        viewModel.removeHistoryGroup(removingId)
                    },
                ) {
                    Text(stringResource(R.string.group_history_remove))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveGroupId = null }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun FeatureChip(label: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
            maxLines = 1,
        )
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
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp),
        ) {
            Text(
                text = presetTitle(preset),
                style = MaterialTheme.typography.titleMedium,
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
