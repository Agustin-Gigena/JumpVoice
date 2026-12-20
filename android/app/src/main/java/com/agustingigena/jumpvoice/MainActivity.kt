package com.agustingigena.jumpvoice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.lifecycle.lifecycleScope
import com.agustingigena.jumpvoice.monetization.MonetizationViewModel
import com.agustingigena.jumpvoice.ui.JumpVoiceApp
import com.agustingigena.jumpvoice.ui.JumpVoiceTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val monetizationViewModel: MonetizationViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        setContent {
            JumpVoiceTheme {
                JumpVoiceApp(
                    monetizationViewModel = monetizationViewModel,
                    onRequestConsent = { monetizationViewModel.requestConsent(this) },
                    onBuyPremium = { monetizationViewModel.buyPremium(this) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        monetizationViewModel.refreshEntitlement()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch {
            (application as JumpVoiceApplication).container.sessionController.onAppVisible()
        }
    }

    private fun handleIntent(intent: Intent?) {
        val address = intent?.getStringExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS) ?: return
        (application as JumpVoiceApplication).container.intentBus.openTriggerConfirmation(address)
        intent.removeExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS)
    }

    companion object {
        const val EXTRA_CONFIRM_TRIGGER_ADDRESS = "com.agustingigena.jumpvoice.CONFIRM_TRIGGER_ADDRESS"

        fun intent(context: Context, confirmTriggerAddress: String? = null): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (confirmTriggerAddress != null) {
                    putExtra(EXTRA_CONFIRM_TRIGGER_ADDRESS, confirmTriggerAddress)
                }
            }
    }
}
