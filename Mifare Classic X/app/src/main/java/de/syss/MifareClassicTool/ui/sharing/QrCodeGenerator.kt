package de.syss.MifareClassicTool.ui.sharing

import android.graphics.Bitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.WriterException
import de.syss.MifareClassicTool.data.model.PayloadConfig
import de.syss.MifareClassicTool.data.model.QrVendorPayload
import de.syss.MifareClassicTool.data.model.SectorKey
import de.syss.MifareClassicTool.data.model.VendorEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

object QrCodeGenerator {
    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val storageJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalEncodingApi::class)
    internal fun encodeQrContent(vendor: VendorEntity): String {
        val keys: List<SectorKey> = runCatching {
            storageJson.decodeFromString<List<SectorKey>>(vendor.keysJson)
        }.getOrDefault(emptyList())
        val payload: PayloadConfig = runCatching {
            storageJson.decodeFromString<PayloadConfig>(vendor.payloadJson)
        }.getOrDefault(PayloadConfig())

        val dto = QrVendorPayload(
            name = vendor.name,
            subtitle = vendor.subtitle,
            category = vendor.category,
            notes = vendor.notes,
            tagType = vendor.tagType,
            keys = keys,
            payload = payload
        )
        val jsonString = compactJson.encodeToString(dto)
        val compressed = compressGzip(jsonString)
        return Base64.encode(compressed)
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun generateQrCodeForVendor(vendor: VendorEntity, size: Int = 512): Bitmap? = try {
        val encoded = encodeQrContent(vendor)

        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M
        )

        val writer = MultiFormatWriter()
        val bitMatrix = writer.encode(encoded, BarcodeFormat.QR_CODE, size, size, hints)
        val width = bitMatrix.width
        val height = bitMatrix.height
        val pixels = IntArray(width * height)
        for (y in 0 until height) {
            val offset = y * width
            for (x in 0 until width) {
                pixels[offset + x] = if (bitMatrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        bitmap
    } catch (e: WriterException) {
        e.printStackTrace()
        null
    }

    @OptIn(ExperimentalEncodingApi::class)
    fun decodeQrContent(qrContent: String): VendorEntity? = try {
        val decodedBytes = Base64.decode(qrContent)
        val decompressed = decompressGzip(decodedBytes)
        // Prefer compact v2 payload, fall back to legacy VendorEntity QR codes
        runCatching {
            val dto = compactJson.decodeFromString<QrVendorPayload>(decompressed)
            VendorEntity(
                id = "",
                name = dto.name,
                subtitle = dto.subtitle,
                category = dto.category,
                notes = dto.notes,
                tagType = dto.tagType,
                keysJson = storageJson.encodeToString(dto.keys),
                payloadJson = storageJson.encodeToString(dto.payload)
            )
        }.getOrElse {
            storageJson.decodeFromString<VendorEntity>(decompressed)
        }
    } catch (e: Exception) {
        e.printStackTrace()
        null
    }

    private fun compressGzip(input: String): ByteArray {
        val outputStream = ByteArrayOutputStream()
        GZIPOutputStream(outputStream).use { gzipStream ->
            gzipStream.write(input.toByteArray(Charsets.UTF_8))
        }
        return outputStream.toByteArray()
    }

    private const val MAX_DECOMPRESSED_BYTES = 256 * 1024 // 256 KB guard against gzip bombs

    private fun decompressGzip(input: ByteArray): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var totalBytes = 0
        java.util.zip.GZIPInputStream(input.inputStream()).use { gzipStream ->
            while (true) {
                val read = gzipStream.read(buffer)
                if (read == -1) break
                totalBytes += read
                require(totalBytes <= MAX_DECOMPRESSED_BYTES) {
                    "QR payload exceeds maximum allowed size"
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toString(Charsets.UTF_8.name())
    }
}
