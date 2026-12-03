package de.syss.MifareClassicTool.data.importexport

import de.syss.MifareClassicTool.data.model.TagType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MctDumpParserTest {

    @Test
    fun parses1KDumpExcludingS0B0AndSeparatingZeroBlocks() {
        val dump = """
            +Sector: 0
            01020304040804000000000000000000
            11111111111111111111111111111111
            00000000000000000000000000000000
            A0A1A2A3A4A5FF078069B0B1B2B3B4B5
            +Sector: 5
            22222222222222222222222222222222
            00000000000000000000000000000000
            --------------------------------
            FFFFFFFFFFFFFF078069------------
        """.trimIndent()

        val result = MctDumpParser.parse(dump)
        assertTrue(result is MctParseResult.Dump)
        val parsed = result as MctParseResult.Dump

        assertEquals(TagType.MIFARE_CLASSIC_1K, parsed.suggestedTagType)
        assertEquals(2, parsed.keys.size)
        assertEquals("A0A1A2A3A4A5", parsed.keys[0].keyA)
        assertEquals("B0B1B2B3B4B5", parsed.keys[0].keyB)
        assertEquals("FFFFFFFFFFFF", parsed.keys[1].keyA)
        assertEquals(null, parsed.keys[1].keyB)

        // S0/B0 excluded, S0/B1 and S5/B0 are non-zero, S0/B2 and S5/B1 are zero
        assertEquals(2, parsed.nonZeroBlocks.size)
        assertEquals(2, parsed.zeroBlocks.size)
        assertTrue(parsed.allBlocks.none { it.sector == 0 && it.block == 0 })
    }

    @Test
    fun detects4KTagTypeWhenSectorAbove15Present() {
        val dump = """
            +Sector: 32
            ${"AA".repeat(16)}
            ${(1..14).joinToString("\n") { "00".repeat(16) }}
            FFFFFFFFFFFFFF078069FFFFFFFFFFFF
        """.trimIndent()

        val result = MctDumpParser.parse(dump) as MctParseResult.Dump
        assertEquals(TagType.MIFARE_CLASSIC_4K, result.suggestedTagType)
        assertEquals(1, result.keys.size)
        assertEquals(1, result.nonZeroBlocks.size)
        assertEquals(14, result.zeroBlocks.size)
    }

    @Test
    fun capsLargeKeyFilesToAvoidNfcTimeout() {
        val keyLines = (1..30).joinToString("\n") { i ->
            "%012X".format(i)
        }
        val content = "# Comment line\n$keyLines\nINVALID\n"

        val result = MctDumpParser.parse(content)
        assertTrue(result is MctParseResult.KeyFile)
        val parsed = result as MctParseResult.KeyFile
        assertEquals(MctDumpParser.MAX_KEYS_FROM_FILE, parsed.keysHex.size)
        assertEquals(30 - MctDumpParser.MAX_KEYS_FROM_FILE, parsed.truncatedCount)
    }

    @Test
    fun returnsErrorOnEmptyOrInvalidContent() {
        assertTrue(MctDumpParser.parse("   ").let { it is MctParseResult.Error })
        assertTrue(MctDumpParser.parse("# only comments\nnot-a-key").let { it is MctParseResult.Error })
    }
}
