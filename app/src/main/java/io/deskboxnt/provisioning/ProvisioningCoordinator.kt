package io.deskboxnt.provisioning

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import io.deskboxnt.provisioning.catalog.ImageCatalog
import io.deskboxnt.provisioning.model.ArtifactSpec
import io.deskboxnt.provisioning.model.FailureCode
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

    fun configureDirect(spec: ArtifactSpec, allowMetered: Boolean): ProvisioningState {
        requireCanConfigure()
        control.reset()
        return states.replace(freshState(spec, SourceKind.DIRECT).copy(allowMetered = allowMetered))
    }

    fun configureImport(spec: ArtifactSpec, uri: Uri): ProvisioningState {
        requireCanConfigure()
        control.reset()
        return states.replace(freshState(spec, SourceKind.LOCAL_IMPORT).copy(sourceUri = uri.toString()))
    }

    fun requestPause() = synchronized(transitionLock) {
        if (states.snapshot().phase == ProvisioningPhase.COMMITTING) return@synchronized
        control.pause()
        states.update {
            it.copy(
                phase = ProvisioningPhase.PAUSED,
                desiredRunning = false,
                failureCode = null,
                failureDetail = null,
            )
        }
    }

    fun requestCancel() = synchronized(transitionLock) {
        if (states.snapshot().phase == ProvisioningPhase.COMMITTING) return@synchronized
        control.cancel()
        states.update {
            it.copy(
                phase = ProvisioningPhase.CANCELLING,
                desiredRunning = false,
                failureCode = FailureCode.CANCELLED,
                failureDetail = null,
            )
        }
    }

    fun requestTimeout() = synchronized(transitionLock) {
        if (states.snapshot().phase == ProvisioningPhase.COMMITTING) return@synchronized
        control.timeout()
        states.update {
            it.copy(
                phase = ProvisioningPhase.FAILED,
                desiredRunning = false,
                failureCode = FailureCode.DATA_SYNC_TIME_LIMIT,
                failureDetail = "Android ended the data-sync foreground-service allowance. Reopen DeskBoxNT to resume.",
            )
        }
    }

    fun finishCancellation() {
        storage.discardStaging(states.snapshot().stagingGeneration)
        storage.discardPartial()
        storage.discardVerified()
        releaseSourceGrant()
        states.update {
            it.copy(
                phase = ProvisioningPhase.CANCELLED,
                desiredRunning = false,
                durableBytes = 0,
                wimVerified = false,
                strongEtag = null,
                lastModified = null,
                sourceUri = null,
                failureCode = FailureCode.CANCELLED,
                failureDetail = null,
            )
        }
    }

    fun requestResume() {
        control.reset()
        states.update {
            it.copy(
                phase = if (it.phase == ProvisioningPhase.COMPLETE) it.phase else ProvisioningPhase.CONFIGURED,
                desiredRunning = it.phase != ProvisioningPhase.COMPLETE,
                failureCode = null,
                failureDetail = null,
            )
        }
    }

    fun run() {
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
            states.update { it.copy(desiredRunning = true, failureCode = null, failureDetail = null) }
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
                wim.verify(verified, control) { label, done, total ->
                    states.publishProgress(label, done, total)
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
            wim.extract(verified, selected.index, staging, control) { label, done, total ->
                states.publishProgress(label, done, total)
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
            when (stopped.request) {
                OperationControl.Request.PAUSE -> states.update {
                    it.copy(
                        phase = ProvisioningPhase.PAUSED,
                        desiredRunning = false,
                        failureCode = null,
                        failureDetail = null,
                    )
                }
                OperationControl.Request.CANCEL -> finishCancellation()
                OperationControl.Request.TIMEOUT -> {
                    storage.discardStaging(states.snapshot().stagingGeneration)
                    states.update {
                        it.copy(
                            phase = ProvisioningPhase.FAILED,
                            desiredRunning = false,
                            failureCode = FailureCode.DATA_SYNC_TIME_LIMIT,
                            failureDetail = "Android ended the data-sync foreground-service allowance. Reopen DeskBoxNT to resume.",
                        )
                    }
                }
                OperationControl.Request.NONE -> Unit
            }
        } catch (error: ProvisioningException) {
            fail(error.code, error.message ?: error.code)
        } catch (error: Throwable) {
            fail(FailureCode.INTERNAL, error.message ?: error.javaClass.simpleName)
        }
    }

    fun discardTemporaryData() {
        control.cancel()
        val snapshot = states.snapshot()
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
        verifier.verify(candidate, spec.exactBytes, spec.sha256, control) { done, total ->
            states.publishProgress("Verifying SHA-256", done, total)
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
                progressLabel = "Windows image prepared for the Phase 3 engine",
                progressDone = 1,
                progressTotal = 1,
                failureCode = null,
                failureDetail = null,
            )
        }
    }

    private fun fail(code: String, detail: String) {
        states.update {
            it.copy(
                phase = ProvisioningPhase.FAILED,
                desiredRunning = false,
                failureCode = code,
                failureDetail = detail.take(400),
            )
        }
    }

    private fun requireCanConfigure() {
        val phase = states.snapshot().phase
        check(phase == ProvisioningPhase.IDLE || phase == ProvisioningPhase.CANCELLED) {
            "The previous provisioning operation has not stopped."
        }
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
}
