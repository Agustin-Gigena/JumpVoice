@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.agustingigena.jumpvoice.ui.monetization

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.agustingigena.jumpvoice.R
import com.agustingigena.jumpvoice.monetization.MonetizationState
import com.agustingigena.jumpvoice.monetization.PremiumMessage

const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=com.agustingigena.jumpvoice"
const val SPONSORS_URL = "https://github.com/sponsors/Agustin-Gigena"
const val PRIVACY_POLICY_URL = "https://github.com/Agustin-Gigena/JumpVoice/blob/main/docs/release/privacidad.md"

@Composable
fun SupportScreen(
    state: MonetizationState,
    onBack: () -> Unit,
    onBuy: () -> Unit,
    onRestore: () -> Unit,
    onClearMessage: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            com.agustingigena.jumpvoice.ui.JumpVoiceTopBar(
                title = stringResource(R.string.support_title),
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
                text = stringResource(R.string.premium_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            when {
                state.premium -> Text(
                    text = stringResource(R.string.premium_active),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                state.billingAvailable -> {
                    Text(
                        text = stringResource(R.string.premium_description),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    val priceLabel = state.priceLabel
                    Button(
                        onClick = onBuy,
                        enabled = priceLabel != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = if (priceLabel != null) {
                                stringResource(R.string.premium_remove_ads_price, priceLabel)
                            } else {
                                stringResource(R.string.premium_loading)
                            },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onRestore,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.premium_restore))
                    }
                }
                else -> {
                    Text(
                        text = stringResource(R.string.premium_play_only),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = { uriHandler.openUri(PLAY_STORE_URL) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.premium_open_play))
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.support_donation_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.support_donation_body),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { uriHandler.openUri(SPONSORS_URL) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.support_sponsors_button))
            }
            Spacer(Modifier.height(24.dp))
            Text(
                text = stringResource(R.string.support_privacy_title),
                style = MaterialTheme.typography.titleLarge,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.support_privacy_body),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = { uriHandler.openUri(PRIVACY_POLICY_URL) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.support_privacy_button))
            }
            state.message?.let { message ->
                Spacer(Modifier.height(12.dp))
                Text(
                    text = premiumMessageText(message),
                    color = if (message is PremiumMessage.Error) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                TextButton(onClick = onClearMessage) {
                    Text(stringResource(R.string.dismiss))
                }
            }
        }
    }
}

@Composable
private fun premiumMessageText(message: PremiumMessage): String = stringResource(
    when (message) {
        PremiumMessage.PurchaseSucceeded -> R.string.premium_purchase_success
        PremiumMessage.Restored -> R.string.premium_restored
        PremiumMessage.NothingToRestore -> R.string.premium_nothing_to_restore
        PremiumMessage.Cancelled -> R.string.premium_cancelled
        PremiumMessage.PurchasePending -> R.string.premium_pending
        is PremiumMessage.Error -> R.string.premium_error
    },
)
