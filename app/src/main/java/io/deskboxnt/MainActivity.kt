package io.deskboxnt

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.deskboxnt.ui.DeskBoxSetupScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val graph by lazy { (application as DeskBoxApplication).graph }
    private var transientMessage by mutableStateOf<String?>(null)

    private val openImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            graph.commands.startImport(uri)
            transientMessage = null
        } catch (error: Exception) {
            transientMessage = "Could not hand the selected ESD to setup: ${error.message}"
        }
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            transientMessage = "Notifications are disabled. Android still shows the setup under Active apps."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()
        runCommand(graph.commands::reconcileOnVisibleLaunch)

        setContent {
            val state by graph.states.state.collectAsStateWithLifecycle()
            val phase3State by graph.phase3.state.collectAsStateWithLifecycle()
            val image = graph.catalog.defaultImage()
            val accepted = graph.preferences.getBoolean(PREFERENCE_LICENSE_ACCEPTED, false)
            var availableBytes by remember { mutableLongStateOf(0L) }
            LaunchedEffect(state.phase) {
                availableBytes = withContext(Dispatchers.IO) { graph.storage.availableBytes() }
            }

            DeskBoxSetupScreen(
                state = state,
                phase3State = phase3State,
                image = image,
                availableBytes = availableBytes,
                licenseAcceptedInitially = accepted,
                transientMessage = transientMessage,
                onAcceptLicense = {
                    graph.preferences.edit().putBoolean(PREFERENCE_LICENSE_ACCEPTED, true).apply()
                },
                onDirectDownload = { allowMetered -> runCommand {
                    graph.commands.startDirect(allowMetered)
                } },
                onLocalImport = {
                    openImage.launch(arrayOf(
                        "application/octet-stream",
                        "application/x-ms-wim",
                        "*/*",
                    ))
                },
                onPause = { runCommand(graph.commands::pause) },
                onResume = { runCommand(graph.commands::resume) },
                onCancel = { runCommand(graph.commands::cancel) },
                onDiscard = { runCommand(graph.commands::discardTemporaryData) },
                onRunPhase3Test = { runCommand(graph.phase3Commands::runArm64SmokeTest) },
                onOpenDesktop = { runCommand(graph::openDesktop) },
                onOpenWindowsTerms = { openUrl("https://www.microsoft.com/software-download/windows11arm64") },
                onDismissMessage = { transientMessage = null },
            )
        }
    }

    private fun runCommand(command: () -> Unit) {
        try {
            command()
            transientMessage = null
        } catch (error: Exception) {
            transientMessage = error.message ?: error.javaClass.simpleName
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun openUrl(value: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(value)))
        } catch (_: ActivityNotFoundException) {
            transientMessage = "No browser is available to open the Windows license page."
        }
    }

    companion object {
        private const val PREFERENCE_LICENSE_ACCEPTED = "windows_license_accepted"
    }
}
