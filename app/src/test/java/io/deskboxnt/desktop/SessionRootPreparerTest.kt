package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SessionRootPreparerTest {
    @Test
    fun parsesWinSxsVersionsNumerically() {
        assertEquals(
            listOf(6L, 0L, 26100L, 4202L),
            SessionRootPreparer.versionOf(
                "arm64_microsoft.windows.common-controls_6595b64144ccf1df_6.0.26100.4202_none_abc",
            ),
        )
        assertTrue(SessionRootPreparer.versionOf("no_version_here").isEmpty())
    }

    @Test
    fun comparesVersionsByNumberNotText() {
        val older = SessionRootPreparer.versionOf("x_6.0.26100.999_none")
        val newer = SessionRootPreparer.versionOf("x_6.0.26100.4202_none")
        assertTrue(SessionRootPreparer.compareVersions(newer, older) > 0)
        assertEquals(0, SessionRootPreparer.compareVersions(listOf(6, 0), listOf(6, 0, 0)))
    }

    @Test
    fun everyPinnedGuestIsInstalledAndNothingElse() {
        val pins = listOf(File("../native/guest/EXPECTED-SESSION.sha256"), File("native/guest/EXPECTED-SESSION.sha256"))
            .first(File::isFile)
        val pinned = pins.readLines().filter(String::isNotBlank).map { it.trim().split(Regex("\\s+"))[1] }.toSet()
        val assets = SessionRootPreparer.GUESTS.map { it.first }.toSet()
        assertEquals(pinned, assets)
        // x64 programs get the builds with 64 in their names from System32; 32-bit ones the plain names in SysWOW64.
        assertTrue(SessionRootPreparer.GUESTS.contains("pntd3d64.dll" to "System32/pntd3d64.dll"))
        assertTrue(SessionRootPreparer.GUESTS.contains("pntaudio32.dll" to "SysWOW64/pntaudio.dll"))
        assertEquals(SessionRootPreparer.GUESTS.size, SessionRootPreparer.GUESTS.map { it.second.lowercase() }.toSet().size)
    }
}
