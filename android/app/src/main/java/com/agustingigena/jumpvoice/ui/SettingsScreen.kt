@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.data.AudioPreset
import com.agustingigena.jumpvoice.data.ChainSettings
import com.agustingigena.jumpvoice.data.EqBand
import com.agustingigena.jumpvoice.data.ErrorReportConsent
import com.agustingigena.jumpvoice.data.MAX_DEVICE_BUFFER_MS
import com.agustingigena.jumpvoice.data.MAX_EQ_BANDS
import com.agustingigena.jumpvoice.data.MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS
import com.agustingigena.jumpvoice.data.MAX_EXTRA_LATENCY_MS
import com.agustingigena.jumpvoice.data.MIN_DEVICE_BUFFER_MS
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

@Composable
internal fun SettingsScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onOpenTriggers: () -> Unit,
    onOpenInternet: () -> Unit,
    onOpenAudioTest: () -> Unit,
    onOpenSupport: () -> Unit,
    onRequestPermissions: (List<String>) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JumpVoiceTopBar(
                title = stringResource(R.string.settings_title),
                onBack = onBack,
                actions = {
                    Text(
                        text = stringResource(R.string.settings_version, state.currentVersion),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.display_name_section),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.displayName,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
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
                            selected = state.preset == option,
                            onClick = { viewModel.setPreset(option) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))

            Text(
                text = stringResource(R.string.transport_automatic_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.transport_automatic_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.transport_connection_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(24.dp))

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = stringResource(R.string.buffer_label),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    var bufferMs by remember(state.bufferMs) { mutableStateOf(state.bufferMs.toFloat()) }
                    Text(
                        text = stringResource(R.string.buffer_value, bufferMs.roundToInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Slider(
                        value = bufferMs,
                        onValueChange = { bufferMs = it },
                        onValueChangeFinished = { viewModel.setBufferMs(bufferMs.roundToInt()) },
                        valueRange = MIN_DEVICE_BUFFER_MS.toFloat()..MAX_DEVICE_BUFFER_MS.toFloat(),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))

            SettingsLinkCard(
                title = stringResource(R.string.advanced_settings),
                description = stringResource(R.string.advanced_settings_desc),
                onClick = onOpenAdvanced,
            )
            Spacer(Modifier.height(12.dp))
            SettingsLinkCard(
                title = stringResource(R.string.settings_triggers),
                description = stringResource(R.string.triggers_explanation),
                onClick = onOpenTriggers,
            )
            Spacer(Modifier.height(12.dp))
            SettingsLinkCard(
                title = stringResource(R.string.internet_p2p_title),
                description = stringResource(R.string.internet_p2p_desc),
                onClick = onOpenInternet,
            )
            Spacer(Modifier.height(12.dp))
            SettingsLinkCard(
                title = stringResource(R.string.audio_test_title),
                description = stringResource(R.string.audio_test_settings_desc),
                onClick = onOpenAudioTest,
            )
            Spacer(Modifier.height(12.dp))
            SettingsLinkCard(
                title = stringResource(R.string.support_entry),
                description = stringResource(R.string.premium_description),
                onClick = onOpenSupport,
            )
            if (state.updaterEnabled) {
                Spacer(Modifier.height(24.dp))
                Text(
                    text = stringResource(R.string.updates_title),
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(8.dp))
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = stringResource(R.string.update_current_version, state.currentVersion),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val update = state.availableUpdate
                        if (update != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.update_available_version, update.version),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(12.dp))
                            Button(
                                onClick = {
                                    if (state.updateReady) {
                                        viewModel.installDownloadedUpdate()
                                    } else {
                                        viewModel.downloadAndInstallUpdate()
                                    }
                                },
                                enabled = !state.updateDownloading,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    when {
                                        state.updateDownloading -> stringResource(R.string.update_downloading)
                                        state.updateReady -> stringResource(R.string.update_install)
                                        else -> stringResource(R.string.update_now)
                                    },
                                )
                            }
                        } else {
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = { viewModel.checkForUpdates(manual = true) },
                                enabled = !state.updateChecking,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    if (state.updateChecking) {
                                        stringResource(R.string.update_checking)
                                    } else {
                                        stringResource(R.string.update_check)
                                    },
                                )
                            }
                        }
                        state.updateMessage?.let { message ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = message,
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        state.updateError?.let { error ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = error,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                 Row(
                     modifier = Modifier.padding(16.dp),
                     verticalAlignment = Alignment.CenterVertically,
                 ) {
                     Column(modifier = Modifier.weight(1f)) {
                         Text(
                             text = stringResource(R.string.settings_error_reports_title),
                             style = MaterialTheme.typography.titleMedium,
                         )
                         Spacer(Modifier.height(4.dp))
                         Text(
                             text = stringResource(R.string.settings_error_reports_desc),
                             style = MaterialTheme.typography.bodySmall,
                             color = MaterialTheme.colorScheme.onSurfaceVariant,
                         )
                     }
                     Switch(
                         checked = state.errorReportConsent == ErrorReportConsent.GRANTED,
                         onCheckedChange = { enabled ->
                             viewModel.setErrorReportConsent(
                                 if (enabled) ErrorReportConsent.GRANTED else ErrorReportConsent.DENIED,
                             )
                         },
                     )
                 }
             }
             Spacer(Modifier.height(20.dp))
             PermissionsPanel(state.permissions, onRequestPermissions)
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun SettingsLinkCard(
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun AdvancedSettingsScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var extraLatency by remember(state.audioSettings.extraLatencyMs) {
        mutableStateOf(state.audioSettings.extraLatencyMs.toFloat())
    }
    var announceDelay by remember(state.audioSettings.connectionAnnounceDelaySeconds) {
        mutableStateOf(state.audioSettings.connectionAnnounceDelaySeconds.toFloat())
    }
    val profileDevices = buildList {
        addAll(state.bondedDevices)
        addAll(state.triggers.map { it.deviceAddress to it.deviceName })
        val selected = state.audioProfileAddress
        if (selected != null && none { it.first.equals(selected, ignoreCase = true) }) {
            add(selected to selected)
        }
    }.filter { it.first.isNotBlank() }
        .distinctBy { it.first.uppercase() }
        .sortedBy { it.second.lowercase() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            JumpVoiceTopBar(
                title = stringResource(R.string.advanced_settings),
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
                text = stringResource(R.string.audio_profile_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.audio_profile_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(vertical = 4.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.selectAudioProfile(null) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = state.audioProfileAddress == null,
                            onClick = { viewModel.selectAudioProfile(null) },
                        )
                        Text(stringResource(R.string.audio_profile_builtin))
                    }
                    profileDevices.forEach { (address, name) ->
                        val selected = state.audioProfileAddress.equals(address, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { viewModel.selectAudioProfile(address) }
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selected,
                                onClick = { viewModel.selectAudioProfile(address) },
                            )
                            Column {
                                Text(name)
                                Text(
                                    text = address,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))

            Text(
                text = stringResource(R.string.extra_latency_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.extra_latency_value, extraLatency.roundToInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = extraLatency,
                onValueChange = { extraLatency = it },
                onValueChangeFinished = { viewModel.setExtraLatencyMs(extraLatency.roundToInt()) },
                valueRange = 0f..MAX_EXTRA_LATENCY_MS.toFloat(),
            )
            Spacer(Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.announce_delay_title),
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = stringResource(R.string.announce_delay_value, announceDelay.roundToInt()),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = announceDelay,
                onValueChange = { announceDelay = it },
                onValueChangeFinished = {
                    viewModel.setConnectionAnnounceDelaySeconds(announceDelay.roundToInt())
                },
                valueRange = 0f..MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS.toFloat(),
                steps = MAX_CONNECTION_ANNOUNCE_DELAY_SECONDS - 1,
            )
            Text(
                text = stringResource(R.string.announce_delay_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(stringResource(R.string.tab_microphone)) },
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text(stringResource(R.string.tab_playback)) },
                )
            }
            Spacer(Modifier.height(12.dp))

            if (selectedTab == 0) {
                ChainEditor(
                    chain = state.audioSettings.micChain,
                    onCommit = viewModel::setMicChain,
                )
            } else {
                ChainEditor(
                    chain = state.audioSettings.playbackChain,
                    onCommit = viewModel::setPlaybackChain,
                )
            }

            Spacer(Modifier.height(12.dp))
            TextButton(onClick = { viewModel.resetAudioSettings() }) {
                Text(stringResource(R.string.restore_defaults))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.advanced_saved_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ChainEditor(
    chain: ChainSettings,
    onCommit: (ChainSettings) -> Unit,
) {
    var local by remember(chain) { mutableStateOf(chain) }

    fun commit(next: ChainSettings) {
        local = next
        onCommit(next)
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSlider(
                    label = stringResource(R.string.gain_label),
                    value = local.gainDb,
                    valueText = formatDb(local.gainDb),
                    valueRange = -24f..24f,
                    onValueChange = { local = local.copy(gainDb = it) },
                    onValueChangeFinished = { onCommit(local) },
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.noise_suppression_label),
                    checked = local.noiseSuppressionEnabled,
                    onCheckedChange = {
                        local = local.copy(noiseSuppressionEnabled = it)
                        onCommit(local)
                    },
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.noise_gate_label),
                    checked = local.gateEnabled,
                    onCheckedChange = {
                        local = local.copy(gateEnabled = it)
                        onCommit(local)
                    },
                )
                if (local.gateEnabled) {
                    SettingSlider(
                        label = stringResource(R.string.gate_threshold_label),
                        value = local.gateThresholdDb,
                        valueText = formatDb(local.gateThresholdDb),
                        valueRange = -80f..-10f,
                        onValueChange = { local = local.copy(gateThresholdDb = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.gate_attack_label),
                        value = local.gateAttackMs,
                        valueText = formatMs(local.gateAttackMs),
                        valueRange = 0.5f..50f,
                        onValueChange = { local = local.copy(gateAttackMs = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.gate_release_label),
                        value = local.gateReleaseMs,
                        valueText = formatMs(local.gateReleaseMs),
                        valueRange = 10f..500f,
                        onValueChange = { local = local.copy(gateReleaseMs = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.equalizer_label),
                    checked = local.eqEnabled,
                    onCheckedChange = {
                        local = local.copy(eqEnabled = it)
                        onCommit(local)
                    },
                )
                if (local.eqEnabled) {
                    local.eqBands.forEachIndexed { index, band ->
                        EqBandEditor(
                            index = index,
                            band = band,
                            canRemove = local.eqBands.size > 1,
                            onChange = { updated ->
                                local = local.copy(
                                    eqBands = local.eqBands.toMutableList().also {
                                        it[index] = updated
                                    },
                                )
                            },
                            onRemove = {
                                local = local.copy(
                                    eqBands = local.eqBands.toMutableList().also {
                                        it.removeAt(index)
                                    },
                                )
                                onCommit(local)
                            },
                            onCommit = { onCommit(local) },
                        )
                    }
                    if (local.eqBands.size < MAX_EQ_BANDS) {
                        TextButton(
                            onClick = {
                                val next = local.copy(
                                    eqBands = local.eqBands + EqBand(
                                        frequencyHz = 6_000f,
                                        q = 1f,
                                        gainDb = 0f,
                                    ),
                                )
                                commit(next)
                            },
                        ) {
                            Text(stringResource(R.string.add_band))
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.compressor_label),
                    checked = local.compressorEnabled,
                    onCheckedChange = {
                        local = local.copy(compressorEnabled = it)
                        onCommit(local)
                    },
                )
                if (local.compressorEnabled) {
                    SettingSlider(
                        label = stringResource(R.string.compressor_threshold_label),
                        value = local.compressorThresholdDb,
                        valueText = formatDb(local.compressorThresholdDb),
                        valueRange = -60f..0f,
                        onValueChange = { local = local.copy(compressorThresholdDb = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.compressor_ratio_label),
                        value = local.compressorRatio,
                        valueText = formatRatio(local.compressorRatio),
                        valueRange = 1f..20f,
                        onValueChange = { local = local.copy(compressorRatio = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.compressor_attack_label),
                        value = local.compressorAttackMs,
                        valueText = formatMs(local.compressorAttackMs),
                        valueRange = 0.5f..100f,
                        onValueChange = { local = local.copy(compressorAttackMs = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.compressor_release_label),
                        value = local.compressorReleaseMs,
                        valueText = formatMs(local.compressorReleaseMs),
                        valueRange = 10f..1000f,
                        onValueChange = { local = local.copy(compressorReleaseMs = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.compressor_makeup_label),
                        value = local.compressorMakeupDb,
                        valueText = formatDb(local.compressorMakeupDb),
                        valueRange = -12f..12f,
                        onValueChange = { local = local.copy(compressorMakeupDb = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp)) {
                SettingSwitch(
                    label = stringResource(R.string.limiter_label),
                    checked = local.limiterEnabled,
                    onCheckedChange = {
                        local = local.copy(limiterEnabled = it)
                        onCommit(local)
                    },
                )
                if (local.limiterEnabled) {
                    SettingSlider(
                        label = stringResource(R.string.limiter_ceiling_label),
                        value = local.limiterCeilingDb,
                        valueText = formatDb(local.limiterCeilingDb),
                        valueRange = -12f..0f,
                        onValueChange = { local = local.copy(limiterCeilingDb = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                    SettingSlider(
                        label = stringResource(R.string.limiter_release_label),
                        value = local.limiterReleaseMs,
                        valueText = formatMs(local.limiterReleaseMs),
                        valueRange = 5f..500f,
                        onValueChange = { local = local.copy(limiterReleaseMs = it) },
                        onValueChangeFinished = { onCommit(local) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EqBandEditor(
    index: Int,
    band: EqBand,
    canRemove: Boolean,
    onChange: (EqBand) -> Unit,
    onRemove: () -> Unit,
    onCommit: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.eq_band_title, index + 1),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                if (canRemove) {
                    TextButton(onClick = onRemove) {
                        Text(stringResource(R.string.remove_band))
                    }
                }
            }
            SettingSlider(
                label = stringResource(R.string.frequency_label),
                value = frequencyToSlider(band.frequencyHz),
                valueText = formatHz(band.frequencyHz),
                valueRange = 0f..1f,
                onValueChange = { onChange(band.copy(frequencyHz = sliderToFrequency(it))) },
                onValueChangeFinished = onCommit,
            )
            SettingSlider(
                label = stringResource(R.string.gain_db_label),
                value = band.gainDb,
                valueText = formatDb(band.gainDb),
                valueRange = -12f..12f,
                onValueChange = { onChange(band.copy(gainDb = it)) },
                onValueChangeFinished = onCommit,
            )
            SettingSlider(
                label = stringResource(R.string.q_label),
                value = band.q,
                valueText = formatQ(band.q),
                valueRange = 0.3f..10f,
                onValueChange = { onChange(band.copy(q = it)) },
                onValueChangeFinished = onCommit,
            )
        }
    }
}

@Composable
private fun SettingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SettingSlider(
    label: String,
    value: Float,
    valueText: String,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = valueText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            onValueChangeFinished = onValueChangeFinished,
            valueRange = valueRange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private const val MIN_EQ_FREQUENCY_HZ = 40.0f
private const val MAX_EQ_FREQUENCY_HZ = 16_000.0f

private fun frequencyToSlider(frequencyHz: Float): Float {
    val clamped = frequencyHz.coerceIn(MIN_EQ_FREQUENCY_HZ, MAX_EQ_FREQUENCY_HZ)
    val ratio = ln(clamped / MIN_EQ_FREQUENCY_HZ) / ln(MAX_EQ_FREQUENCY_HZ / MIN_EQ_FREQUENCY_HZ)
    return ratio.coerceIn(0f, 1f)
}

private fun sliderToFrequency(value: Float): Float {
    val ratio = value.coerceIn(0f, 1f)
    return MIN_EQ_FREQUENCY_HZ * (MAX_EQ_FREQUENCY_HZ / MIN_EQ_FREQUENCY_HZ).pow(ratio)
}

private fun formatDb(value: Float): String = String.format(Locale.US, "%+.1f dB", value)

private fun formatMs(value: Float): String = String.format(Locale.US, "%.0f ms", value)

private fun formatRatio(value: Float): String = String.format(Locale.US, "%.1f:1", value)

private fun formatQ(value: Float): String = String.format(Locale.US, "%.2f", value)

private fun formatHz(value: Float): String =
    if (value >= 1_000f) {
        String.format(Locale.US, "%.1f kHz", value / 1_000f)
    } else {
        String.format(Locale.US, "%.0f Hz", value)
    }
