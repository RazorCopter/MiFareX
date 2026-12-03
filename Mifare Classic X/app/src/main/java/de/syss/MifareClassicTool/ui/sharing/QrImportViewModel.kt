package de.syss.MifareClassicTool.ui.sharing

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.syss.MifareClassicTool.data.model.VendorEntity
import de.syss.MifareClassicTool.data.model.WriteResult
import de.syss.MifareClassicTool.data.repository.VendorRepository
import de.syss.MifareClassicTool.domain.nfc.PayloadSafetyValidator
import de.syss.MifareClassicTool.domain.nfc.PayloadValidationResult
import kotlinx.coroutines.launch
import java.util.UUID

class QrImportViewModel(app: Application) : AndroidViewModel(app) {

    private val vendorRepository = VendorRepository(app)

    fun importVendor(vendor: VendorEntity, onSuccess: () -> Unit, onError: (String) -> Unit) {
        viewModelScope.launch {
            try {
                if (vendor.name.isBlank()) {
                    onError("Il profilo QR non contiene un nome valido")
                    return@launch
                }
                val config = vendorRepository.entityToConfig(vendor)
                val validation = PayloadSafetyValidator.validate(config.payload, config.tagType)
                if (validation is PayloadValidationResult.Invalid) {
                    val reasons = validation.violations.joinToString { it.description() }
                    onError("Payload QR non sicuro: $reasons")
                    return@launch
                }
                val now = System.currentTimeMillis()
                val vendorToSave = vendor.copy(
                    id = UUID.randomUUID().toString(),
                    name = vendor.name.trim(),
                    iconUri = null, // Local device icon paths are not portable across devices
                    createdAt = now,
                    updatedAt = now,
                    lastWriteResult = WriteResult.NEVER_USED,
                    writeCount = 0,
                    sortOrder = 0
                )
                vendorRepository.saveVendor(vendorToSave)
                onSuccess()
            } catch (e: Exception) {
                e.printStackTrace()
                onError(e.message ?: "Errore nell'importazione del vendor")
            }
        }
    }
}
