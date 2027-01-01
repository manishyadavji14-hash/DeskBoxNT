package io.deskboxnt.provisioning.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManagedStorageCapacityTest {
    private val imageBytes = 6_439_436_127L
    private val extractedBytes = 29_485_909_784L

    @Test
    fun freshInstallRequiresExactThirtyFiveGiBFloor() {
        assertEquals(
            35L * ManagedStorage.GIB,
            ManagedStorage.requiredAvailableBytes(imageBytes, extractedBytes, 0),
        )
    }

    @Test
    fun exactlyAtFloorPassesAndOneByteBelowDoesNot() {
        val required = ManagedStorage.requiredAvailableBytes(imageBytes, extractedBytes, 0)
        assertTrue(required <= 35L * ManagedStorage.GIB)
        assertTrue(required > 35L * ManagedStorage.GIB - 1)
    }

    @Test
    fun resumeAccountsForAlreadyStoredImageBytes() {
        val required = ManagedStorage.requiredAvailableBytes(imageBytes, extractedBytes, imageBytes)
        assertEquals(35L * ManagedStorage.GIB - imageBytes, required)
    }
}
