package com.agustingigena.jumpvoice.session

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.time.Instant

data class SessionFailure(
    val category: String,
    val message: String,
    val stackTrace: String? = null,
    val details: Map<String, String> = emptyMap(),
)

object DiagnosticLog {
    private const val MAX_EVENTS = 80
    private val events = ArrayDeque<String>()

    @Synchronized
    fun record(event: String) {
        if (events.size >= MAX_EVENTS) events.removeFirst()
        events.addLast("${Instant.now()} ${event.take(240)}")
    }

    @Synchronized
    fun snapshot(): String = events.joinToString("\n")

    @Synchronized
    fun clear() = events.clear()
}

object SessionErrorReport {
    private const val ISSUE_BASE = "https://github.com/Agustin-Gigena/JumpVoice/issues/new"
    private const val MAX_BODY_CHARS = 6000
    private val invitePattern = Regex("""\bjv1\.[A-Za-z0-9._-]+""")
    private val groupIdPattern = Regex("""\b[0-9a-fA-F]{32}\b""")
    private val macPattern = Regex("""\b(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}\b""")

    fun buildIssueUrl(context: Context, failure: SessionFailure): String {
        val body = buildBody(context, failure).take(MAX_BODY_CHARS)
        return Uri.parse(ISSUE_BASE)
            .buildUpon()
            .appendQueryParameter("title", buildTitle(failure))
            .appendQueryParameter("body", body)
            .appendQueryParameter("labels", "bug")
            .build()
            .toString()
    }

    fun redact(text: String): String = text
        .replace(invitePattern, "<invite-redacted>")
        .replace(groupIdPattern, "<group-id-redacted>")
        .replace(macPattern, "<bluetooth-address-redacted>")

    private fun buildTitle(failure: SessionFailure): String {
        val summary = redact(failure.message)
            .lineSequence()
            .firstOrNull()
            .orEmpty()
            .trim()
            .take(80)
        val category = redact(failure.category).take(40)
        return if (summary.isEmpty()) "[Auto] $category" else "[Auto] $category: $summary"
    }

    private fun buildBody(context: Context, failure: SessionFailure): String {
        val permissions = listOf(
            "microphone" to "android.permission.RECORD_AUDIO",
            "bluetooth_connect" to "android.permission.BLUETOOTH_CONNECT",
            "bluetooth_scan" to "android.permission.BLUETOOTH_SCAN",
            "notifications" to "android.permission.POST_NOTIFICATIONS",
            "nearby_wifi" to "android.permission.NEARBY_WIFI_DEVICES",
            "camera" to "android.permission.CAMERA",
        ).joinToString(", ") { (label, permission) ->
            val granted = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            "$label=$granted"
        }
        return buildString {
            appendLine("### Automatic error report")
            appendLine()
            appendLine("- Category: `${redact(failure.category)}`")
            appendLine("- Time (UTC): ${Instant.now()}")
            appendLine("- App: ${appVersion(context)}")
            appendLine("- Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("- Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("- ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
            appendLine("- Permissions: $permissions")
            if (failure.details.isNotEmpty()) {
                appendLine()
                appendLine("### Session details")
                failure.details.toSortedMap().forEach { (key, value) ->
                    appendLine("- ${redact(key)}: ${redact(value)}")
                }
            }
            appendLine()
            appendLine("### Error")
            appendLine("```text")
            appendLine(redact(failure.message))
            appendLine("```")
            failure.stackTrace?.takeIf { it.isNotBlank() }?.let { stackTrace ->
                appendLine()
                appendLine("### Stack trace")
                appendLine("```text")
                appendLine(redact(stackTrace))
                appendLine("```")
            }
            val events = DiagnosticLog.snapshot()
            if (events.isNotBlank()) {
                appendLine()
                appendLine("### Recent diagnostics")
                appendLine("```text")
                appendLine(redact(events))
                appendLine("```")
            }
            appendLine()
            appendLine("_Invite codes, group IDs and Bluetooth addresses are redacted automatically._")
        }
    }

    private fun appVersion(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        "${info.versionName ?: "unknown"} ($code)"
    }.getOrDefault("unknown")
}
