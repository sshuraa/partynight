package dev.partynight.emulator.dolphin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DolphinFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun regionFoldersMatchDolphins() {
        assertEquals("USA", DolphinFiles.regionDir("GP5E01"))
        assertEquals("EUR", DolphinFiles.regionDir("GP6P01"))
        assertEquals("JAP", DolphinFiles.regionDir("GP7J01"))
        assertEquals(File(tmp.root, "GC/USA/Card A"), DolphinFiles.cardDir(tmp.root, "GMPE01"))
    }

    @Test
    fun configFixesTheClockOnlinePlayOnlyAndNeverAddsAMic() {
        val user = tmp.newFolder("User")
        DolphinFiles.writeConfig(user, rtcSeconds = 1_766_000_000)
        val online = File(user, "Config/Dolphin.ini").readText()
        assertTrue(online.contains("EnableCustomRTC = True"))
        assertTrue(online.contains("CustomRTCValue = 1766000000"))
        assertTrue(online.contains("SlotB = 255"))

        DolphinFiles.writeConfig(user, rtcSeconds = null)
        val offline = File(user, "Config/Dolphin.ini").readText()
        assertTrue(offline.contains("EnableCustomRTC = False"))
        assertFalse(offline.contains("CustomRTCValue"))
    }

    @Test
    fun memoryCardAndClockSurviveTheTripToAJoiner() {
        val hostCard = tmp.newFolder("host", "GC", "USA", "Card A")
        File(hostCard, "01-GP5E-MarioParty5.gci").writeBytes(ByteArray(40_000) { (it % 251).toByte() })
        File(hostCard, "8P-GZLE-zelda.gci").writeBytes(byteArrayOf(1, 2, 3))

        val packed = DolphinFiles.packBootFiles(hostCard, rtcSeconds = 1_766_000_000)
        val joinerCard = File(tmp.root, "joiner/GC/USA/Card A")
        val rtc = DolphinFiles.unpackBootFiles(packed, joinerCard)

        assertEquals(1_766_000_000L, rtc)
        assertEquals(hostCard.list()!!.sorted(), joinerCard.list()!!.sorted())
        hostCard.listFiles()!!.forEach { assertTrue(it.readBytes().contentEquals(File(joinerCard, it.name).readBytes())) }
    }

    @Test
    fun anEmptyCardStillCarriesTheClock() {
        val empty = tmp.newFolder("empty")
        val target = File(tmp.root, "target")
        assertEquals(42L, DolphinFiles.unpackBootFiles(DolphinFiles.packBootFiles(empty, 42), target))
        assertEquals(0, target.list()!!.size)
    }

    @Test
    fun filesThatEscapeTheCardFolderAreRejected() {
        val evil = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("rtc.txt")); zip.write("1".toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry("card/../../escape.gci")); zip.write(byteArrayOf(9)); zip.closeEntry()
            }
        }.toByteArray()
        try {
            DolphinFiles.unpackBootFiles(evil, File(tmp.root, "card"))
            fail("should reject a path outside the card folder")
        } catch (_: IllegalArgumentException) {
        }
        assertFalse(File(tmp.root, "escape.gci").exists())
        assertFalse(DolphinFiles.isPlainFileName(".."))
        assertFalse(DolphinFiles.isPlainFileName("a/b.gci"))
        assertTrue(DolphinFiles.isPlainFileName("01-GP5E-MarioParty5.gci"))
    }

    @Test
    fun hostWriteBackOverwritesChangedSaves() {
        val session = tmp.newFolder("session")
        val mine = tmp.newFolder("mine")
        File(mine, "save.gci").writeText("old")
        File(session, "save.gci").writeText("new")
        File(session, "unlocked.gci").writeText("bonus")
        DolphinFiles.copyCard(session, mine)
        assertEquals("new", File(mine, "save.gci").readText())
        assertEquals("bonus", File(mine, "unlocked.gci").readText())
    }
}
