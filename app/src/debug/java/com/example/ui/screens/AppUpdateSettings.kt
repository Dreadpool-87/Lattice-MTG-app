package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.PreviewLog
import com.example.data.repository.AppRelease
import com.example.data.repository.AppUpdates
import com.example.data.repository.AppUpdateChannel
import com.example.data.repository.UpdateIndexException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun AppUpdateSettings() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var release by rememberSaveable(
        stateSaver = listSaver<AppRelease?, Any>(
            save = { value -> value?.let { listOf(it.tag, it.versionCode, it.sha256) }.orEmpty() },
            restore = { values ->
                if (values.isEmpty()) null else AppRelease(values[0] as String, values[1] as Long, values[2] as String)
            }
        )
    ) { mutableStateOf<AppRelease?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }

    val installedCode = remember(context) {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }
    val isPreview = AppUpdateChannel.forPackage(context.packageName) == AppUpdateChannel.PREVIEW
    SettingsSectionCard(title = if (isPreview) "Preview updates" else "App updates", icon = Icons.Filled.Refresh) {
        Text(if (isPreview) "Installed Preview build $installedCode" else "Installed version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        OutlinedButton(
            enabled = !busy,
            onClick = {
                busy = true
                failed = false
                scope.launch {
                    var stage = "checking release index"
                    try {
                        val update = release
                        if (update == null) {
                            status = "Checking for updates…"
                            release = AppUpdates.latest(context)
                            status = release?.let { "Version ${it.tag} is available." }
                                ?: if (isPreview) "You are up to date (Preview build $installedCode)."
                                else "No newer published update is available."
                        } else if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                            stage = "requesting installation permission"
                            status = "Allow installs from Lattice MTG, then return and tap Update again."
                            context.startActivity(
                                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                            )
                        } else {
                            stage = "downloading and verifying APK"
                            status = "Downloading and checking the update…"
                            val apk = AppUpdates.download(context, update)
                            stage = "opening Android installer"
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(uri, "application/vnd.android.package-archive")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            )
                            status = "Confirm the update in the Android installer."
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        if (stage == "checking release index" || !isPreview) release = null
                        failed = true
                        val reason = (error as? UpdateIndexException)?.message ?: error.javaClass.simpleName
                        PreviewLog.record("App updates", "Failed while $stage: $reason")
                        status = if (isPreview) {
                            "Preview update failed while $stage ($reason). Check the debug log or download the verified Preview APK manually."
                        } else "Could not prepare the update. Check your connection and try again."
                    } finally {
                        busy = false
                    }
                }
            }
        ) {
            Text(if (release == null) "Check for updates" else if (failed && isPreview) "Retry update" else "Update")
        }
        if (isPreview && (failed || release != null)) {
            OutlinedButton(enabled = !busy, onClick = {
                try {
                    val page = release?.let(AppUpdateChannel.PREVIEW::releasePageUrl)
                        ?: "https://github.com/Dreadpool-87/Lattice-MTG-app/releases"
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
                } catch (_: Exception) {
                    status = "Could not open the browser. Visit the Lattice MTG GitHub releases page and choose an android-preview release."
                }
            }) { Text("Open Preview release in browser") }
            if (release == null) Text("Choose only an android-preview-v release, not the stable app.", style = MaterialTheme.typography.bodySmall)
            if (failed && release != null) OutlinedButton(enabled = !busy, onClick = {
                release = null
                failed = false
                status = null
            }) { Text("Check again") }
        }
    }
}
