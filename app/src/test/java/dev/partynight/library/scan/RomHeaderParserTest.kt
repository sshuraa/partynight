package dev.partynight.library.scan

import dev.partynight.library.model.KnownGame
import dev.partynight.library.model.Region
import dev.partynight.library.model.RomFormat
import dev.partynight.protocol.Platform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RomHeaderParserTest {

    /** Synthetic big-endian N64 header (no real ROM data needed). */
    private fun n64Header(name: String, code: String): ByteArray = ByteArray(RomHeaderParser.HEADER_BYTES).also { h ->
        byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40).copyInto(h, 0)
        byteArrayOf(0x12, 0x34, 0x56, 0x78, 0x9A.toByte(), 0xBC.toByte(), 0xDE.toByte(), 0xF0.toByte()).copyInto(h, 0x10)
        name.padEnd(20).toByteArray(Charsets.US_ASCII).copyInto(h, 0x20)
        code.toByteArray(Charsets.US_ASCII).copyInto(h, 0x3B)
    }

    private fun gcHeader(id: String, title: String, offset: Int = 0): ByteArray =
        ByteArray(offset + RomHeaderParser.HEADER_BYTES).also { h ->
            id.toByteArray(Charsets.US_ASCII).copyInto(h, offset)
            h[offset + 7] = 1 // revision 1
            byteArrayOf(0xC2.toByte(), 0x33, 0x9F.toByte(), 0x3D).copyInto(h, offset + 0x1C)
            title.toByteArray(Charsets.US_ASCII).copyInto(h, offset + 0x20)
        }

    @Test
    fun parsesBigEndianN64() {
        val parsed = RomHeaderParser.parse("mp3.z64", RomFormat.Z64, n64Header("MarioParty3", "NMVE"))!!
        assertEquals(KnownGame.MARIO_PARTY_3, parsed.knownGame)
        assertEquals("Mario Party 3", parsed.title)
        assertEquals(Region.USA, parsed.region)
        assertEquals("NMVE", parsed.fingerprint.gameId)
        assertEquals("123456789ABCDEF0", parsed.fingerprint.contentHash)
    }

    @Test
    fun byteOrderIsDetectedFromMagicNotExtension() {
        val be = n64Header("MarioParty2", "NMWE")
        val v64 = be.copyOf().also { b -> for (i in b.indices step 2) { val t = b[i]; b[i] = b[i + 1]; b[i + 1] = t } }
        val n64 = be.copyOf().also { b ->
            for (i in b.indices step 4) { b.copyOfRange(i, i + 4).reversedArray().copyInto(b, i) }
        }
        val expected = RomHeaderParser.parse("a.z64", RomFormat.Z64, be)!!.fingerprint
        assertEquals(expected, RomHeaderParser.parse("a.z64", RomFormat.Z64, v64)!!.fingerprint)
        assertEquals(expected, RomHeaderParser.parse("a.n64", RomFormat.N64, n64)!!.fingerprint)
    }

    @Test
    fun parsesGameCubeIsoAndRvz() {
        val iso = RomHeaderParser.parse("mp5.iso", RomFormat.ISO, gcHeader("GP5E01", "Mario Party 5"))!!
        assertEquals(KnownGame.MARIO_PARTY_5, iso.knownGame)
        assertEquals(Platform.GAMECUBE, iso.fingerprint.platform)
        assertEquals(1, iso.fingerprint.revision)

        val rvz = gcHeader("GP7E01", "Mario Party 7", offset = 0x58).also {
            byteArrayOf('R'.code.toByte(), 'V'.code.toByte(), 'Z'.code.toByte(), 1).copyInto(it, 0)
        }
        val parsedRvz = RomHeaderParser.parse("mp7.rvz", RomFormat.RVZ, rvz)!!
        assertEquals(KnownGame.MARIO_PARTY_7, parsedRvz.knownGame)
        // Same disc as ISO or RVZ must produce the same fingerprint so they can play together.
        val isoOf7 = RomHeaderParser.parse("mp7.iso", RomFormat.ISO, gcHeader("GP7E01", "Mario Party 7"))!!
        assertEquals(isoOf7.fingerprint, parsedRvz.fingerprint)
    }

    @Test
    fun parsesWiaAndCisoToTheSameFingerprintAsIso() {
        val iso = RomHeaderParser.parse("mp6.iso", RomFormat.ISO, gcHeader("GP6E01", "Mario Party 6"))!!

        val wia = gcHeader("GP6E01", "Mario Party 6", offset = 0x58).also {
            byteArrayOf('W'.code.toByte(), 'I'.code.toByte(), 'A'.code.toByte(), 1).copyInto(it, 0)
        }
        assertEquals(iso.fingerprint, RomHeaderParser.parse("mp6.wia", RomFormat.WIA, wia)!!.fingerprint)

        assertEquals(0x8000 + RomHeaderParser.HEADER_BYTES, RomHeaderParser.headerBytes(RomFormat.CISO))
        val ciso = gcHeader("GP6E01", "Mario Party 6", offset = 0x8000).also { "CISO".toByteArray().copyInto(it, 0) }
        val parsedCiso = RomHeaderParser.parse("mp6.ciso", RomFormat.CISO, ciso)!!
        assertEquals(KnownGame.MARIO_PARTY_6, parsedCiso.knownGame)
        assertEquals(iso.fingerprint, parsedCiso.fingerprint)

        // A .ciso without the CISO magic is something else.
        assertNull(RomHeaderParser.parse("x.ciso", RomFormat.CISO, gcHeader("GP6E01", "Mario Party 6", offset = 0x8000)))
    }

    @Test
    fun rejectsNonGameFiles() {
        assertNull(RomHeaderParser.parse("linux.iso", RomFormat.ISO, ByteArray(RomHeaderParser.HEADER_BYTES)))
        assertNull(RomHeaderParser.parse("x.z64", RomFormat.Z64, ByteArray(16)))
    }

    @Test
    fun fileNameFallbackForAlteredHeaders() {
        val parsed = RomHeaderParser.parse("Mario Party (USA) [T+Spa].z64", RomFormat.Z64, n64Header("MP HACK", "NXXE"))!!
        assertEquals(KnownGame.MARIO_PARTY_1, parsed.knownGame)
    }
}
