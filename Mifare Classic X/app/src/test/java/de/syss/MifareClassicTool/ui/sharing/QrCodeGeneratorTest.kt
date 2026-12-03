package de.syss.MifareClassicTool.ui.sharing

import de.syss.MifareClassicTool.data.model.PayloadConfig
import de.syss.MifareClassicTool.data.model.SectorKey
import de.syss.MifareClassicTool.data.model.TagType
import de.syss.MifareClassicTool.data.model.VendorCategory
import de.syss.MifareClassicTool.data.model.VendorEntity
import de.syss.MifareClassicTool.data.model.WriteBlockEntry
import de.syss.MifareClassicTool.data.model.WriteMode
import de.syss.MifareClassicTool.domain.model.BlockWriteResult
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

class QrCodeGeneratorTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun compactEncodeDecodeRoundTripFitsQrLevelM() {
        val keys = (1..15).map { s ->
            SectorKey(sector = s, keyA = "A0A1A2A3A4A5", keyB = "B0B1B2B3B4B5")
        }
        val blocks = (1..10).flatMap { s ->
            listOf(
                WriteBlockEntry(s, 0, "00112233445566778899AABBCCDDEEFF"),
                WriteBlockEntry(s, 1, "FFEEDDCCBBAA99887766554433221100")
            )
        }
        val vendor = VendorEntity(
            id = "orig-id",
            name = "Autolavaggio Test",
            subtitle = "Via Roma 1",
            category = VendorCategory.CAR_WASH,
            tagType = TagType.MIFARE_CLASSIC_1K,
            keysJson = json.encodeToString(keys),
            payloadJson = json.encodeToString(PayloadConfig(WriteMode.SELECTIVE_BLOCKS, blocks)),
            writeCount = 42
        )

        val encoded = QrCodeGenerator.encodeQrContent(vendor)
        // QR Version 40 Level M binary capacity is 2331 bytes
        assertTrue("Encoded QR payload too large: ${encoded.length}", encoded.length < 2331)

        val decoded = QrCodeGenerator.decodeQrContent(encoded)
        assertNotNull(decoded)
        assertEquals("Autolavaggio Test", decoded!!.name)
        assertEquals(VendorCategory.CAR_WASH, decoded.category)
        assertEquals(15, json.decodeFromString<List<SectorKey>>(decoded.keysJson).size)
        assertEquals(20, json.decodeFromString<PayloadConfig>(decoded.payloadJson).blocks.size)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun decodesLegacyVendorEntityQrPayload() {
        val legacy = VendorEntity(
            id = "legacy-1",
            name = "Legacy Vendor",
            keysJson = json.encodeToString(listOf(SectorKey(1, keyA = "FFFFFFFFFFFF"))),
            payloadJson = json.encodeToString(PayloadConfig())
        )
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(json.encodeToString(legacy).toByteArray(Charsets.UTF_8)) }
        val encoded = Base64.encode(out.toByteArray())

        val decoded = QrCodeGenerator.decodeQrContent(encoded)
        assertNotNull(decoded)
        assertEquals("Legacy Vendor", decoded!!.name)
    }

    @OptIn(ExperimentalEncodingApi::class)
    @Test
    fun rejectsGzipBombPayload() {
        val hugePayload = "A".repeat(300 * 1024) // > 256 KB limit
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(hugePayload.toByteArray(Charsets.UTF_8)) }
        val encoded = Base64.encode(out.toByteArray())

        assertNull(QrCodeGenerator.decodeQrContent(encoded))
    }

    @Test
    fun blockWriteResultMapsValueBlockErrorCodes() {
        assertEquals("Blocco non in formato Value Block", BlockWriteResult(1, 0, 6).errorMessage)
        assertEquals("Saldo insufficiente o overflow del Value Block", BlockWriteResult(1, 0, 7).errorMessage)
    }
}
