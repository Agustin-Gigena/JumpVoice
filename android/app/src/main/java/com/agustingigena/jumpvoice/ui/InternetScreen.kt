@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.session.SessionPhase
import kotlinx.coroutines.delay

@Composable
internal fun InternetScreen(
    state: AppState,
    viewModel: JumpVoiceViewModel,
    onBack: () -> Unit,
) {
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
            Spacer(Modifier.height(12.dp))
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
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
