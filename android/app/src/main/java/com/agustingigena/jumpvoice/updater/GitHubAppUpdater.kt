package com.agustingigena.jumpvoice.updater

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.agustingigena.jumpvoice.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class AvailableUpdate(
    val tag: String,
    val version: String,
    val apkUrl: String,
    val apkName: String,
    val expectedSha256: String?,
)

enum class InstallResult {
    STARTED,
    PERMISSION_REQUIRED,
    FAILED,
}

interface AppUpdater {
    val enabled: Boolean
    val currentVersion: String
    suspend fun checkForUpdate(): AvailableUpdate?
    suspend fun download(update: AvailableUpdate): File
    fun install(file: File): InstallResult
}

object GitHubReleaseParser {
    const val OWNER = "Agustin-Gigena"
    const val REPO = "JumpVoice"
    const val RELEASES_URL = "https://api.github.com/repos/$OWNER/$REPO/releases?per_page=20"
    private const val PLAY_STORE_INSTALLER = "com.android.vending"
    private val versionPattern = Regex("""^[vV]?(\d+)(?:\.(\d+))?(?:\.(\d+))?""")

    fun isPlayStoreInstaller(installerPackage: String?): Boolean =
        installerPackage == PLAY_STORE_INSTALLER

    fun parseLatestUpdate(json: String, currentVersion: String): AvailableUpdate? {
        val releases = runCatching { JSONArray(json) }.getOrNull() ?: return null
        val current = parseVersion(currentVersion) ?: return null
        var best: AvailableUpdate? = null
        var bestVersion: List<Int>? = null
        for (index in 0 until releases.length()) {
            val release = releases.optJSONObject(index) ?: continue
            if (release.optBoolean("draft", false)) continue
            val tag = release.optString("tag_name").trim()
            val candidateVersion = parseVersion(tag) ?: continue
            if (compareVersions(candidateVersion, current) <= 0) continue
            val asset = findApkAsset(release.optJSONArray("assets")) ?: continue
            val url = asset.optString("browser_download_url").trim()
            if (url.isEmpty()) continue
            if (bestVersion == null || compareVersions(candidateVersion, bestVersion) > 0) {
                bestVersion = candidateVersion
                best = AvailableUpdate(
                    tag = tag,
                    version = tag.removePrefix("v").removePrefix("V"),
                    apkUrl = url,
                    apkName = asset.optString("name"),
                    expectedSha256 = parseDigest(asset.optString("digest")),
                )
            }
        }
        return best
    }

    internal fun isNewer(candidateTag: String, currentVersion: String): Boolean {
        val candidate = parseVersion(candidateTag) ?: return false
        val current = parseVersion(currentVersion) ?: return false
        return compareVersions(candidate, current) > 0
    }

    private fun parseVersion(value: String): List<Int>? {
        val match = versionPattern.find(value.trim()) ?: return null
        return listOf(1, 2, 3).map { index ->
            match.groupValues.getOrNull(index)?.toIntOrNull() ?: 0
        }
    }

    private fun compareVersions(candidate: List<Int>, current: List<Int>): Int {
        for (index in 0..2) {
            if (candidate[index] != current[index]) return candidate[index].compareTo(current[index])
        }
        return 0
    }

    private fun findApkAsset(assets: JSONArray?): org.json.JSONObject? {
        if (assets == null) return null
        return (0 until assets.length())
            .mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
            .minByOrNull { if (it.optString("name").contains("debug", ignoreCase = true)) 1 else 0 }
    }

    private fun parseDigest(digest: String): String? {
        val value = digest.trim()
        if (!value.startsWith("sha256:", ignoreCase = true)) return null
        val hex = value.substringAfter(':').trim()
        return hex.takeIf { it.length == 64 && it.all { char -> char in "0123456789abcdefABCDEF" } }?.lowercase()
    }
}

class GitHubAppUpdater(
    private val context: Context,
    override val currentVersion: String = BuildConfig.VERSION_NAME,
    private val ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
) : AppUpdater {
    override val enabled: Boolean = BuildConfig.UPDATER_ENABLED && !isPlayStoreInstall(context)

    override suspend fun checkForUpdate(): AvailableUpdate? = withContext(ioDispatcher) {
        val json = fetchText(GitHubReleaseParser.RELEASES_URL)
        GitHubReleaseParser.parseLatestUpdate(json, currentVersion)
    }

    override suspend fun download(update: AvailableUpdate): File = withContext(ioDispatcher) {
        val dir = File(context.filesDir, UPDATES_DIR).apply { mkdirs() }
        val safeVersion = update.version.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(dir, "JumpVoice-$safeVersion.apk")
        val temp = File(dir, "${target.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(update.apkUrl)
            if (connection.responseCode !in 200..299) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            connection.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
            }
            val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            val expectedSha256 = update.expectedSha256
            if (expectedSha256 != null && !actualSha256.equals(expectedSha256, ignoreCase = true)) {
                throw IOException("Update checksum mismatch")
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            target
        } catch (error: Exception) {
            temp.delete()
            throw error
        } finally {
            connection?.disconnect()
        }
    }

    override fun install(file: File): InstallResult {
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(settings) }
            return InstallResult.PERMISSION_REQUIRED
        }
        return try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            InstallResult.STARTED
        } catch (_: Exception) {
            InstallResult.FAILED
        }
    }

    private fun isPlayStoreInstall(context: Context): Boolean {
        val installer = try {
            if (Build.VERSION.SDK_INT >= 30) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
        } catch (_: Exception) {
            null
        }
        return GitHubReleaseParser.isPlayStoreInstaller(installer)
    }

    private fun fetchText(url: String): String {
        var connection: HttpURLConnection? = null
        try {
            connection = openConnection(url)
            if (connection.responseCode !in 200..299) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection?.disconnect()
        }
    }

    private fun openConnection(url: String): HttpURLConnection {
        var current = URL(url)
        repeat(MAX_REDIRECTS + 1) {
            val connection = current.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "JumpVoice/$currentVersion (Android)")
            connection.setRequestProperty("Accept", "application/json, application/octet-stream")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("Invalid redirect")
                current = URL(current, location)
            } else {
                return connection
            }
        }
        throw IOException("Too many redirects")
    }

    private companion object {
        const val UPDATES_DIR = "updates"
        const val CONNECT_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 20_000
        const val MAX_REDIRECTS = 5
    }
}
