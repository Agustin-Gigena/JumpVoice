package com.agustingigena.jumpvoice

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.agustingigena.jumpvoice.ui.JumpVoiceApp
import com.agustingigena.jumpvoice.ui.JumpVoiceTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            JumpVoiceTheme {
                JumpVoiceApp()
            }
        }
    }
}
