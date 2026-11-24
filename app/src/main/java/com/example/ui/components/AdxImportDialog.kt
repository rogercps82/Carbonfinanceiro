package com.example.ui.components

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.integration.adx.AdxAuthenticityStatus
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxDiagnosticPreview
import com.example.integration.adx.AdxReceiptItemOutcomeV1
import com.example.integration.adx.AdxReceiptStatusV1
import com.example.integration.adx.AdxReceiptV1
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle

/**
 * Interactive ADX 1.0 Receiver Import Dialog:
 * Shows pre-import diagnostic, SHA-256 & ECDSA P-256 verification status, Dry-Run preview,
 * conflict/rejection drill-down, explicit confirmation button, post-import result,
 * and signed ADX Receipt sharing action.
 */
@Composable
fun AdxImportDialog(
    preview: AdxDiagnosticPreview?,
    committedReceipt: AdxReceiptV1?,
    isBusy: Boolean,
    statusMessage: String?,
    isError: Boolean,
    onDismiss: () -> Unit,
    onConfirmImport: () -> Unit,
    onShareReceipt: (AdxReceiptV1) -> Unit
) {
    val colors = LocalVexFinColors.current
    var showIssueDetails by remember { mutableStateOf(false) }

    Dialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        MetallicSteelCard(
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .heightIn(max = 720.dp)
                .testTag("adx_import_dialog"),
            cornerRadius = 22.dp,
            accent = when {
                committedReceipt?.overallStatus == AdxReceiptStatusV1.ACCEPTED -> SteelAccent.EMERALD
                committedReceipt?.overallStatus == AdxReceiptStatusV1.PARTIAL_ACK -> SteelAccent.AMBER
                preview?.canConfirmImport == false && committedReceipt == null -> SteelAccent.CRIMSON
                else -> SteelAccent.CYAN
            },
            contentPadding = PaddingValues(18.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = if (committedReceipt != null) "IMPORTAÇÃO ADX 1.0 CONCLUÍDA" else "DIAGNÓSTICO & DRY-RUN ADX 1.0",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = preview?.sourceFileName ?: committedReceipt?.packageId ?: "Pacote ADX",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1
                        )
                    }
                    IconButton(
                        onClick = { if (!isBusy) onDismiss() },
                        enabled = !isBusy,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("adx_import_close_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Fechar importação ADX",
                            tint = colors.steelHighlight
                        )
                    }
                }

                if (isBusy) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        accent = SteelAccent.CYAN,
                        contentPadding = PaddingValues(14.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.4.dp,
                                color = colors.telemetryCyan
                            )
                            EngravedLabel(
                                text = "Processando validação criptográfica e regras financeiras...",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textPrimary
                            )
                        }
                    }
                }

                // Package Metadata & Security Badges
                preview?.parsedPackage?.let { pkg ->
                    val distinctEntities = pkg.entities.map { it.entityType }.distinct().size
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        accent = if (pkg.isCryptographicallyValid) SteelAccent.CYAN else SteelAccent.CRIMSON,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            EngravedLabel(
                                text = "ENVELOPE E INTEGRIDADE CRIPTOGRÁFICA",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.telemetryCyan
                            )
                            JustifiedKeyValueRow("Origem", pkg.manifest.sourceApp, valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow("Protocolo / Perfil", "ADX ${pkg.manifest.protocolVersion} • ${pkg.manifest.profile}", valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow("Sincronização", pkg.manifest.syncType.name, valueTone = FinancialTone.TELEMETRY)
                            JustifiedKeyValueRow("Pacote ID", pkg.manifest.packageId, valueStyle = NumericCompactStyle, valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow("Entidades / Registros", "$distinctEntities entidade(s) • ${pkg.entities.size} registro(s)", valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow("Anexos / Exclusões", "${pkg.attachments.size} anexo(s) • ${pkg.tombstones.size} tombstone(s)", valueTone = FinancialTone.NEUTRAL)
                            EngravedDivider()
                            JustifiedKeyValueRow(
                                label = "SHA-256 (ADX_ROOT_V1)",
                                value = if (pkg.sha256Valid) "ÍNTEGRO" else "INVÁLIDO",
                                valueTone = if (pkg.sha256Valid) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                            )
                            JustifiedKeyValueRow(
                                label = "Autenticidade ECDSA P-256",
                                value = pkg.authenticityStatus.labelPt,
                                valueTone = if (pkg.authenticityStatus == AdxAuthenticityStatus.VERIFIED) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                            )
                            if (preview.isPackageReplay) {
                                JustifiedKeyValueRow(
                                    label = "Proteção Replay",
                                    value = "PACOTE JÁ IMPORTADO",
                                    valueTone = FinancialTone.WARNING
                                )
                            }
                        }
                    }
                }

                // Fatal validation errors (when rejected prior to Dry-Run)
                if (preview != null && preview.fatalErrors.isNotEmpty()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 14.dp,
                        accent = SteelAccent.CRIMSON,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.ErrorOutline,
                                    contentDescription = null,
                                    tint = colors.expenseRedBright,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                EngravedLabel(
                                    text = "PACOTE BLOQUEADO NA VALIDAÇÃO (${preview.fatalErrors.size})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.expenseRedBright
                                )
                            }
                            preview.fatalErrors.take(8).forEach { err ->
                                EngravedLabel(
                                    text = "• $err",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 3
                                )
                            }
                        }
                    }
                }

                // Dry-Run Preview OR Final Committed Result
                val activeReceipt = committedReceipt ?: preview?.dryRunReceipt
                if (activeReceipt != null) {
                    val isFinal = committedReceipt != null
                    val statusTone = when (activeReceipt.overallStatus) {
                        AdxReceiptStatusV1.ACCEPTED -> FinancialTone.POSITIVE
                        AdxReceiptStatusV1.PARTIAL_ACK, AdxReceiptStatusV1.CONFLICT_PENDING -> FinancialTone.WARNING
                        AdxReceiptStatusV1.REJECTED -> FinancialTone.NEGATIVE
                    }

                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adx_receipt_summary_box"),
                        cornerRadius = 14.dp,
                        accent = if (isFinal) SteelAccent.EMERALD else SteelAccent.CYAN,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                EngravedLabel(
                                    text = if (isFinal) "RESULTADO DEFINITIVO" else "PRÉVIA DRY-RUN (SEM GRAVAÇÃO)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isFinal) colors.incomeGreen else colors.telemetryCyan
                                )
                                EngravedText(
                                    text = activeReceipt.overallStatus.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    tone = statusTone
                                )
                            }
                            JustifiedKeyValueRow("Registros novos", "${activeReceipt.importedCount}", valueStyle = NumericCompactStyle, valueTone = FinancialTone.POSITIVE)
                            JustifiedKeyValueRow("Atualizações", "${activeReceipt.updatedCount}", valueStyle = NumericCompactStyle, valueTone = FinancialTone.TELEMETRY)
                            JustifiedKeyValueRow("Duplicidades ignoradas", "${activeReceipt.duplicateCount}", valueStyle = NumericCompactStyle, valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow("Exclusões (tombstones)", "${activeReceipt.deletedCount}", valueStyle = NumericCompactStyle, valueTone = FinancialTone.WARNING)
                            JustifiedKeyValueRow(
                                "Conflitos",
                                "${activeReceipt.conflictCount}",
                                valueStyle = NumericCompactStyle,
                                valueTone = if (activeReceipt.conflictCount > 0) FinancialTone.WARNING else FinancialTone.NEUTRAL
                            )
                            JustifiedKeyValueRow(
                                "Rejeitados",
                                "${activeReceipt.rejectedCount}",
                                valueStyle = NumericCompactStyle,
                                valueTone = if (activeReceipt.rejectedCount > 0) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL
                            )
                            JustifiedKeyValueRow("Anexos vinculados", "${activeReceipt.attachmentsImportedCount}", valueStyle = NumericCompactStyle, valueTone = FinancialTone.NEUTRAL)
                            JustifiedKeyValueRow(
                                "Cursor confirmado",
                                activeReceipt.confirmedCursor ?: "Não avançado (lacuna/bloqueio)",
                                valueStyle = NumericCompactStyle,
                                valueTone = if (activeReceipt.confirmedCursor != null) FinancialTone.TELEMETRY else FinancialTone.WARNING
                            )
                        }
                    }

                    // Expandable Conflicts & Rejections Details
                    val issues = activeReceipt.itemConfirmations.filter {
                        it.outcome == AdxReceiptItemOutcomeV1.CONFLICT || it.outcome == AdxReceiptItemOutcomeV1.REJECTED
                    }
                    if (issues.isNotEmpty()) {
                        DebossedWellBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { showIssueDetails = !showIssueDetails },
                            cornerRadius = 12.dp,
                            accent = SteelAccent.AMBER,
                            contentPadding = PaddingValues(10.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.Warning,
                                            contentDescription = null,
                                            tint = colors.warningAmber,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        EngravedLabel(
                                            text = "DETALHES DE CONFLITOS / REJEIÇÕES (${issues.size})",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.warningAmber
                                        )
                                    }
                                    EngravedLabel(
                                        text = if (showIssueDetails) "Ocultar" else "Ver detalhes",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.telemetryCyan
                                    )
                                }
                                if (showIssueDetails) {
                                    issues.take(15).forEach { item ->
                                        EngravedLabel(
                                            text = "• [${item.outcome.name}] ${item.entityType} (${item.syncUuid.take(8)}…): ${item.reason}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textPrimary,
                                            maxLines = 3
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Inline Feedback Banner
                if (!statusMessage.isNullOrBlank()) {
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        accent = if (isError) SteelAccent.CRIMSON else SteelAccent.EMERALD,
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (isError) Icons.Default.ErrorOutline else Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = if (isError) colors.expenseRedBright else colors.incomeGreen,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            EngravedLabel(
                                text = statusMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isError) colors.expenseRedBright else colors.textPrimary,
                                maxLines = 3
                            )
                        }
                    }
                }

                EngravedDivider()

                // Action Buttons
                if (committedReceipt != null) {
                    MetallicButton(
                        text = "Exportar e Compartilhar ADX Receipt",
                        icon = Icons.Default.Share,
                        tone = FinancialTone.POSITIVE,
                        enabled = !isBusy,
                        onClick = { onShareReceipt(committedReceipt) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("adx_share_receipt_btn")
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetallicButton(
                            text = "Cancelar",
                            tone = FinancialTone.NEUTRAL,
                            enabled = !isBusy,
                            onClick = onDismiss,
                            modifier = Modifier.weight(0.9f)
                        )
                        MetallicButton(
                            text = "Confirmar Importação",
                            icon = Icons.Default.VerifiedUser,
                            tone = FinancialTone.POSITIVE,
                            enabled = !isBusy && (preview?.canConfirmImport == true),
                            onClick = onConfirmImport,
                            modifier = Modifier
                                .weight(1.3f)
                                .testTag("adx_confirm_import_btn")
                        )
                    }
                }
            }
        }
    }
}

/**
 * Offline cryptographic pairing dialog:
 * Displays VexFin's Android Keystore ECDSA P-256 public key for AUTOVEX receipt verification,
 * and allows registering AUTOVEX 2.0's trusted ECDSA P-256 public key (Base64/PEM).
 */
@Composable
fun AdxTrustPairingDialog(
    vexFinPublicKeyBase64: String,
    vexFinFingerprint: String,
    vexFinFullFingerprintSha256: String = "",
    vexFinPublicKeyPem: String = "",
    vexFinIdentityShareText: String = "",
    trustedAutovexFingerprint: String?,
    onDismiss: () -> Unit,
    onSaveAutovexPublicKey: (String) -> Unit
) {
    val colors = LocalVexFinColors.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var autovexKeyInput by remember { mutableStateOf("") }
    var copiedPubkeyNotice by remember { mutableStateOf(false) }
    var copiedFpNotice by remember { mutableStateOf(false) }

    val displayFingerprint = if (vexFinFullFingerprintSha256.isNotBlank()) {
        vexFinFullFingerprintSha256
    } else if (vexFinPublicKeyBase64.isNotBlank()) {
        try {
            val pub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(vexFinPublicKeyBase64)
            AdxCryptoSecurity.formattedPublicKeyFingerprintSha256(pub)
        } catch (_: Exception) {
            vexFinFingerprint
        }
    } else {
        vexFinFingerprint
    }

    val displayShareText = if (vexFinIdentityShareText.isNotBlank()) {
        vexFinIdentityShareText
    } else if (vexFinPublicKeyBase64.isNotBlank()) {
        try {
            val pub = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(vexFinPublicKeyBase64)
            AdxCryptoSecurity.formatIdentityShareText("VexFin", pub)
        } catch (_: Exception) {
            "=== IDENTIDADE CRIPTOGRÁFICA VEXFIN (ADX 1.0) ===\nDispositivo/Aplicativo: VexFin\nAlgoritmo: ECDSA P-256 (secp256r1)\nFingerprint SHA-256:\n$displayFingerprint\n\nChave Pública (SPKI Base64):\n$vexFinPublicKeyBase64"
        }
    } else {
        "=== IDENTIDADE CRIPTOGRÁFICA VEXFIN (ADX 1.0) ===\nDispositivo/Aplicativo: VexFin\nAlgoritmo: ECDSA P-256 (secp256r1)\nFingerprint SHA-256:\n$displayFingerprint"
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        MetallicSteelCard(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .testTag("adx_trust_pairing_dialog"),
            cornerRadius = 22.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(18.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = "SEGURANÇA CRIPTOGRÁFICA • ECDSA P-256",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = "Pareamento de Chaves ADX",
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Fechar", tint = colors.steelHighlight)
                    }
                }

                // SEÇÃO: IDENTIDADE CRIPTOGRÁFICA VEXFIN
                DebossedWellBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vexfin_crypto_identity_section"),
                    cornerRadius = 14.dp,
                    accent = SteelAccent.CYAN,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EngravedLabel(
                            text = "IDENTIDADE CRIPTOGRÁFICA VEXFIN",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )

                        JustifiedKeyValueRow(
                            label = "Dispositivo / Aplicativo",
                            value = "VexFin",
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEUTRAL
                        )

                        JustifiedKeyValueRow(
                            label = "Algoritmo",
                            value = "ECDSA P-256",
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.TELEMETRY
                        )

                        // Fingerprint SHA-256 em hexadecimal com separadores
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            EngravedLabel(
                                text = "FINGERPRINT SHA-256 (HEXADECIMAL)",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.steelHighlight
                            )
                            SelectionContainer {
                                Text(
                                    text = displayFingerprint.ifBlank { "Não inicializado" },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold
                                    ),
                                    color = colors.telemetryCyan,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("vexfin_fingerprint_text")
                                )
                            }
                        }

                        // Chave pública em SPKI Base64
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            EngravedLabel(
                                text = "CHAVE PÚBLICA (SPKI BASE64)",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.steelHighlight
                            )
                            SelectionContainer {
                                Text(
                                    text = vexFinPublicKeyBase64.ifBlank { "Chave indisponível" },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 4,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("vexfin_pubkey_spki_base64_text")
                                )
                            }
                        }

                        EngravedLabel(
                            text = "Cadastre este fingerprint e chave pública no transmissor AUTOVEX 2.0 para autenticar os recibos assinados pelo VexFin.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textMuted,
                            maxLines = 3
                        )

                        // Botões de ação solicitados
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MetallicButton(
                                text = if (copiedPubkeyNotice) "Copiada!" else "Copiar Chave Pública",
                                icon = Icons.Default.Key,
                                tone = FinancialTone.TELEMETRY,
                                onClick = {
                                    clipboard.setText(AnnotatedString(vexFinPublicKeyBase64))
                                    copiedPubkeyNotice = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_copy_vexfin_pubkey")
                            )

                            MetallicButton(
                                text = if (copiedFpNotice) "Copiado!" else "Copiar Fingerprint",
                                icon = Icons.Default.Fingerprint,
                                tone = FinancialTone.TELEMETRY,
                                onClick = {
                                    clipboard.setText(AnnotatedString(displayFingerprint))
                                    copiedFpNotice = true
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("btn_copy_vexfin_fingerprint")
                            )
                        }

                        // Botão COMPARTILHAR IDENTIDADE
                        MetallicButton(
                            text = "Compartilhar Identidade",
                            icon = Icons.Default.Share,
                            tone = FinancialTone.POSITIVE,
                            onClick = {
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    putExtra(Intent.EXTRA_TEXT, displayShareText)
                                    putExtra(Intent.EXTRA_TITLE, "Identidade Criptográfica VexFin (ADX 1.0)")
                                    putExtra(Intent.EXTRA_SUBJECT, "Identidade Criptográfica VexFin - ECDSA P-256")
                                    type = "text/plain"
                                }
                                val shareIntent = Intent.createChooser(sendIntent, "Compartilhar Identidade VexFin via:")
                                shareIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(shareIntent)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("btn_share_vexfin_identity")
                        )
                    }
                }

                // AUTOVEX Trusted Public Key registration
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 14.dp,
                    accent = if (trustedAutovexFingerprint != null) SteelAccent.EMERALD else SteelAccent.AMBER,
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EngravedLabel(
                            text = "CHAVE PÚBLICA CONFIÁVEL DO AUTOVEX 2.0",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (trustedAutovexFingerprint != null) colors.incomeGreen else colors.warningAmber
                        )
                        JustifiedKeyValueRow(
                            label = "Status do Pareamento",
                            value = trustedAutovexFingerprint?.let { "PAREADA ($it)" } ?: "NÃO PAREADA",
                            valueStyle = NumericCompactStyle,
                            valueTone = if (trustedAutovexFingerprint != null) FinancialTone.POSITIVE else FinancialTone.WARNING
                        )
                        OutlinedTextField(
                            value = autovexKeyInput,
                            onValueChange = { autovexKeyInput = it },
                            label = { Text("Chave Pública ECDSA P-256 (Base64 ou PEM)") },
                            minLines = 3,
                            maxLines = 5,
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.telemetryCyan,
                                unfocusedBorderColor = colors.steelHighlight.copy(alpha = 0.45f),
                                focusedTextColor = colors.textPrimary,
                                unfocusedTextColor = colors.textPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("adx_autovex_pubkey_input")
                        )
                        MetallicButton(
                            text = "Salvar Chave Confiável AUTOVEX",
                            icon = Icons.Default.VerifiedUser,
                            tone = FinancialTone.POSITIVE,
                            enabled = autovexKeyInput.isNotBlank(),
                            onClick = {
                                onSaveAutovexPublicKey(autovexKeyInput.trim())
                                onDismiss()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("adx_save_pubkey_btn")
                        )
                    }
                }
            }
        }
    }
}
