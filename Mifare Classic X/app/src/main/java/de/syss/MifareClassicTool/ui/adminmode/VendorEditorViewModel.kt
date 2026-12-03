package de.syss.MifareClassicTool.ui.adminmode

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.syss.MifareClassicTool.data.importexport.MctDumpParser
import de.syss.MifareClassicTool.data.importexport.MctParseResult
import de.syss.MifareClassicTool.data.model.*
import de.syss.MifareClassicTool.data.repository.VendorRepository
import de.syss.MifareClassicTool.data.security.VendorIconStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * ViewModel for the VendorEditorScreen.
 * Manages form state for creating or editing a Vendor.
 */
class VendorEditorViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = VendorRepository(application)

    // Form state
    var name by mutableStateOf("")
    var subtitle by mutableStateOf("")
    var notes by mutableStateOf("")
    var category by mutableStateOf(VendorCategory.CUSTOM)
    var tagType by mutableStateOf(TagType.MIFARE_CLASSIC_1K)
    var iconUri by mutableStateOf<String?>(null)
    var writeMode by mutableStateOf(WriteMode.SELECTIVE_BLOCKS)
    var sectorKeys by mutableStateOf(listOf<SectorKey>())
    var writeBlocks by mutableStateOf(listOf<WriteBlockEntry>())
    var valueBlockOps by mutableStateOf(listOf<ValueBlockOp>())
    var importFeedback by mutableStateOf<String?>(null)
        private set
    var pendingMctImport by mutableStateOf<MctParseResult?>(null)
        private set

    val outOfRangeCount: Int
        get() {
            val maxSector = tagType.sectorCount - 1
            val badKeys = sectorKeys.count { it.sector > maxSector }
            val badBlocks = writeBlocks.count { it.sector > maxSector }
            val badOps = valueBlockOps.count { it.sector > maxSector }
            return badKeys + badBlocks + badOps
        }

    fun pruneOutOfRangeEntries() {
        val maxSector = tagType.sectorCount - 1
        sectorKeys = sectorKeys.filter { it.sector in 0..maxSector }
        writeBlocks = writeBlocks.filter { it.sector in 0..maxSector }
        valueBlockOps = valueBlockOps.filter { it.sector in 0..maxSector }
        importFeedback = "Rimosse le voci fuori range per ${tagType.displayName}."
    }

    var isLoading by mutableStateOf(false)
        private set
    var isSaved by mutableStateOf(false)
        private set
    var isDeleted by mutableStateOf(false)
        private set

    private var editingVendorId: String? = null

    // Preserved metadata from original vendor (not exposed in UI)
    private var originalWriteCount: Int = 0
    private var originalWriteResult: WriteResult = WriteResult.NEVER_USED
    private var originalCreatedAt: Long = System.currentTimeMillis()
    private var originalSortOrder: Int = 0
    // The current form exposes only normal block writes. Keep fields it does
    // not yet edit so opening and saving a vendor never destroys them.
    private var preservedPayload: PayloadConfig = PayloadConfig()

    /**
     * Load existing vendor data for editing.
     */
    fun loadVendor(vendorId: String) {
        if (editingVendorId == vendorId) return
        viewModelScope.launch {
            isLoading = true
            val vendor = repository.getVendorById(vendorId)
            if (vendor != null) {
                editingVendorId = vendor.id
                name = vendor.name
                subtitle = vendor.subtitle ?: ""
                notes = vendor.notes ?: ""
                category = vendor.category
                tagType = vendor.tagType
                iconUri = vendor.iconUri
                sectorKeys = repository.parseKeys(vendor)
                preservedPayload = repository.parsePayload(vendor)
                writeMode = preservedPayload.writeMode
                writeBlocks = preservedPayload.blocks
                valueBlockOps = preservedPayload.valueBlockOps
                // Preserve metadata that should survive edits
                originalWriteCount = vendor.writeCount
                originalWriteResult = vendor.lastWriteResult
                originalCreatedAt = vendor.createdAt
                originalSortOrder = vendor.sortOrder
            }
            isLoading = false
        }
    }

    private var pendingDeleteIcons = mutableListOf<String>()
    private var stagedTempIcons = mutableListOf<String>()

    /**
     * Copy the image at [sourceUri] (from the SAF picker) to internal storage so
     * the path remains valid after the picker is dismissed. Updates [iconUri].
     * Deletion of previous icons is deferred until [saveVendor] succeeds.
     */
    fun onIconPicked(sourceUri: Uri) {
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val iconsDir = VendorIconStorage.directory(ctx)
            val targetFile = File(iconsDir, "${UUID.randomUUID()}.jpg")
            // Copy on IO — only update state after confirmed success
            val copied = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.contentResolver.openInputStream(sourceUri)?.use { input ->
                        targetFile.outputStream().use { output -> input.copyTo(output) }
                    } ?: return@runCatching false
                    true
                }.getOrDefault(false)
            }
            if (copied) {
                iconUri?.let { old -> pendingDeleteIcons.add(old) }
                stagedTempIcons.add(targetFile.absolutePath)
                iconUri = targetFile.absolutePath
            }
        }
    }

    /** Remove the current icon (reverts to category icon). Actual file deletion happens on save. */
    fun removeIcon() {
        iconUri?.let { old -> pendingDeleteIcons.add(old) }
        iconUri = null
    }

    /**
     * Add a new sector key entry. Multiple entries for the same sector are allowed
     * (NfcBridge will try each in sequence until one authenticates).
     */
    fun addSectorKey(sector: Int, keyA: String?, keyB: String?, label: String? = null) {
        val key = SectorKey(sector, keyA?.uppercase(), keyB?.uppercase(), label?.trim()?.ifBlank { null })
        sectorKeys = sectorKeys + key
    }

    /**
     * Remove a sector key entry by its position in the list.
     */
    fun removeSectorKeyAt(index: Int) {
        sectorKeys = sectorKeys.filterIndexed { i, _ -> i != index }
    }

    /**
     * Add or replace a block write entry.
     * Enforces tag sector count, excludes manufacturer block (S0/B0) and sector trailers
     * (B3 for sectors 0..31, B15 for sectors 32..39).
     */
    fun addWriteBlock(sector: Int, block: Int, data: String) {
        if (sector !in 0 until tagType.sectorCount) return
        val maxDataBlock = if (sector < 32) 2 else 14
        val minBlock = if (sector == 0) 1 else 0
        if (block !in minBlock..maxDataBlock) return
        try {
            val entry = WriteBlockEntry(sector, block, data.uppercase())
            writeBlocks = writeBlocks.filterNot { it.sector == sector && it.block == block } + entry
        } catch (e: IllegalArgumentException) {
            // Validation failed
        }
    }

    /**
     * Remove a block write entry by index.
     */
    fun removeWriteBlock(index: Int) {
        writeBlocks = writeBlocks.filterIndexed { i, _ -> i != index }
    }

    /**
     * Add or replace a value block operation (increment or decrement).
     */
    fun addValueBlockOp(sector: Int, block: Int, value: Int, operation: WriteMode) {
        if (sector !in 0 until tagType.sectorCount) return
        val maxDataBlock = if (sector < 32) 2 else 14
        val minBlock = if (sector == 0) 1 else 0
        if (block !in minBlock..maxDataBlock) return
        if (value <= 0) return
        if (operation != WriteMode.VALUE_BLOCK_INCREMENT && operation != WriteMode.VALUE_BLOCK_DECREMENT) return

        val op = ValueBlockOp(sector = sector, block = block, value = value, operation = operation)
        valueBlockOps = valueBlockOps.filterNot { it.sector == sector && it.block == block } + op
    }

    fun removeValueBlockOp(index: Int) {
        valueBlockOps = valueBlockOps.filterIndexed { i, _ -> i != index }
    }

    fun clearImportFeedback() {
        importFeedback = null
    }

    fun dismissPendingMctImport() {
        pendingMctImport = null
    }

    /**
     * Parse a standard MCT dump (.txt/.mct) or .keys file and stage a preview for user confirmation.
     */
    fun importFromMctFile(uri: Uri) {
        viewModelScope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching {
                    getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
                        stream.bufferedReader().readText()
                    }
                }.getOrNull()
            }
            if (content.isNullOrBlank()) {
                importFeedback = "Impossibile leggere il file selezionato."
                return@launch
            }
            when (val parsed = withContext(Dispatchers.Default) { MctDumpParser.parse(content) }) {
                is MctParseResult.Error -> importFeedback = parsed.message
                is MctParseResult.Dump,
                is MctParseResult.KeyFile -> pendingMctImport = parsed
            }
        }
    }

    /**
     * Apply a previously parsed MCT dump or .keys file after user confirmation.
     */
    fun applyPendingMctImport(skipZeroBlocks: Boolean = true, autoAdjustTagType: Boolean = true) {
        val pending = pendingMctImport ?: return
        pendingMctImport = null

        when (pending) {
            is MctParseResult.Dump -> {
                if (autoAdjustTagType && pending.suggestedTagType.sectorCount > tagType.sectorCount) {
                    tagType = pending.suggestedTagType
                }
                val maxSector = tagType.sectorCount - 1
                var addedKeys = 0
                for (key in pending.keys) {
                    if (key.sector in 0..maxSector &&
                        sectorKeys.none { it.sector == key.sector && it.keyA == key.keyA && it.keyB == key.keyB }
                    ) {
                        sectorKeys = sectorKeys + key
                        addedKeys++
                    }
                }
                val blocksToImport = if (skipZeroBlocks) pending.nonZeroBlocks else pending.allBlocks
                var addedBlocks = 0
                for (entry in blocksToImport) {
                    if (entry.sector in 0..maxSector) {
                        addWriteBlock(entry.sector, entry.block, entry.data)
                        addedBlocks++
                    }
                }
                if (addedBlocks > 0 && writeMode !in listOf(WriteMode.SELECTIVE_BLOCKS, WriteMode.FULL_DUMP)) {
                    writeMode = WriteMode.SELECTIVE_BLOCKS
                }
                importFeedback = "Import MCT applicato: $addedKeys chiavi e $addedBlocks blocchi."
            }
            is MctParseResult.KeyFile -> {
                val targetSectors = (writeBlocks.map { it.sector } + valueBlockOps.map { it.sector })
                    .filter { it in 0 until tagType.sectorCount }
                    .distinct()
                    .ifEmpty { listOf(0) }
                var added = 0
                for (hex in pending.keysHex) {
                    for (s in targetSectors) {
                        if (sectorKeys.none { it.sector == s && it.keyA == hex && it.keyB == hex }) {
                            sectorKeys = sectorKeys + SectorKey(s, keyA = hex, keyB = hex, label = "KeyFile")
                            added++
                        }
                    }
                }
                val truncNote = if (pending.truncatedCount > 0) " (${pending.truncatedCount} chiavi oltre il limite ignorate)" else ""
                importFeedback = "Importate $added voci chiave da .keys$truncNote."
            }
            is MctParseResult.Error -> Unit
        }
    }

    /**
     * Save the vendor (create or update).
     */
    fun saveVendor() {
        if (name.isBlank()) return

        viewModelScope.launch {
            isLoading = true
            try {
                val isValueMode = writeMode == WriteMode.VALUE_BLOCK_INCREMENT ||
                    writeMode == WriteMode.VALUE_BLOCK_DECREMENT
                val payload = preservedPayload.copy(
                    writeMode = writeMode,
                    blocks = if (isValueMode) emptyList() else writeBlocks,
                    valueBlockOps = if (isValueMode) valueBlockOps else emptyList()
                )

                val isEdit = editingVendorId != null
                val entity = VendorEntity(
                    id = editingVendorId ?: UUID.randomUUID().toString(),
                    name = name.trim(),
                    subtitle = subtitle.trim().ifBlank { null },
                    notes = notes.trim().ifBlank { null },
                    iconUri = iconUri,
                    category = category,
                    tagType = tagType,
                    keysJson = repository.serializeKeys(sectorKeys),
                    payloadJson = repository.serializePayload(payload),
                    createdAt = if (isEdit) originalCreatedAt else System.currentTimeMillis(),
                    lastWriteResult = if (isEdit) originalWriteResult else WriteResult.NEVER_USED,
                    writeCount = if (isEdit) originalWriteCount else 0,
                    sortOrder = if (isEdit) originalSortOrder else 0
                )

                repository.saveVendor(entity)
                // Commit icon lifecycle: delete replaced/removed icons, keep final iconUri
                val toDelete = pendingDeleteIcons.filter { it != iconUri }.distinct()
                pendingDeleteIcons.clear()
                stagedTempIcons.clear()
                if (toDelete.isNotEmpty()) withContext(Dispatchers.IO) {
                    toDelete.forEach { VendorIconStorage.deleteManaged(getApplication(), it) }
                }
                isSaved = true
            } catch (e: Exception) {
                importFeedback = "Errore durante il salvataggio: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                isLoading = false
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        // If user navigated away without saving, delete newly staged icons on IO thread
        if (!isSaved && !isDeleted && stagedTempIcons.isNotEmpty()) {
            val ctx = getApplication<Application>()
            val orphans = stagedTempIcons.toList()
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                orphans.forEach { VendorIconStorage.deleteManaged(ctx, it) }
            }
        }
    }

    fun deleteVendor() {
        val id = editingVendorId ?: return
        viewModelScope.launch {
            isLoading = true
            try {
                repository.deleteVendor(id)
                // Clean up current, replaced, and staged icon files from internal storage
                val allIcons = (listOfNotNull(iconUri) + pendingDeleteIcons + stagedTempIcons).distinct()
                pendingDeleteIcons.clear()
                stagedTempIcons.clear()
                if (allIcons.isNotEmpty()) withContext(Dispatchers.IO) {
                    allIcons.forEach { VendorIconStorage.deleteManaged(getApplication(), it) }
                }
                isDeleted = true
            } catch (e: Exception) {
                importFeedback = "Errore durante l'eliminazione: ${e.localizedMessage ?: e.javaClass.simpleName}"
            } finally {
                isLoading = false
            }
        }
    }
}
