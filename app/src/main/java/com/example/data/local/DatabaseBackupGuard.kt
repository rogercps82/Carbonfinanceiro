package com.example.data.local

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Creates and validates a recoverable binary SQLite backup inside VexFin's private storage
 * immediately before a Room schema migration executes.
 *
 * Strictly isolated to VexFin local database recovery; never touches AUTOVEX PORTABLE_SAF v10
 * or external backup timestamps.
 */
object DatabaseBackupGuard {

    private const val SQLITE_HEADER_PREFIX = "SQLite format 3\u0000"
    private const val BACKUP_SUBDIR = "db_pre_migration_backups"

    data class BackupVerificationResult(
        val created: Boolean,
        val backupFile: File? = null,
        val sha256Hex: String? = null,
        val reason: String
    )

    fun createPreMigrationBackupIfNeeded(
        context: Context,
        dbName: String,
        targetVersion: Int
    ): BackupVerificationResult {
        val dbFile = context.getDatabasePath(dbName)
        val backupDir = File(context.filesDir, BACKUP_SUBDIR)
        return createVerifiedBackup(
            sourceDbFile = dbFile,
            backupDir = backupDir,
            targetVersion = targetVersion
        )
    }

    /**
     * Pure file-level backup & verification helper so JVM unit tests can test real backup
     * creation, SHA-256 verification, SQLite header checks, and restoration.
     */
    fun createVerifiedBackup(
        sourceDbFile: File,
        backupDir: File,
        targetVersion: Int,
        timestampMillis: Long = System.currentTimeMillis()
    ): BackupVerificationResult {
        if (!sourceDbFile.exists() || sourceDbFile.length() == 0L) {
            return BackupVerificationResult(
                created = false,
                reason = "Banco inicial ainda não criado; backup pré-migração dispensado."
            )
        }
        val currentVersion = readSqliteUserVersion(sourceDbFile)
        if (currentVersion != null && currentVersion >= targetVersion) {
            return BackupVerificationResult(
                created = false,
                reason = "Banco já está na versão v$currentVersion (>= v$targetVersion)."
            )
        }
        if (!backupDir.exists()) backupDir.mkdirs()

        val markerName = "${sourceDbFile.nameWithoutExtension}_pre_v${targetVersion}_$timestampMillis.db"
        val backupFile = File(backupDir, markerName)

        copyFile(sourceDbFile, backupFile)
        // Preserve companion WAL/SHM files if present for full binary recoverability
        val walFile = File("${sourceDbFile.path}-wal")
        if (walFile.exists()) copyFile(walFile, File("${backupFile.path}-wal"))
        val shmFile = File("${sourceDbFile.path}-shm")
        if (shmFile.exists()) copyFile(shmFile, File("${backupFile.path}-shm"))

        val srcSha = sha256Hex(sourceDbFile)
        val dstSha = sha256Hex(backupFile)
        val validHeader = hasSqliteHeader(backupFile)

        if (!validHeader || srcSha != dstSha) {
            backupFile.delete()
            return BackupVerificationResult(
                created = false,
                reason = "Falha na verificação de integridade do backup pré-migração."
            )
        }

        // Write companion checksum file for offline verification
        File(backupDir, "$markerName.sha256").writeText(dstSha)

        return BackupVerificationResult(
            created = true,
            backupFile = backupFile,
            sha256Hex = dstSha,
            reason = "Backup pré-migração verificado (SHA-256 validado) antes da atualização para v$targetVersion."
        )
    }

    fun restoreBackup(backupFile: File, targetDbFile: File): Boolean {
        if (!backupFile.exists() || !hasSqliteHeader(backupFile)) return false
        val expectedShaFile = File("${backupFile.path}.sha256")
        if (expectedShaFile.exists()) {
            val expected = expectedShaFile.readText().trim()
            if (sha256Hex(backupFile) != expected) return false
        }
        copyFile(backupFile, targetDbFile)
        return sha256Hex(backupFile) == sha256Hex(targetDbFile)
    }

    internal fun hasSqliteHeader(file: File): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        val header = ByteArray(16)
        FileInputStream(file).use { input ->
            if (input.read(header) < 16) return false
        }
        return String(header, Charsets.ISO_8859_1) == SQLITE_HEADER_PREFIX
    }

    /**
     * Reads SQLite PRAGMA user_version directly from database header bytes 60..63 (big-endian int32).
     */
    internal fun readSqliteUserVersion(file: File): Int? {
        if (!file.exists() || file.length() < 64L) return null
        val header = ByteArray(64)
        FileInputStream(file).use { input ->
            if (input.read(header) < 64) return null
        }
        if (String(header, 0, 16, Charsets.ISO_8859_1) != SQLITE_HEADER_PREFIX) return null
        return ((header[60].toInt() and 0xFF) shl 24) or
            ((header[61].toInt() and 0xFF) shl 16) or
            ((header[62].toInt() and 0xFF) shl 8) or
            (header[63].toInt() and 0xFF)
    }

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    output.write(buf, 0, n)
                }
                output.fd.sync()
            }
        }
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
