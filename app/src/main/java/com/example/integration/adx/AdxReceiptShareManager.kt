package com.example.integration.adx

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.example.domain.export.ShareOutcome
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated manager for exporting and sharing signed ADX 1.0 Receipt files (.adxreceipt.json)
 * back to AUTOVEX 2.0 via Android Sharesheet + FileProvider.
 *
 * Strictly isolated from financial PDF/CSV report sharing (uses cacheDir/adx_receipts/).
 */
object AdxReceiptShareManager {

    private const val RECEIPTS_SUBDIR = "adx_receipts"
    private const val MIME_ADX_RECEIPT = "application/json"
    private const val RETENTION_MILLIS = 72L * 60L * 60L * 1000L

    data class ReceiptExportFile(
        val file: File,
        val fileName: String,
        val sizeBytes: Long
    )

    fun resolveReceiptDirectory(context: Context, nowMillis: Long = System.currentTimeMillis()): File {
        val dir = File(context.cacheDir, RECEIPTS_SUBDIR)
        if (!dir.exists()) dir.mkdirs()
        cleanupStaleReceipts(dir, nowMillis)
        return dir
    }

    internal fun cleanupStaleReceipts(dir: File, nowMillis: Long = System.currentTimeMillis()): Int {
        val files = dir.listFiles() ?: return 0
        var removed = 0
        files.forEach { f ->
            if (f.isFile && (nowMillis - f.lastModified()) > RETENTION_MILLIS) {
                if (f.delete()) removed++
            }
        }
        return removed
    }

    fun writeReceiptFile(receipt: AdxReceiptV1, outputDir: File): ReceiptExportFile {
        if (!outputDir.exists()) outputDir.mkdirs()
        val safePkg = receipt.packageId.lowercase(Locale.US).replace(Regex("[^a-z0-9_-]+"), "_")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(receipt.processedAtMillis))
        val fileName = "VexFin_Receipt_${safePkg}_${stamp}.adxreceipt.json"
        val file = File(outputDir, fileName)
        val canonicalJson = receipt.toCanonicalJson(includeSignature = true)
        FileOutputStream(file).use { out ->
            out.write(canonicalJson.toByteArray(StandardCharsets.UTF_8))
            out.flush()
        }
        return ReceiptExportFile(file = file, fileName = fileName, sizeBytes = file.length())
    }

    fun shareReceipt(context: Context, receipt: AdxReceiptV1): ShareOutcome {
        return try {
            val dir = resolveReceiptDirectory(context)
            val exported = writeReceiptFile(receipt, dir)
            val authority = "${context.packageName}.fileprovider"
            val uri = FileProvider.getUriForFile(context, authority, exported.file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = MIME_ADX_RECEIPT
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "VexFin ADX Receipt • ${receipt.packageId}")
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Recibo autenticado ADX 1.0 (VexFin -> AUTOVEX 2.0) | Pacote: ${receipt.packageId} | Status: ${receipt.overallStatus.name} | Cursor: ${receipt.confirmedCursor ?: "N/A"}"
                )
                clipData = ClipData.newRawUri(exported.fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Devolver ADX Receipt ao AUTOVEX").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val hasHandler = context.packageManager.queryIntentActivities(chooser, 0).isNotEmpty()
            if (!hasHandler) {
                ShareOutcome.NoCompatibleApp("Nenhum aplicativo compatível encontrado para compartilhar o recibo ADX.")
            } else {
                context.startActivity(chooser)
                ShareOutcome.Launched
            }
        } catch (e: ActivityNotFoundException) {
            ShareOutcome.NoCompatibleApp("Nenhum aplicativo compatível disponível para receber o recibo ADX.")
        } catch (e: Exception) {
            ShareOutcome.Error("Falha ao compartilhar recibo ADX: ${e.message ?: "erro inesperado"}.")
        }
    }
}
