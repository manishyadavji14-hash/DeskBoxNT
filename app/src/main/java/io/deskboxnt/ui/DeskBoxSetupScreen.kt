package io.deskboxnt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.deskboxnt.phase3.Phase3Status
import io.deskboxnt.phase3.Phase3TestState
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.ProgressUnit
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import io.deskboxnt.provisioning.storage.ManagedStorage
import java.util.Locale

private val Navy = Color(0xFF071827)
private val Panel = Color(0xFF102A43)
private val PanelLight = Color(0xFF173B5E)
private val Cyan = Color(0xFF25D9FF)
private val Blue = Color(0xFF2477FF)
private val Magenta = Color(0xFFFF4EC7)
private val White = Color(0xFFF4FBFF)
private val Muted = Color(0xFFA9BDD0)
private val Error = Color(0xFFFF8A80)
private val Success = Color(0xFF75E6A4)

@Composable
fun DeskBoxSetupScreen(
    state: ProvisioningState,
    phase3State: Phase3TestState,
    image: ArtifactSpec,
    availableBytes: Long,
    licenseAcceptedInitially: Boolean,
    transientMessage: String?,
    onAcceptLicense: () -> Unit,
    onDirectDownload: (Boolean) -> Unit,
    onLocalImport: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onDiscard: () -> Unit,
    onRunPhase3Test: () -> Unit,
    onOpenDesktop: () -> Unit,
    onOpenWindowsTerms: () -> Unit,
    onDismissMessage: () -> Unit,
) {
    var licenseAccepted by remember(licenseAcceptedInitially) { mutableStateOf(licenseAcceptedInitially) }
    var allowMetered by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Navy)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Header()

            if (!licenseAccepted) {
                LicensePanel(
                    onOpenTerms = onOpenWindowsTerms,
                    onAccept = {
                        licenseAccepted = true
                        onAcceptLicense()
                    },
                )
            } else {
                StoragePanel(availableBytes, image)
                ImagePanel(image)
                StatePanel(state)

                when (state.phase) {
                    ProvisioningPhase.IDLE,
                    ProvisioningPhase.CANCELLED -> SourceActions(
                        allowMetered = allowMetered,
                        onAllowMeteredChange = { allowMetered = it },
                        onDirect = { onDirectDownload(allowMetered) },
                        onImport = onLocalImport,
                    )
                    ProvisioningPhase.CONFIGURED,
                    ProvisioningPhase.TRANSFERRING,
                    ProvisioningPhase.VERIFYING,
                    ProvisioningPhase.VERIFIED,
                    ProvisioningPhase.INSPECTING,
                    ProvisioningPhase.EXTRACTING,
                    ProvisioningPhase.PREPARING -> ActiveActions(onPause, onCancel)
                    ProvisioningPhase.COMMITTING -> CommittingPanel()
                    ProvisioningPhase.CANCELLING -> CancellingPanel()
                    ProvisioningPhase.PAUSED -> PausedActions(onResume, onCancel)
                    ProvisioningPhase.FAILED -> FailureActions(onResume, onDiscard)
                    ProvisioningPhase.COMPLETE -> CompletionPanel(
                        phase3State = phase3State,
                        onRunPhase3Test = onRunPhase3Test,
                        onOpenDesktop = onOpenDesktop,
                        onDiscard = onDiscard,
                    )
                }
            }

            SecurityBoundary()
            Spacer(Modifier.height(20.dp))
        }

        if (transientMessage != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(14.dp)
                    .fillMaxWidth()
                    .background(Color(0xEE7A1F2B), RoundedCornerShape(10.dp))
                    .clickable(onClick = onDismissMessage)
                    .padding(14.dp),
            ) {
                Label(transientMessage, color = White, size = 14)
            }
        }
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .background(PanelLight, RoundedCornerShape(14.dp))
                .border(2.dp, Cyan, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Label("NT", color = Magenta, size = 20, weight = FontWeight.Bold)
        }
        Column(Modifier.padding(start = 14.dp)) {
            Label("DeskBoxNT", color = White, size = 28, weight = FontWeight.Bold)
            Label("Real Windows user space on Android", color = Cyan, size = 13)
        }
    }
}

@Composable
private fun LicensePanel(onOpenTerms: () -> Unit, onAccept: () -> Unit) {
    PanelCard {
        SectionTitle("Before downloading Windows")
        Label(
            "DeskBoxNT is open source, but Windows is Microsoft software. You must have a valid Windows license. " +
                "DeskBoxNT does not bypass activation, licensing, DRM or anti-cheat.",
        )
        Label(
            "Review Microsoft's Windows 11 ARM64 download and license information",
            color = Cyan,
            modifier = Modifier.clickable(onClick = onOpenTerms),
        )
        DeskButton("I understand and want to continue", onClick = onAccept)
    }
}

@Composable
private fun StoragePanel(availableBytes: Long, image: ArtifactSpec) {
    val required = ManagedStorage.requiredAvailableBytes(
        imageBytes = image.exactBytes,
        extractedBytes = image.expectedExtractedBytes,
        existingImageBytes = 0,
    )
    PanelCard {
        SectionTitle("Storage")
        Label("Available to DeskBoxNT: ${formatBytes(availableBytes)}")
        Label(
            "This image needs about ${formatBytes(required)} free: the ${formatBytes(image.exactBytes)} source, ${formatBytes(image.expectedExtractedBytes)} of Windows files and a safety margin.",
            color = Muted,
        )
    }
}

@Composable
private fun ImagePanel(image: ArtifactSpec) {
    PanelCard {
        SectionTitle("Trusted image")
        Label(image.displayName, color = White, weight = FontWeight.Bold)
        Label("Microsoft ESD · ${formatBytes(image.exactBytes)} · ${image.language}", color = Muted)
        Label("SHA-256", color = Cyan, size = 12)
        Label(image.sha256.chunked(16).joinToString("\n"), color = Muted, size = 12)
        if (image.cleartextTransportProtectedByPinnedHash) {
            Label(
                "Microsoft currently serves this catalogued ESD over HTTP. DeskBoxNT accepts it only after the exact size and pinned SHA-256 match.",
                color = Color(0xFFFFD180),
                size = 13,
            )
        }
    }
}

@Composable
private fun StatePanel(state: ProvisioningState) {
    PanelCard {
        SectionTitle("Setup status")
        val color = when (state.phase) {
            ProvisioningPhase.COMPLETE -> Success
            ProvisioningPhase.FAILED -> Error
            else -> Cyan
        }
        Label(state.phase.name.replace('_', ' '), color = color, weight = FontWeight.Bold)
        if (state.progressLabel.isNotBlank()) Label(state.progressLabel, color = White)
        if (state.progressTotal > 0) {
            ProgressBar(state.fraction)
            Label(
                "${formatProgress(state.progressDone, state.progressUnit)} of " +
                    "${formatProgress(state.progressTotal, state.progressUnit)}  " +
                    "(${String.format(Locale.US, "%.1f", state.fraction * 100)}%)",
                color = Muted,
                size = 13,
            )
        }
        if (state.selectedImageName.isNotBlank()) {
            Label("Selected image: ${state.selectedImageName}", color = Muted, size = 13)
        }
        if (state.failureCode != null) {
            Label(state.failureCode, color = Error, weight = FontWeight.Bold)
            state.failureDetail?.let { Label(it, color = Error, size = 13) }
        }
    }
}

@Composable
private fun SourceActions(
    allowMetered: Boolean,
    onAllowMeteredChange: (Boolean) -> Unit,
    onDirect: () -> Unit,
    onImport: () -> Unit,
) {
    PanelCard {
        SectionTitle("Choose the Windows image source")
        DeskButton("Download from Microsoft", onClick = onDirect)
        DeskButton("Import a local .esd file", secondary = true, onClick = onImport)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Checkbox) { onAllowMeteredChange(!allowMetered) }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .background(if (allowMetered) Cyan else Panel, RoundedCornerShape(5.dp))
                    .border(1.dp, Cyan, RoundedCornerShape(5.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (allowMetered) Label("✓", color = Navy, weight = FontWeight.Bold)
            }
            Label("Allow mobile or metered data", modifier = Modifier.padding(start = 10.dp))
        }
        Label("Wi-Fi is recommended. The exact download is over 6 GB.", color = Muted, size = 13)
    }
}

@Composable
private fun CommittingPanel() {
    PanelCard {
        Label("Activating the complete generation. This short atomic step cannot be paused or cancelled.", color = Muted)
    }
}

@Composable
private fun CancellingPanel() {
    PanelCard {
        Label("Stopping safely and removing the incomplete staging generation…", color = Muted)
    }
}

@Composable
private fun ActiveActions(onPause: () -> Unit, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeskButton("Pause", modifier = Modifier.weight(1f), onClick = onPause)
        DeskButton("Cancel", modifier = Modifier.weight(1f), secondary = true, onClick = onCancel)
    }
}

@Composable
private fun PausedActions(onResume: () -> Unit, onCancel: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeskButton("Resume", modifier = Modifier.weight(1f), onClick = onResume)
        DeskButton("Cancel", modifier = Modifier.weight(1f), secondary = true, onClick = onCancel)
    }
}

@Composable
private fun FailureActions(onResume: () -> Unit, onDiscard: () -> Unit) {
    PanelCard {
        Label("The operation stopped safely. Resume from the last durable download checkpoint, or discard temporary data.", color = Muted)
        DeskButton("Retry or resume", onClick = onResume)
        DeskButton("Discard temporary data", secondary = true, onClick = onDiscard)
    }
}

@Composable
private fun CompletionPanel(
    phase3State: Phase3TestState,
    onRunPhase3Test: () -> Unit,
    onOpenDesktop: () -> Unit,
    onDiscard: () -> Unit,
) {
    PanelCard {
        SectionTitle("Windows is ready")
        Label(
            "The genuine Windows files are prepared and the user-mode NT kernel passed its checks.",
            color = Success,
        )
        DeskButton("Open Windows desktop", onClick = onOpenDesktop)
        Label(
            "Preview: Start, the taskbar and Windows programs run on the real NT kernel. Graphics are drawn by the CPU until the GPU broker lands, and there is no sound yet.",
            color = Muted,
            size = 13,
        )
        if (phase3State.status != Phase3Status.RUNNING &&
            phase3State.status != Phase3Status.STOPPING
        ) {
            DeskButton("Run real Windows ARM64 console test", secondary = true, onClick = onRunPhase3Test)
        }
        if (phase3State.status != Phase3Status.IDLE) {
            val statusColor = if (phase3State.status == Phase3Status.PASSED) Success else if (
                phase3State.status == Phase3Status.RUNNING || phase3State.status == Phase3Status.STOPPING
            ) Cyan else Error
            Label(phase3State.status.name.replace('_', ' '), color = statusColor, weight = FontWeight.Bold)
            if (phase3State.message.isNotBlank()) Label(phase3State.message, color = statusColor, size = 13)
            if (phase3State.output.isNotBlank()) {
                Label(phase3State.output.takeLast(4000), color = Muted, size = 12)
            }
            phase3State.exitCode?.let {
                Label("Exit code $it · ${phase3State.durationMillis} ms", color = Muted, size = 12)
            }
        }
        Label(
            "The source ESD remains stored for recovery. You can remove it after the native test passes; the prepared Windows generation remains.",
            color = Muted,
            size = 13,
        )
        DeskButton("Remove source and temporary files", secondary = true, onClick = onDiscard)
    }
}

@Composable
private fun SecurityBoundary() {
    PanelCard {
        SectionTitle("Security boundary")
        Label(
            "The Phase 3 Windows process runs with DeskBoxNT's Android permissions. Only the bundled smoke test is launchable in this milestone. Future arbitrary-program support must keep shared folders opt-in.",
            color = Muted,
            size = 13,
        )
    }
}

@Composable
private fun PanelCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel, RoundedCornerShape(14.dp))
            .border(1.dp, Color(0xFF204D73), RoundedCornerShape(14.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
private fun SectionTitle(value: String) {
    Label(value, color = Cyan, size = 18, weight = FontWeight.Bold)
}

@Composable
private fun DeskButton(
    text: String,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(if (secondary) PanelLight else Blue, RoundedCornerShape(10.dp))
            .border(1.dp, if (secondary) Cyan else Blue, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, color = White, weight = FontWeight.Bold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ProgressBar(fraction: Float) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(10.dp)
            .background(Color(0xFF07121D), RoundedCornerShape(5.dp)),
    ) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(10.dp)
                .background(Cyan, RoundedCornerShape(5.dp)),
        )
    }
}

@Composable
private fun Label(
    value: String,
    modifier: Modifier = Modifier,
    color: Color = White,
    size: Int = 15,
    weight: FontWeight = FontWeight.Normal,
    textAlign: TextAlign = TextAlign.Start,
) {
    BasicText(
        text = value,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            fontWeight = weight,
            lineHeight = (size + 5).sp,
            textAlign = textAlign,
        ),
    )
}

private fun formatProgress(value: Long, unit: ProgressUnit): String = when (unit) {
    ProgressUnit.BYTES -> formatBytes(value)
    ProgressUnit.FILES -> "$value files"
    ProgressUnit.ITEMS -> value.toString()
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble()
    var index = -1
    while (value >= 1024 && index < units.lastIndex) {
        value /= 1024
        index++
    }
    return String.format(Locale.US, "%.2f %s", value, units[index])
}
