package de.syss.MifareClassicTool.data.importexport

import de.syss.MifareClassicTool.data.model.SectorKey
import de.syss.MifareClassicTool.data.model.TagType
import de.syss.MifareClassicTool.data.model.WriteBlockEntry

sealed class MctParseResult {
    data class Dump(
        val suggestedTagType: TagType,
        val keys: List<SectorKey>,
        val nonZeroBlocks: List<WriteBlockEntry>,
        val zeroBlocks: List<WriteBlockEntry>,
        val maxSectorFound: Int
    ) : MctParseResult() {
        val allBlocks: List<WriteBlockEntry> get() = nonZeroBlocks + zeroBlocks
    }

    data class KeyFile(
        val keysHex: List<String>,
        val truncatedCount: Int
    ) : MctParseResult()

    data class Error(val message: String) : MctParseResult()
}

/**
 * Pure JVM parser for standard MIFARE Classic Tool dumps (+Sector: N) and .keys files.
 */
object MctDumpParser {
    const val MAX_KEYS_FROM_FILE = 16

    private val HEX_32 = Regex("^[0-9A-Fa-f]{32}$")
    private val HEX_12 = Regex("^[0-9A-Fa-f]{12}$")
    private val ALL_ZERO_BLOCK = "0".repeat(32)

    fun parse(content: String): MctParseResult {
        val lines = content.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) {
            return MctParseResult.Error("Il file selezionato è vuoto.")
        }
        return if (lines.any { it.startsWith("+Sector:", ignoreCase = true) }) {
            parseDump(lines)
        } else {
            parseKeyFile(lines)
        }
    }

    private fun parseDump(lines: List<String>): MctParseResult {
        var currentSector = -1
        var blockIndex = 0
        var maxSector = -1
        val keys = mutableListOf<SectorKey>()
        val nonZeroBlocks = mutableListOf<WriteBlockEntry>()
        val zeroBlocks = mutableListOf<WriteBlockEntry>()

        for (line in lines) {
            if (line.startsWith("+Sector:", ignoreCase = true)) {
                currentSector = line.substringAfter(":").trim().toIntOrNull() ?: -1
                blockIndex = 0
                if (currentSector in 0..39 && currentSector > maxSector) {
                    maxSector = currentSector
                }
                continue
            }
            if (currentSector !in 0..39) continue
            if (line.startsWith("*")) continue

            val trailerBlock = if (currentSector < 32) 3 else 15
            if (blockIndex == trailerBlock && line.length == 32) {
                val keyA = line.substring(0, 12).uppercase().takeIf { it.matches(HEX_12) }
                val keyB = line.substring(20, 32).uppercase().takeIf { it.matches(HEX_12) }
                if (keyA != null || keyB != null) {
                    val key = SectorKey(currentSector, keyA, keyB, "Import MCT")
                    if (keys.none { it.sector == currentSector && it.keyA == keyA && it.keyB == keyB }) {
                        keys.add(key)
                    }
                }
            } else if (blockIndex in (if (currentSector == 0) 1 else 0) until trailerBlock) {
                val upper = line.uppercase()
                if (upper.matches(HEX_32)) {
                    val entry = WriteBlockEntry(currentSector, blockIndex, upper)
                    if (upper == ALL_ZERO_BLOCK) {
                        zeroBlocks.add(entry)
                    } else {
                        nonZeroBlocks.add(entry)
                    }
                }
            }
            blockIndex++
        }

        if (maxSector < 0) {
            return MctParseResult.Error("Nessun settore valido trovato nel dump MCT.")
        }

        val suggestedType = when {
            maxSector >= 16 -> TagType.MIFARE_CLASSIC_4K
            maxSector >= 5 -> TagType.MIFARE_CLASSIC_1K
            else -> TagType.MIFARE_CLASSIC_MINI
        }

        return MctParseResult.Dump(
            suggestedTagType = suggestedType,
            keys = keys,
            nonZeroBlocks = nonZeroBlocks,
            zeroBlocks = zeroBlocks,
            maxSectorFound = maxSector
        )
    }

    private fun parseKeyFile(lines: List<String>): MctParseResult {
        val allValidKeys = lines
            .filterNot { it.startsWith("#") }
            .map { it.uppercase() }
            .filter { it.matches(HEX_12) }
            .distinct()

        if (allValidKeys.isEmpty()) {
            return MctParseResult.Error("Nessuna chiave valida (12 hex) trovata nel file.")
        }

        val capped = allValidKeys.take(MAX_KEYS_FROM_FILE)
        val truncated = (allValidKeys.size - capped.size).coerceAtLeast(0)
        return MctParseResult.KeyFile(
            keysHex = capped,
            truncatedCount = truncated
        )
    }
}
