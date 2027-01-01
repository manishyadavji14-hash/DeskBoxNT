package io.deskboxnt.provisioning

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.deskboxnt.provisioning.nativebridge.JniWimEngine
import io.deskboxnt.provisioning.transfer.OperationControl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeWimSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun inspectsVerifiesAndExtractsRealWim() {
        val source = File(context.cacheDir, "tiny-professional.wim")
        val target = File(context.cacheDir, "tiny-professional-root")
        source.delete()
        target.deleteRecursively()
        InstrumentationRegistry.getInstrumentation().context.assets
            .open("tiny-professional.wim").use { input ->
            source.outputStream().use(input::copyTo)
        }

        try {
            val engine = JniWimEngine()
            assertEquals("1.14.5", engine.version)
            val images = engine.inspect(source)
            assertEquals(1, images.size)
            assertEquals("Professional", images.single().editionId)
            assertEquals("12", images.single().architecture)
            assertEquals("26300", images.single().build)
            assertEquals("10251", images.single().serviceBuild)

            engine.verify(source, OperationControl()) { _, _, _, _ -> }
            assertTrue(target.mkdirs())
            engine.extract(source, 1, target, OperationControl()) { _, _, _, _ -> }
            assertTrue(File(target, "Windows/System32/ntdll.dll").isFile)
        } finally {
            source.delete()
            target.deleteRecursively()
        }
    }
}
