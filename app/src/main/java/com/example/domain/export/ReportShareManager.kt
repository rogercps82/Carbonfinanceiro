package com.example.domain.export

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Manages scoped temporary export storage and secure Android Sharesheet sharing via FileProvider.
 *
 * Security & Play Policy guarantees:
 * - Zero broad storage permissions requested (uses app-private cacheDir/exports/).
 * - Exposes only temporary export files through FileProvider content:// URIs.
 * - Grants temporary FLAG_GRANT_READ_URI_PERMISSION only for the shared URI.
 * - Gracefully handles missing compatible apps or IO/security failures without crashing.
 */
object ReportShareManager {

    private const val EXPORTS_SUBDIR = "exports"
    private const val RETENTION_MILLIS = 24L * 60L * 60L * 1000L // Keep recent exports accessible for 24h

    fun resolveExportDirectory(context: Context, nowMillis: Long = System.currentTimeMillis()): File {
        val dir = File(context.cacheDir, EXPORTS_SUBDIR)
        if (!dir.exists()) {
            dir.mkdirs()
        }
        cleanupStaleFiles(dir, nowMillis)
        return dir
    }

    internal fun cleanupStaleFiles(dir: File, nowMillis: Long = System.currentTimeMillis()): Int {
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        files.forEach { file ->
            if (file.isFile && (nowMillis - file.lastModified()) > RETENTION_MILLIS) {
                if (file.delete()) deleted++
            }
        }
        return deleted
    }

    fun resolveAuthority(packageName: String): String = "$packageName.fileprovider"

    fun buildShareIntent(
        uri: Uri,
        artifact: ExportArtifact,
        chooserTitle: String = "Compartilhar relatório VexFin"
    ): Intent {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = artifact.format.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "VexFin • ${artifact.title}")
            putExtra(
                Intent.EXTRA_TEXT,
                "Relatório financeiro VexFin (${artifact.format.labelPt}): ${artifact.title} — ${artifact.summaryDetail}."
            )
            clipData = ClipData.newRawUri(artifact.fileName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun shareArtifact(
        context: Context,
        artifact: ExportArtifact
    ): ShareOutcome {
        if (!artifact.file.exists() || artifact.file.length() <= 0L) {
            return ShareOutcome.Error("Arquivo de exportação indisponível. Gere o relatório novamente.")
        }
        return try {
            val authority = resolveAuthority(context.packageName)
            val contentUri = FileProvider.getUriForFile(context, authority, artifact.file)
            val chooserIntent = buildShareIntent(contentUri, artifact).apply {
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            val pm = context.packageManager
            val hasHandler = pm.queryIntentActivities(chooserIntent, 0).isNotEmpty()
            if (!hasHandler) {
                ShareOutcome.NoCompatibleApp("Nenhum aplicativo compatível encontrado para compartilhar arquivos ${artifact.format.labelPt}.")
            } else {
                context.startActivity(chooserIntent)
                ShareOutcome.Launched
            }
        } catch (e: ActivityNotFoundException) {
            ShareOutcome.NoCompatibleApp("Nenhum aplicativo compatível disponível para receber este arquivo ${artifact.format.labelPt}.")
        } catch (e: IllegalArgumentException) {
            ShareOutcome.Error("Falha ao gerar URI segura para compartilhamento (${e.message ?: "FileProvider"}). ")
        } catch (e: SecurityException) {
            ShareOutcome.Error("Permissão negada ao iniciar compartilhamento seguro.")
        } catch (e: Exception) {
            ShareOutcome.Error("Não foi possível compartilhar o arquivo: ${e.message ?: "erro inesperado"}.")
        }
    }
}
