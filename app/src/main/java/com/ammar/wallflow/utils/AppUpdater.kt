package com.ammar.wallflow.utils

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.ammar.wallflow.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/**
 * Updates the app in place. Every CI build is published to the "debug-latest" GitHub release
 * and signed with the same key, so Android installs it over the current app and keeps all data,
 * offline copies included. Any APK file can also be installed the same way.
 */
object AppUpdater {
    private const val RELEASE_API = "https://api.github.com/repos/mark7x/WallFlowX/releases/tags/debug-latest"
    private const val APK_MIME = "application/vnd.android.package-archive"

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    data class Update(val versionName: String, val apkName: String, val apkUrl: String, val size: Long)

    sealed interface CheckResult {
        data class UpToDate(val latest: String) : CheckResult
        data class Available(val update: Update) : CheckResult
        data class Failed(val reason: String) : CheckResult
    }

    val currentVersion: String get() = BuildConfig.VERSION_NAME

    suspend fun check(): CheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val release = getJson(RELEASE_API)
            val assets = release.getJSONArray("assets")
            val files = (0 until assets.length()).map { assets.getJSONObject(it) }
            val versionUrl = files.firstOrNull { it.getString("name") == "version.json" }
                ?.getString("browser_download_url")
                ?: return@runCatching CheckResult.Failed("The latest build has no version info.")
            val latest = getJson(versionUrl).getString("versionName")
            if (compareVersions(latest, currentVersion) <= 0) return@runCatching CheckResult.UpToDate(latest)
            // The APK built for this app's flavor and this phone's processor.
            val apks = files.filter { it.getString("name").endsWith(".apk") }
            val flavor = BuildConfig.FLAVOR
            val apk = Build.SUPPORTED_ABIS.asSequence().mapNotNull { abi ->
                apks.firstOrNull { it.getString("name").let { n -> "-$flavor-" in n && "-$abi-" in n } }
            }.firstOrNull() ?: apks.firstOrNull { "-$flavor-" in it.getString("name") }
                ?: return@runCatching CheckResult.Failed("No APK for this phone in the latest build.")
            CheckResult.Available(
                Update(
                    versionName = latest,
                    apkName = apk.getString("name"),
                    apkUrl = apk.getString("browser_download_url"),
                    size = apk.optLong("size"),
                ),
            )
        }.getOrElse { CheckResult.Failed(it.message ?: "Could not reach GitHub.") }
    }

    /** Downloads the update into the app's cache. [onProgress] gets 0 to 1. */
    suspend fun download(context: Context, update: Update, onProgress: (Float) -> Unit): File =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, "wallflowx-update.apk")
            client.newCall(Request.Builder().url(update.apkUrl).build()).execute().use { response ->
                if (!response.isSuccessful) error("Download failed: HTTP ${response.code}")
                val body = response.body ?: error("Download failed: empty response")
                val total = body.contentLength().takeIf { it > 0 } ?: update.size
                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            done += read
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }
            target
        }

    /** Android asks once per app before it may install APKs. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    fun installFile(context: Context, apk: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        installUri(context, uri)
    }

    /** Opens Android's installer for an APK, a downloaded update or a file the user picked. */
    fun installUri(context: Context, uri: Uri): Boolean {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, APK_MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    private fun getJson(url: String): JSONObject {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "WallFlowX-updater")
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404) error("No published build yet.")
            if (!response.isSuccessful) error("GitHub answered HTTP ${response.code}")
            return JSONObject(response.body?.string().orEmpty())
        }
    }

    /** Compares "2.6.85" style versions; anything after "-" is ignored. */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = (x.getOrElse(i) { 0 }).compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }
}
