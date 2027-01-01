package io.deskboxnt.provisioning

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import io.deskboxnt.provisioning.catalog.ImageCatalog
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
import io.deskboxnt.provisioning.model.ProgressUnit
import io.deskboxnt.provisioning.model.ProvisioningException
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import io.deskboxnt.provisioning.model.SourceKind
import io.deskboxnt.provisioning.nativebridge.WimEngine
import io.deskboxnt.provisioning.prepare.ImagePreparer
import io.deskboxnt.provisioning.state.ProvisioningStateStore
import io.deskboxnt.provisioning.storage.ManagedStorage
import io.deskboxnt.provisioning.transfer.OperationControl
import io.deskboxnt.provisioning.transfer.OperationStopped
import io.deskboxnt.provisioning.transfer.RangeDownloader
import io.deskboxnt.provisioning.transfer.SafImporter
import io.deskboxnt.provisioning.verify.Sha256Verifier
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class ProvisioningRunAdmission {
    private val valid = AtomicBoolean(true)

    fun invalidate(): Boolean = valid.getAndSet(false)

    internal fun isValid(): Boolean = valid.get()
}

class ProvisioningCoordinator(
    private val context: Context,
    private val catalog: ImageCatalog,
    private val states: ProvisioningStateStore,
    private val storage: ManagedStorage,
    private val downloader: RangeDownloader,
    private val importer: SafImporter,
    private val verifier: Sha256Verifier,
    private val wim: WimEngine,
    private val preparer: ImagePreparer,
    val control: OperationControl,
) {
    private val transitionLock = Any()
    private val executionLock = ReentrantLock()

    fun configureDirect(
        spec: ArtifactSpec,
        allowMetered: Boolean,
        admission: ProvisioningRunAdmission,
    ): ProvisioningState? = executionLock.withLock {
        synchronized(transitionLock) {
            if (!admission.isValid() || !canConfigure()) return@withLock null
            control.reset()
            val configured = states.replace(
                freshState(spec, SourceKind.DIRECT).copy(allowMetered = allowMetered),
            )
            if (!admission.isValid()) {
                control.timeout()
                return@withLock null
            }
            configured
        }
    }

    fun configureImport(
        spec: ArtifactSpec,
        uri: Uri,
        admission: ProvisioningRunAdmission,
    ): ProvisioningState? = executionLock.withLock {
        synchronized(transitionLock) {
            if (!admission.isValid() || !canConfigure()) return@withLock null
            control.reset()
            val configured = states.replace(
                freshState(spec, SourceKind.LOCAL_IMPORT).copy(sourceUri = uri.toString()),
            )
            if (!admission.isValid()) {
                control.timeout()
                return@withLock null
            }
            configured
        }
    }

    fun requestPause(): Boolean = synchronized(transitionLock) {
        if (states.snapshot().phase !in PAUSABLE_PHASES) return@synchronized false
        control.pause()
        states.updateBestEffort {
            it.copy(
                phase = ProvisioningPhase.PAUSED,
                desiredRunning = false,
                failureCode = null,
                failureDetail = null,
            )
        }
        true
    }

    fun requestCancel(): Boolean = synchronized(transitionLock) {
        if (states.snapshot().phase !in CANCELLABLE_PHASES) return@synchronized false
        control.cancel()
        states.updateBestEffort {
            it.copy(
                phase = ProvisioningPhase.CANCELLING,
                desiredRunning = false,
                failureCode = FailureCode.CANCELLED,
                failureDetail = null,
            )
        }
        true
    }

    fun signalTimeout(admission: ProvisioningRunAdmission): Boolean {
        if (!admission.invalidate()) return false
        val current = states.snapshot()
        if (current.phase == ProvisioningPhase.COMMITTING || current.terminal) return false
        control.timeout()
        return true
    }

    fun requestTimeout(admission: ProvisioningRunAdmission): Boolean = executionLock.withLock {
        synchronized(transitionLock) {
            val current = states.snapshot()
            if (admission.isValid() ||
                control.current() != OperationControl.Request.TIMEOUT ||
                current.phase !in TIMEOUT_PHASES ||
                current.operationId.isBlank()
            ) {
                return@withLock false
            }
            states.update {
                it.copy(
                    phase = ProvisioningPhase.FAILED,
                    desiredRunning = false,
                    failureCode = FailureCode.DATA_SYNC_TIME_LIMIT,
                    failureDetail = "Android ended the data-sync foreground-service allowance. Reopen DeskBoxNT to resume.",
                )
            }
            true
        }
    }

    fun pauseForServiceShutdown(admission: ProvisioningRunAdmission) {
        admission.invalidate()
        if (control.current() != OperationControl.Request.NONE) return
        synchronized(transitionLock) {
            if (states.snapshot().phase in PAUSABLE_PHASES) control.pauseIfNone()
        }
    }

    fun finishCancellation() = executionLock.withLock {
        finishCancellationExclusive()
    }

    private fun finishCancellationExclusive() {
        val stagingGeneration = synchronized(transitionLock) {
            val phase = states.snapshot().phase
            check(phase == ProvisioningPhase.CANCELLING || phase == ProvisioningPhase.CANCELLED) {
                "Cancellation cleanup was requested from $phase."
            }
            states.snapshot().stagingGeneration
        }
        storage.discardStaging(stagingGeneration)
        storage.discardPartial()
        storage.discardVerified()
        releaseSourceGrant()
        synchronized(transitionLock) {
            states.update {
                it.copy(
                    phase = ProvisioningPhase.CANCELLED,
                    desiredRunning = false,
                    durableBytes = 0,
                    wimVerified = false,
                    strongEtag = null,
                    lastModified = null,
                    sourceUri = null,
                    stagingGeneration = null,
                    failureCode = FailureCode.CANCELLED,
                    failureDetail = null,
                )
            }
        }
    }

    fun requestResume(): Boolean = synchronized(transitionLock) {
        val phase = states.snapshot().phase
        if (phase !in RESUMABLE_PHASES) return@synchronized false
        control.reset()
        states.update {
            it.copy(
                phase = ProvisioningPhase.CONFIGURED,
                desiredRunning = true,
                failureCode = null,
                failureDetail = null,
            )
        }
        true
    }

    fun run(
        resumeBeforeRun: Boolean,
        admission: ProvisioningRunAdmission,
        allowTimeoutResume: Boolean,
    ) = executionLock.withLock {
        val admitted = synchronized(transitionLock) {
            if (!admission.isValid() ||
                (control.current() == OperationControl.Request.TIMEOUT && !allowTimeoutResume)
            ) {
                false
            } else {
                if (resumeBeforeRun) requestResume()
                true
            }
        }
        if (!admitted) return@withLock
        runExclusive()
    }

    private fun runExclusive() {
        val initial = states.snapshot()
        if (initial.phase == ProvisioningPhase.COMPLETE || initial.artifactId.isBlank()) return
        try {
            control.throwIfStopped()
            val recoveryGeneration = initial.stagingGeneration
            if (!recoveryGeneration.isNullOrBlank()) {
                if (initial.phase == ProvisioningPhase.COMMITTING) {
                    if (storage.generation(recoveryGeneration).isDirectory) {
                        complete(recoveryGeneration)
                        return
                    }
                    if (storage.isPreparedStaging(recoveryGeneration)) {
                        storage.commitGeneration(recoveryGeneration)
                        complete(recoveryGeneration)
                        return
                    }
                }
                if (storage.stagingExists(recoveryGeneration)) {
                    storage.discardStaging(recoveryGeneration)
                }
            }
            synchronized(transitionLock) {
                control.throwIfStopped()
                states.update {
                    it.copy(desiredRunning = true, failureCode = null, failureDetail = null)
                }
            }
            val spec = catalog.byId(states.snapshot().artifactId)
            storage.requireCapacity(spec.exactBytes, spec.expectedExtractedBytes)

            val candidate = obtainImage(spec)
            verifyImage(spec, candidate)
            val verified = if (candidate == storage.verifiedImage) {
                candidate
            } else {
                storage.promoteVerifiedImage()
                states.update {
                    it.copy(
                        phase = ProvisioningPhase.VERIFIED,
                        durableBytes = spec.exactBytes,
                        progressDone = spec.exactBytes,
                        progressTotal = spec.exactBytes,
                    )
                }
                storage.verifiedImage
            }

            if (!states.snapshot().wimVerified) {
                states.update {
                    it.copy(
                        phase = ProvisioningPhase.VERIFYING,
                        progressLabel = "Verifying WIM resources",
                        progressDone = 0,
                        progressTotal = 0,
                    )
                }
                wim.verify(verified, control) { label, done, total, unit ->
                    states.publishProgress(label, done, total, unit)
                }
                states.update { it.copy(wimVerified = true) }
            }
            releaseSourceGrant()

            val generation = states.snapshot().stagingGeneration
                ?: states.snapshot().operationId.ifBlank { UUID.randomUUID().toString() }

            states.update {
                it.copy(
                    phase = ProvisioningPhase.INSPECTING,
                    progressLabel = "Inspecting Windows image",
                    progressDone = 0,
                    progressTotal = 0,
                    stagingGeneration = generation,
                )
            }
            control.throwIfStopped()
            val images = wim.inspect(verified)
            val selected = wim.selectProfessional(images, spec)
            storage.requireExtractionCapacity(selected.totalBytes)
            states.update {
                it.copy(
                    selectedImageIndex = selected.index,
                    selectedImageName = selected.name.ifBlank { "Windows Professional" },
                )
            }

            val staging = storage.prepareCleanStaging(generation)
            states.update {
                it.copy(
                    phase = ProvisioningPhase.EXTRACTING,
                    progressLabel = "Extracting Windows files",
                    progressDone = 0,
                    progressTotal = 0,
                )
            }
            wim.extract(verified, selected.index, staging, control) { label, done, total, unit ->
                states.publishProgress(label, done, total, unit)
            }

            states.update {
                it.copy(
                    phase = ProvisioningPhase.PREPARING,
                    progressLabel = "Preparing the Windows root",
                    progressDone = 0,
                    progressTotal = 0,
                )
            }
            control.throwIfStopped()
            preparer.prepare(staging, spec, selected, spec.sha256, wim.version)
            // Every extracted file must be on disk before the state can call the generation complete.
            wim.syncFileSystem(staging)

            synchronized(transitionLock) {
                control.throwIfStopped()
                states.update {
                    it.copy(
                        phase = ProvisioningPhase.COMMITTING,
                        progressLabel = "Activating prepared image",
                    )
                }
            }
            storage.commitGeneration(generation)
            complete(generation)
        } catch (stopped: OperationStopped) {
            val request = synchronized(transitionLock) {
                control.current().takeUnless { it == OperationControl.Request.NONE } ?: stopped.request
            }
            when (request) {
                OperationControl.Request.PAUSE -> synchronized(transitionLock) {
                    if (control.current() == OperationControl.Request.PAUSE) {
                        states.update {
                            it.copy(
                                phase = ProvisioningPhase.PAUSED,
                                desiredRunning = false,
                                failureCode = null,
                                failureDetail = null,
                            )
                        }
                    }
                }
                OperationControl.Request.CANCEL -> finishCancellationExclusive()
                OperationControl.Request.TIMEOUT -> synchronized(transitionLock) {
                    if (states.snapshot().phase != ProvisioningPhase.COMMITTING) {
                        states.update {
                            it.copy(
                                phase = ProvisioningPhase.FAILED,
                                desiredRunning = false,
                                failureCode = FailureCode.DATA_SYNC_TIME_LIMIT,
                                failureDetail = "Android ended the data-sync foreground-service allowance. Reopen DeskBoxNT to resume.",
                            )
                        }
                    }
                }
                OperationControl.Request.NONE -> fail(
                    initial.operationId,
                    FailureCode.INTERNAL,
                    "Provisioning stopped without a pause, cancel or timeout request.",
                )
            }
        } catch (error: ProvisioningException) {
            fail(initial.operationId, error.code, error.message ?: error.code)
        } catch (error: Exception) {
            fail(initial.operationId, FailureCode.INTERNAL, error.message ?: error.javaClass.simpleName)
        }
    }

    fun discardTemporaryData() = executionLock.withLock {
        discardTemporaryDataExclusive()
    }

    private fun discardTemporaryDataExclusive() {
        val snapshot = synchronized(transitionLock) {
            val current = states.snapshot()
            check(current.phase != ProvisioningPhase.COMMITTING) {
                "Cannot discard while a prepared generation is being activated."
            }
            control.cancel()
            current
        }
        storage.discardStaging(snapshot.stagingGeneration)
        storage.discardPartial()
        storage.discardVerified()
        releaseSourceGrant()
        if (snapshot.phase == ProvisioningPhase.COMPLETE) {
            states.update {
                it.copy(
                    durableBytes = 0,
                    sourceUri = null,
                    progressLabel = "Windows image prepared; source ESD removed",
                    progressUnit = ProgressUnit.ITEMS,
                    progressDone = 1,
                    progressTotal = 1,
                )
            }
        } else {
            states.replace(ProvisioningState(activeGeneration = snapshot.activeGeneration))
        }
    }

    private fun obtainImage(spec: ArtifactSpec): File {
        if (storage.verifiedImage.isFile && storage.verifiedImage.length() == spec.exactBytes) {
            return storage.verifiedImage
        }
        val snapshot = states.snapshot()
        states.update {
            it.copy(
                phase = ProvisioningPhase.TRANSFERRING,
                progressLabel = if (snapshot.sourceKind == SourceKind.LOCAL_IMPORT) {
                    "Importing Windows image"
                } else {
                    "Downloading Windows image"
                },
                progressDone = snapshot.durableBytes,
                progressTotal = spec.exactBytes,
            )
        }

        when (snapshot.sourceKind) {
            SourceKind.DIRECT -> {
                if (!snapshot.allowMetered && isMetered()) {
                    throw ProvisioningException(
                        FailureCode.METERED_NETWORK,
                        "The active network is metered. Allow mobile data explicitly or connect to Wi-Fi.",
                    )
                }
                downloader.download(
                    spec = spec,
                    destination = storage.partialImage,
                    resume = RangeDownloader.ResumeState(
                        snapshot.durableBytes,
                        snapshot.strongEtag,
                        snapshot.lastModified,
                    ),
                    control = control,
                    onValidators = { validators ->
                        states.update {
                            it.copy(
                                strongEtag = validators.strongEtag ?: it.strongEtag,
                                lastModified = validators.lastModified ?: it.lastModified,
                            )
                        }
                    },
                    onCheckpoint = { durable ->
                        states.update {
                            it.copy(
                                durableBytes = durable,
                                progressDone = durable,
                                progressTotal = spec.exactBytes,
                            )
                        }
                    },
                    onProgress = { done, total ->
                        states.publishProgress("Downloading Windows image", done, total)
                    },
                    isNetworkAllowed = { snapshot.allowMetered || !isMetered() },
                )
            }
            SourceKind.LOCAL_IMPORT -> {
                val uri = snapshot.sourceUri?.let(Uri::parse)
                    ?: throw ProvisioningException(FailureCode.SAF_GRANT_LOST, "No imported image is selected.")
                importer.import(
                    uri = uri,
                    expectedBytes = spec.exactBytes,
                    destination = storage.partialImage,
                    durableBytes = snapshot.durableBytes,
                    control = control,
                    onCheckpoint = { durable ->
                        states.update {
                            it.copy(
                                durableBytes = durable,
                                progressDone = durable,
                                progressTotal = spec.exactBytes,
                            )
                        }
                    },
                    onProgress = { done, total ->
                        states.publishProgress("Importing Windows image", done, total)
                    },
                )
            }
            null -> throw ProvisioningException(FailureCode.INTERNAL, "No image source is configured.")
        }
        return storage.partialImage
    }

    private fun verifyImage(spec: ArtifactSpec, candidate: File) {
        states.update {
            it.copy(
                phase = ProvisioningPhase.VERIFYING,
                progressLabel = "Verifying SHA-256",
                progressDone = 0,
                progressTotal = spec.exactBytes,
            )
        }
        try {
            verifier.verify(candidate, spec.exactBytes, spec.sha256, control) { done, total ->
                states.publishProgress("Verifying SHA-256", done, total)
            }
        } catch (error: ProvisioningException) {
            if (error.code == FailureCode.SHA256_MISMATCH) {
                // The bytes are wrong, not incomplete: retrying must download or import them again, not re-hash them.
                if (candidate == storage.verifiedImage) storage.discardVerified() else storage.discardPartial()
                states.updateBestEffort {
                    it.copy(durableBytes = 0, strongEtag = null, lastModified = null, wimVerified = false)
                }
            }
            throw error
        }
    }

    private fun releaseSourceGrant() {
        val uriValue = states.snapshot().sourceUri ?: return
        try {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(uriValue),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // A provider may already have revoked the grant; the private verified copy is authoritative now.
        }
        states.update { it.copy(sourceUri = null) }
    }

    private fun complete(generation: String) {
        states.update {
            it.copy(
                phase = ProvisioningPhase.COMPLETE,
                desiredRunning = false,
                activeGeneration = generation,
                stagingGeneration = null,
                progressLabel = "Windows image prepared for the Phase 3 engine",
                progressUnit = ProgressUnit.ITEMS,
                progressDone = 1,
                progressTotal = 1,
                failureCode = null,
                failureDetail = null,
            )
        }
        runCatching { storage.pruneGenerations(generation) }
    }

    private fun fail(operationId: String, code: String, detail: String) =
        synchronized(transitionLock) {
            val current = states.snapshot()
            if (current.operationId != operationId) return@synchronized
            val timedOut = control.current() == OperationControl.Request.TIMEOUT &&
                current.failureCode == FailureCode.DATA_SYNC_TIME_LIMIT
            val failed: (ProvisioningState) -> ProvisioningState = {
                it.copy(
                    phase = ProvisioningPhase.FAILED,
                    desiredRunning = false,
                    failureCode = if (timedOut) FailureCode.DATA_SYNC_TIME_LIMIT else code,
                    failureDetail = if (timedOut) {
                        "Android ended the data-sync foreground-service allowance. Reopen DeskBoxNT to resume."
                    } else {
                        detail.take(400)
                    },
                )
            }
            if (!states.updateBestEffort(failed) && current.phase != ProvisioningPhase.COMMITTING) {
                // Usually a full disk: the partial extraction is disposable and frees the space the record needs.
                runCatching { storage.discardStaging(current.stagingGeneration) }
                states.updateBestEffort { failed(it).copy(stagingGeneration = null) }
            }
        }

    /** The worker threw past every handler, as with an OutOfMemoryError: record it instead of crashing the app. */
    fun recordWorkerCrash(error: Throwable) {
        val operation = states.snapshot().operationId
        fail(operation, FailureCode.INTERNAL, "Setup stopped unexpectedly: ${error.javaClass.simpleName}")
    }

    private fun canConfigure(): Boolean {
        val phase = states.snapshot().phase
        return phase == ProvisioningPhase.IDLE || phase == ProvisioningPhase.CANCELLED
    }

    private fun freshState(spec: ArtifactSpec, source: SourceKind): ProvisioningState = ProvisioningState(
        operationId = UUID.randomUUID().toString(),
        phase = ProvisioningPhase.CONFIGURED,
        desiredRunning = true,
        sourceKind = source,
        artifactId = spec.id,
        expectedBytes = spec.exactBytes,
        expectedSha256 = spec.sha256,
        progressTotal = spec.exactBytes,
    )

    private fun isMetered(): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return manager?.isActiveNetworkMetered ?: true
    }

    companion object {
        private val PAUSABLE_PHASES = setOf(
            ProvisioningPhase.CONFIGURED,
            ProvisioningPhase.TRANSFERRING,
            ProvisioningPhase.VERIFYING,
            ProvisioningPhase.VERIFIED,
            ProvisioningPhase.INSPECTING,
            ProvisioningPhase.EXTRACTING,
            ProvisioningPhase.PREPARING,
        )
        private val CANCELLABLE_PHASES = PAUSABLE_PHASES + setOf(
            ProvisioningPhase.PAUSED,
            ProvisioningPhase.FAILED,
        )
        private val TIMEOUT_PHASES = CANCELLABLE_PHASES
        private val RESUMABLE_PHASES = CANCELLABLE_PHASES
    }
}
