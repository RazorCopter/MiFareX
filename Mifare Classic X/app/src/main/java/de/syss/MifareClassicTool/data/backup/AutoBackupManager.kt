package de.syss.MifareClassicTool.data.backup

import android.content.Context
import de.syss.MifareClassicTool.data.repository.VendorRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages automatic JSON backups of vendor configurations and UID mappings
 * in app-private storage (filesDir/auto_backups) using the standard
 * VendorExportBundle format so backups are always directly importable.
 *
 * Keeps a maximum of [MAX_BACKUPS] files and only triggers if at least
 * [MIN_INTERVAL_MS] have elapsed since the last backup.
 */
object AutoBackupManager {

    private const val PREFS_KEY_LAST_BACKUP = "last_auto_backup"
    private const val MIN_INTERVAL_MS = 24 * 60 * 60 * 1000L // 24 hours
    private const val MAX_BACKUPS = 5
    private const val BACKUP_DIR_NAME = "auto_backups"
    private const val BACKUP_PREFIX = "MiFareX_backup_"
    private const val BACKUP_SUFFIX = ".json"

    fun backupDirectory(context: Context): File =
        File(context.filesDir, BACKUP_DIR_NAME).also { it.mkdirs() }

    fun listBackups(context: Context): List<File> =
        backupDirectory(context).listFiles { _, name ->
            name.startsWith(BACKUP_PREFIX) && name.endsWith(BACKUP_SUFFIX)
        }?.sortedByDescending { it.lastModified() } ?: emptyList()

    /**
     * Run the auto-backup if enough time has passed since the last one.
     * Should be called from Activity.onResume().
     */
    suspend fun runIfNeeded(context: Context) = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("mfarex_prefs", Context.MODE_PRIVATE)
        val lastBackup = prefs.getLong(PREFS_KEY_LAST_BACKUP, 0)
        val now = System.currentTimeMillis()
        if (now - lastBackup < MIN_INTERVAL_MS) return@withContext

        try {
            val repo = VendorRepository(context)
            if (repo.getVendorCount() == 0) return@withContext

            val jsonStr = repo.exportAllToJson()
            val backupsDir = backupDirectory(context)
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
            val backupFile = File(backupsDir, "$BACKUP_PREFIX$timestamp$BACKUP_SUFFIX")
            backupFile.writeText(jsonStr, Charsets.UTF_8)

            // Trim old backups
            val backups = listBackups(context)
            if (backups.size > MAX_BACKUPS) {
                backups.drop(MAX_BACKUPS).forEach { it.delete() }
            }

            prefs.edit().putLong(PREFS_KEY_LAST_BACKUP, now).apply()
        } catch (_: Exception) {
            // Backup is best-effort; don't crash the app
        }
    }
}
