package io.deskboxnt

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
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
        graph.coordinator.configureDirect(graph.catalog.defaultImage(), allowMetered)
        send(ProvisioningService.ACTION_START)
    }

    fun startImport(uri: Uri) {
        graph.coordinator.configureImport(graph.catalog.defaultImage(), uri)
        send(ProvisioningService.ACTION_START)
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
        val intent = Intent(context, ProvisioningService::class.java).setAction(action)
        ContextCompat.startForegroundService(context, intent)
    }
}
