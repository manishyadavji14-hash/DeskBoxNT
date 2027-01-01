package io.deskboxnt.provisioning

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.deskboxnt.provisioning.model.ProvisioningPhase
import io.deskboxnt.provisioning.model.ProvisioningState
import io.deskboxnt.provisioning.model.SourceKind
import io.deskboxnt.provisioning.state.ProvisioningStateStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StateRecoveryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val stateFile get() = File(context.filesDir, "provisioning-state-v1.json")

    @Before
    @After
    fun clearState() {
        stateFile.delete()
        File(stateFile.path + ".bak").delete()
        File(stateFile.path + ".new").delete()
    }

    @Test
    fun throttlesIntermediateProgressButKeepsCompletion() {
        val store = ProvisioningStateStore(context)
        store.publishProgress("Downloading", 1, 100)
        store.publishProgress("Downloading", 2, 100)
        assertEquals(1L, store.snapshot().progressDone)

        store.publishProgress("Downloading", 100, 100)
        assertEquals(100L, store.snapshot().progressDone)
    }

    @Test
    fun reloadsDurableTransferCheckpoint() {
        ProvisioningStateStore(context).replace(
            ProvisioningState(
                operationId = "test-operation",
                phase = ProvisioningPhase.TRANSFERRING,
                desiredRunning = true,
                sourceKind = SourceKind.DIRECT,
                artifactId = "test-image",
                expectedBytes = 6_439_436_127L,
                expectedSha256 = "72a1aa95966f4b077f97a048dcdbdc09166a9bb0b8a43effd384f3976783c77a",
                durableBytes = 16L * 1024L * 1024L,
                strongEtag = "\"test-etag\"",
            ),
        )

        val restored = ProvisioningStateStore(context).snapshot()
        assertEquals(ProvisioningPhase.TRANSFERRING, restored.phase)
        assertEquals(16L * 1024L * 1024L, restored.durableBytes)
        assertEquals("\"test-etag\"", restored.strongEtag)
        assertEquals(true, restored.desiredRunning)
    }
}
