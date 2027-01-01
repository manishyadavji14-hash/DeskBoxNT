package io.deskboxnt.phase3

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class Phase3StateRecoveryTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val stateFile get() = File(context.filesDir, "phase3-state-v1.json")

    @Before
    @After
    fun clearState() {
        stateFile.delete()
        File(stateFile.path + ".bak").delete()
        File(stateFile.path + ".new").delete()
    }

    @Test
    fun interruptedNativeRunRestoresAsFailure() {
        Phase3StateStore(context).set(
            Phase3TestState(
                status = Phase3Status.RUNNING,
                message = "running",
            ),
        )

        val recovered = Phase3StateStore(context).state.value
        assertEquals(Phase3Status.FAILED, recovered.status)
    }
}
