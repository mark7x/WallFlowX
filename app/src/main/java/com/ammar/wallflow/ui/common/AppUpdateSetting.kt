package com.ammar.wallflow.ui.common

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ammar.wallflow.R
import com.ammar.wallflow.utils.AppUpdater
import kotlinx.coroutines.launch

/**
 * App update: checks the latest CI build on GitHub and installs it over this app, or installs
 * an APK file you pick. Updates keep all app data, offline copies included.
 */
@Composable
fun AppUpdateSetting(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var available by remember { mutableStateOf<AppUpdater.Update?>(null) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }

    fun ensureInstallAllowed(): Boolean {
        if (AppUpdater.canInstall(context)) return true
        status = context.getString(R.string.update_allow_install)
        AppUpdater.openInstallPermission(context)
        return false
    }

    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null && ensureInstallAllowed()) {
            if (!AppUpdater.installUri(context, uri)) status = context.getString(R.string.update_no_installer)
        }
    }

    Column(modifier = modifier) {
        Text(text = stringResource(R.string.update_title), style = MaterialTheme.typography.bodyMedium)
        Text(
            text = stringResource(R.string.update_help, AppUpdater.currentVersion),
            style = MaterialTheme.typography.bodySmall,
        )
        Row(modifier = Modifier.padding(top = 4.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    status = context.getString(R.string.update_checking)
                    scope.launch {
                        when (val result = AppUpdater.check()) {
                            is AppUpdater.CheckResult.UpToDate -> {
                                available = null
                                status = context.getString(R.string.update_up_to_date, result.latest)
                            }
                            is AppUpdater.CheckResult.Available -> {
                                available = result.update
                                status = context.getString(R.string.update_available, result.update.versionName)
                            }
                            is AppUpdater.CheckResult.Failed -> status = result.reason
                        }
                        busy = false
                    }
                },
            ) { Text(text = stringResource(R.string.update_check)) }
            OutlinedButton(
                modifier = Modifier.padding(start = 8.dp),
                enabled = !busy,
                onClick = { pickApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) },
            ) { Text(text = stringResource(R.string.update_from_file)) }
        }
        available?.let { update ->
            Button(
                modifier = Modifier.padding(top = 4.dp),
                enabled = !busy,
                onClick = {
                    if (!ensureInstallAllowed()) return@Button
                    busy = true
                    progress = 0f
                    scope.launch {
                        runCatching {
                            AppUpdater.download(context, update) { progress = it }
                        }.onSuccess { file ->
                            status = context.getString(R.string.update_installing)
                            AppUpdater.installFile(context, file)
                        }.onFailure {
                            status = it.message ?: context.getString(R.string.update_download_failed)
                        }
                        progress = null
                        busy = false
                    }
                },
            ) { Text(text = stringResource(R.string.update_install, update.versionName)) }
        }
        progress?.let {
            LinearProgressIndicator(
                progress = { it },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
        status?.let { Text(text = it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
    }
}
