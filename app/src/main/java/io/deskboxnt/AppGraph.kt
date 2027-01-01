package io.deskboxnt

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import io.deskboxnt.desktop.DesktopActivity
import io.deskboxnt.desktop.DesktopSession
import io.deskboxnt.phase3.Phase3StateStore
import io.deskboxnt.phase3.Phase3TestService
import io.deskboxnt.provisioning.ProvisioningCoordinator
import io.deskboxnt.provisioning.catalog.ImageCatalog
import io.deskboxnt.provisioning.nativebridge.JniWimEngine
import io.deskboxnt.provisioning.prepare.ImagePreparer
import io.deskboxnt.provisioning.service.ProvisioningService
import io.deskboxnt.provisioning.state.ProvisioningStateStore
import io.deskboxnt.provisioning.storage.ManagedStorage
import io.deskboxnt.provisioning.transfer.OperationControl
import io.deskboxnt.provisioning.transfer.RangeDownloader
import io.deskboxnt.provisioning.transfer.SafImporter
import io.deskboxnt.provisioning.verify.Sha256Verifier

class AppGraph(private val context: Context) {
    val catalog: ImageCatalog = ImageCatalog.load(context)
    val states = ProvisioningStateStore(context)
    val storage = ManagedStorage(context)
    val control = OperationControl()
    val coordinator = ProvisioningCoordinator(
        context = context,
        catalog = catalog,
        states = states,
        storage = storage,
        downloader = RangeDownloader(),
        importer = SafImporter(context.contentResolver),
        verifier = Sha256Verifier(),
        wim = JniWimEngine(),
        preparer = ImagePreparer(),
        control = control,
    )
    val phase3 = Phase3StateStore(context)
    val commands = ProvisioningCommands(context, this)
    val phase3Commands = Phase3Commands(context)
    val desktop = DesktopSession(context) {
        states.snapshot().takeIf { it.phase == io.deskboxnt.provisioning.model.ProvisioningPhase.COMPLETE }
            ?.activeGeneration
            ?.let(storage::generation)
            ?.takeIf { it.isDirectory }
    }

    fun openDesktop() {
        context.startActivity(
            Intent(context, DesktopActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    val preferences = context.getSharedPreferences("deskbox-ui", Context.MODE_PRIVATE)
}

class Phase3Commands(private val context: Context) {
    fun runArm64SmokeTest() {
        ContextCompat.startForegroundService(
            context,
            Intent(context, Phase3TestService::class.java).setAction(Phase3TestService.ACTION_RUN),
        )
    }
}

class ProvisioningCommands(
    private val context: Context,
    private val graph: AppGraph,
) {
    fun startDirect(allowMetered: Boolean) {
        send(
            Intent(context, ProvisioningService::class.java)
                .setAction(ProvisioningService.ACTION_CONFIGURE_DIRECT)
                .putExtra(ProvisioningService.EXTRA_ALLOW_METERED, allowMetered),
        )
    }

    fun startImport(uri: Uri) {
        send(
            Intent(context, ProvisioningService::class.java)
                .setAction(ProvisioningService.ACTION_CONFIGURE_IMPORT)
                .setData(uri)
                .apply {
                    clipData = ClipData.newRawUri("Windows ESD", uri)
                    addFlags(
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                    )
                }
                .putExtra(ProvisioningService.EXTRA_SOURCE_URI, uri.toString()),
        )
    }

    fun pause() = send(ProvisioningService.ACTION_PAUSE)

    fun resume() = send(ProvisioningService.ACTION_RESUME)

    fun cancel() = send(ProvisioningService.ACTION_CANCEL)

    fun reconcileOnVisibleLaunch() {
        val snapshot = graph.states.snapshot()
        when {
            snapshot.phase == io.deskboxnt.provisioning.model.ProvisioningPhase.CANCELLING ->
                send(ProvisioningService.ACTION_CANCEL)
            snapshot.desiredRunning -> send(ProvisioningService.ACTION_START)
        }
    }

    fun discardTemporaryData() = send(ProvisioningService.ACTION_DISCARD)

    private fun send(action: String) {
        send(Intent(context, ProvisioningService::class.java).setAction(action))
    }

    private fun send(intent: Intent) {
        ContextCompat.startForegroundService(context, intent)
    }
}
