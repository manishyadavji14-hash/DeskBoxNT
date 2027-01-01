package io.deskboxnt.phase3

import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class Phase3PackagingTest {
    private val targetContext = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun bundledGuestIsRealArm64Pe() {
        val file = File(targetContext.cacheDir, "phase3-test.exe")
        try {
            InstrumentationRegistry.getInstrumentation().targetContext.assets
                .open("phase3/phase3-arm64.exe").use { input ->
                    file.outputStream().use(input::copyTo)
                }
            Arm64PeValidator.validate(file)
        } finally {
            file.delete()
        }
    }

    @Test
    fun extractedNtCoreIsArm64ExecutableOnArm64Devices() {
        assumeTrue(Build.SUPPORTED_ABIS.any { it == "arm64-v8a" })
        val engine = File(targetContext.applicationInfo.nativeLibraryDir, "libntcore.so")
        assertTrue(engine.isFile)
        assertTrue(engine.canExecute())
        val header = engine.inputStream().use { input -> ByteArray(64).also { assertEquals(64, input.read(it)) } }
        val values = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, values.getShort(16).toInt()) // ET_EXEC
        assertEquals(183, values.getShort(18).toInt()) // EM_AARCH64
    }
}
