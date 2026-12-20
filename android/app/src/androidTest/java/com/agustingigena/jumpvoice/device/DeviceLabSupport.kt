package com.agustingigena.jumpvoice.device

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue

object DeviceLabSupport {
    val args: Bundle get() = InstrumentationRegistry.getArguments()

    fun requireDeviceLab() {
        assumeTrue("device lab only", args.getString("deviceLab") == "true")
    }

    fun scenario(): String = args.getString("scenario") ?: error("missing -e scenario")
    fun invite(): String = args.getString("invite") ?: error("missing -e invite")
    fun nodeIndex(): Int = args.getString("nodeIndex")?.toIntOrNull() ?: 0
    fun soakSeconds(): Long = (args.getString("soakSeconds")?.toLongOrNull() ?: 60L).coerceAtLeast(10L)
    fun triggerAddress(): String = args.getString("triggerAddress")?.takeIf { it.isNotBlank() }
        ?: error("missing -e triggerAddress; configure --trigger-map")

    fun waitUntil(timeoutMs: Long, description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(100)
        }
        error("timeout after ${timeoutMs}ms: $description")
    }
}
