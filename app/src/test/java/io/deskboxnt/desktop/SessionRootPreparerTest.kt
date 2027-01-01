package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
