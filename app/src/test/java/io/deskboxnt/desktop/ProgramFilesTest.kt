package io.deskboxnt.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProgramFilesTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun namesCannotLeaveTheFolderOrBreakWindows() {
        assertEquals("a_b_c.exe", ProgramFiles.safeName("a/b\\c.exe"))
        assertEquals("setup_.exe", ProgramFiles.safeName("setup?.exe"))
        assertEquals("program.exe", ProgramFiles.safeName(".."))
        assertEquals("program.exe", ProgramFiles.safeName("   "))
        assertEquals("name", ProgramFiles.safeName("name. . "))
        val long = ProgramFiles.safeName("x".repeat(300) + ".msi")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".msi"))
        assertFalse(ProgramFiles.safeName("a\u0001b").contains('\u0001'))
    }

    @Test
    fun takenNamesGetANumber() {
        val dir = folder.newFolder()
        assertEquals("setup.exe", ProgramFiles.freeName(dir, "setup.exe"))
        File(dir, "setup.exe").writeText("")
        assertEquals("setup (2).exe", ProgramFiles.freeName(dir, "setup.exe"))
        File(dir, "setup (2).exe").writeText("")
        assertEquals("setup (3).exe", ProgramFiles.freeName(dir, "setup.exe"))
    }

    @Test
    fun windowsOpensEachKindItsOwnWay() {
        assertEquals("pntshell.exe\trun\tD:\\Downloads\\7z.exe", ProgramFiles.command("D:\\Downloads\\7z.exe"))
        assertEquals("pntshell.exe\tmsi\tD:\\Downloads\\chrome.msi", ProgramFiles.command("D:\\Downloads\\chrome.msi"))
        assertEquals("pntshell.exe\topen\tD:\\Downloads\\tools.zip", ProgramFiles.command("D:\\Downloads\\tools.zip"))
    }
}
