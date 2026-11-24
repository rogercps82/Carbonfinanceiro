package com.example.domain.export

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import kotlin.math.max
import kotlin.math.min

/**
 * Pluggable PDF binary renderer backend:
 * - Production Android runtime uses [AndroidPdfDocumentBackend] (Skia Canvas + full UTF-8 PT-BR typography + vector graphics).
 * - Pure JVM unit tests can inject [JvmPdf14Backend] to validate actual %PDF-1.4 file generation and multi-page output.
 */
interface PdfRenderBackend {
    fun render(plan: ReportPdfLayoutEngine.PdfDocumentPlan, targetFile: File)
}

object ReportPdfExporter {

    fun exportToFile(
        context: ReportExportContext,
        sections: List<PdfReportSection>,
        outputDir: File,
        backend: PdfRenderBackend = AndroidPdfDocumentBackend
    ): ExportArtifact {
        if (!outputDir.exists()) outputDir.mkdirs()
        val plan = ReportPdfLayoutEngine.buildPlan(context, sections)
        val file = File(outputDir, plan.fileName)
        backend.render(plan, file)
        return ExportArtifact(
            file = file,
            fileName = plan.fileName,
            format = ExportFormat.PDF,
            title = plan.reportTitle,
            summaryDetail = "${plan.totalPages} página(s) • ${plan.sectionsIncluded.size} seção(ões) • Regime ${plan.regimeLabel}",
            pageCount = plan.totalPages,
            rowCount = plan.pages.sumOf { it.blocks.size },
            sizeBytes = file.length()
        )
    }
}

/**
 * Production Android PDF renderer using [android.graphics.pdf.PdfDocument] + [Canvas].
 * Designed with VexFin dark-graphite header chrome and high-contrast print-ready body typography.
 */
object AndroidPdfDocumentBackend : PdfRenderBackend {

    private val COLOR_HEADER_BG = Color.rgb(18, 22, 29)
    private val COLOR_HEADER_ACCENT = Color.rgb(56, 189, 248) // Telemetry Cyan
    private val COLOR_TEXT_DARK = Color.rgb(20, 26, 36)
    private val COLOR_TEXT_MUTED = Color.rgb(92, 103, 120)
    private val COLOR_BORDER = Color.rgb(214, 220, 229)
    private val COLOR_SURFACE_SUBTLE = Color.rgb(244, 246, 250)
    private val COLOR_STRIPE = Color.rgb(248, 250, 252)
    private val COLOR_GREEN = Color.rgb(5, 150, 105)
    private val COLOR_RED = Color.rgb(220, 38, 38)
    private val COLOR_AMBER = Color.rgb(217, 119, 6)
    private val COLOR_CYAN_DARK = Color.rgb(2, 132, 199)

    override fun render(plan: ReportPdfLayoutEngine.PdfDocumentPlan, targetFile: File) {
        val document = PdfDocument()
        try {
            plan.pages.forEach { pagePlan ->
                val pageInfo = PdfDocument.PageInfo.Builder(
                    ReportPdfLayoutEngine.PAGE_WIDTH.toInt(),
                    ReportPdfLayoutEngine.PAGE_HEIGHT.toInt(),
                    pagePlan.pageNumber
                ).create()
                val page = document.startPage(pageInfo)
                val canvas = page.canvas

                // Clean white background for crisp printing & mobile PDF readers
                canvas.drawColor(Color.WHITE)

                drawHeader(canvas, plan, pagePlan)
                pagePlan.blocks.forEach { positioned ->
                    drawBlock(canvas, positioned.topY, positioned.block)
                }
                drawFooter(canvas, plan, pagePlan)

                document.finishPage(page)
            }

            FileOutputStream(targetFile).use { out ->
                document.writeTo(out)
                out.flush()
            }
        } finally {
            document.close()
        }
    }

    private fun drawHeader(
        canvas: Canvas,
        plan: ReportPdfLayoutEngine.PdfDocumentPlan,
        pagePlan: ReportPdfLayoutEngine.PdfPagePlan
    ) {
        val headerH = if (pagePlan.isFirstPage) {
            ReportPdfLayoutEngine.HEADER_HEIGHT
        } else {
            ReportPdfLayoutEngine.CONTINUATION_HEADER_HEIGHT
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HEADER_BG }
        canvas.drawRect(0f, 0f, ReportPdfLayoutEngine.PAGE_WIDTH, headerH, bgPaint)

        val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HEADER_ACCENT }
        canvas.drawRect(0f, headerH - 3f, ReportPdfLayoutEngine.PAGE_WIDTH, headerH, accentPaint)

        val marginX = ReportPdfLayoutEngine.MARGIN_X
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_HEADER_ACCENT
            textSize = 9f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (pagePlan.isFirstPage) 15f else 11f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(203, 213, 225)
            textSize = 7.8f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        if (pagePlan.isFirstPage) {
            canvas.drawText("VEXFIN • CONTROLE FINANCEIRO GERENCIAL", marginX, 20f, brandPaint)
            canvas.drawText(ellipsize(plan.reportTitle, titlePaint, 390f), marginX, 38f, titlePaint)
            canvas.drawText(
                ellipsize("Período: ${plan.periodLabel}  |  Regime: ${plan.regimeLabel}", metaPaint, ReportPdfLayoutEngine.CONTENT_WIDTH),
                marginX,
                55f,
                metaPaint
            )
            canvas.drawText(
                ellipsize("Filtros: ${plan.filtersSummary}", metaPaint, ReportPdfLayoutEngine.CONTENT_WIDTH - 130f),
                marginX,
                69f,
                metaPaint
            )
            val rightMeta = Paint(metaPaint).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText("Gerado em ${plan.generatedAtLabel}", ReportPdfLayoutEngine.PAGE_WIDTH - marginX, 20f, rightMeta)
            canvas.drawText("Regime: ${plan.regimeLabel.uppercase()}", ReportPdfLayoutEngine.PAGE_WIDTH - marginX, 69f, rightMeta)
        } else {
            canvas.drawText("VEXFIN • ${ellipsize(plan.reportTitle, titlePaint, 310f)}", marginX, 27f, titlePaint)
            val rightMeta = Paint(metaPaint).apply { textAlign = Paint.Align.RIGHT }
            canvas.drawText(
                "${plan.periodLabel} • ${plan.regimeLabel}",
                ReportPdfLayoutEngine.PAGE_WIDTH - marginX,
                27f,
                rightMeta
            )
        }
    }

    private fun drawFooter(
        canvas: Canvas,
        plan: ReportPdfLayoutEngine.PdfDocumentPlan,
        pagePlan: ReportPdfLayoutEngine.PdfPagePlan
    ) {
        val marginX = ReportPdfLayoutEngine.MARGIN_X
        val lineY = ReportPdfLayoutEngine.PAGE_HEIGHT - ReportPdfLayoutEngine.FOOTER_HEIGHT
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            strokeWidth = 0.8f
        }
        canvas.drawLine(marginX, lineY, ReportPdfLayoutEngine.PAGE_WIDTH - marginX, lineY, linePaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 7.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        canvas.drawText(
            "VexFin • Documento gerado em ${plan.generatedAtLabel} • Regime ${plan.regimeLabel}",
            marginX,
            lineY + 15f,
            textPaint
        )
        val rightPaint = Paint(textPaint).apply {
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(
            "Página ${pagePlan.pageNumber} de ${pagePlan.totalPages}",
            ReportPdfLayoutEngine.PAGE_WIDTH - marginX,
            lineY + 15f,
            rightPaint
        )
    }

    private fun drawBlock(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock) {
        when (block) {
            is ReportPdfLayoutEngine.PdfBlock.SectionTitle -> drawSectionTitle(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.KpiRow -> drawKpiRow(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.CalloutBox -> drawCalloutBox(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.HorizontalBarChart -> drawHorizontalBarChart(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.EvolutionChart -> drawEvolutionChart(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.LineChart -> drawLineChart(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.TableHeader -> drawTableHeader(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.TableRow -> drawTableRow(canvas, topY, block)
            is ReportPdfLayoutEngine.PdfBlock.SpacerBlock -> Unit
        }
    }

    private fun drawSectionTitle(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock.SectionTitle) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = toneColor(block.tone) }
        canvas.drawRoundRect(RectF(x, topY + 2f, x + 4f, topY + 32f), 2f, 2f, barPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_DARK
            textSize = 11.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 7.8f
        }
        canvas.drawText(ellipsize(block.title, titlePaint, ReportPdfLayoutEngine.CONTENT_WIDTH - 12f), x + 10f, topY + 15f, titlePaint)
        canvas.drawText(ellipsize(block.subtitle, subPaint, ReportPdfLayoutEngine.CONTENT_WIDTH - 12f), x + 10f, topY + 28f, subPaint)

        val sepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; strokeWidth = 0.7f }
        canvas.drawLine(x, topY + 35f, x + ReportPdfLayoutEngine.CONTENT_WIDTH, topY + 35f, sepPaint)
    }

    private fun drawKpiRow(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock.KpiRow) {
        if (block.metrics.isEmpty()) return
        val gap = 8f
        val count = block.metrics.size
        val cardW = (ReportPdfLayoutEngine.CONTENT_WIDTH - gap * (count - 1)) / count
        val cardH = block.heightPt

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_SUBTLE }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 6.8f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val detailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 6.8f
        }

        block.metrics.forEachIndexed { idx, metric ->
            val left = ReportPdfLayoutEngine.MARGIN_X + idx * (cardW + gap)
            val rect = RectF(left, topY, left + cardW, topY + cardH)
            canvas.drawRoundRect(rect, 6f, 6f, bgPaint)
            canvas.drawRoundRect(rect, 6f, 6f, borderPaint)

            val accentBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = toneColor(metric.tone) }
            canvas.drawRoundRect(RectF(left, topY, left + cardW, topY + 3f), 3f, 3f, accentBar)

            canvas.drawText(ellipsize(metric.label, labelPaint, cardW - 12f), left + 7f, topY + 16f, labelPaint)
            valuePaint.color = toneColor(metric.tone)
            canvas.drawText(ellipsize(metric.value, valuePaint, cardW - 12f), left + 7f, topY + 33f, valuePaint)
            if (metric.detail.isNotBlank()) {
                canvas.drawText(ellipsize(metric.detail, detailPaint, cardW - 12f), left + 7f, topY + 46f, detailPaint)
            }
        }
    }

    private fun drawCalloutBox(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock.CalloutBox) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val rect = RectF(x, topY, x + ReportPdfLayoutEngine.CONTENT_WIDTH, topY + block.heightPt)
        val fill = when (block.tone) {
            ReportPdfLayoutEngine.AccentTone.NEGATIVE -> Color.rgb(254, 242, 242)
            ReportPdfLayoutEngine.AccentTone.AMBER -> Color.rgb(255, 251, 235)
            ReportPdfLayoutEngine.AccentTone.CYAN -> Color.rgb(240, 249, 255)
            else -> COLOR_SURFACE_SUBTLE
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fill }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = toneColor(block.tone)
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        canvas.drawRoundRect(rect, 6f, 6f, bgPaint)
        canvas.drawRoundRect(rect, 6f, 6f, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = toneColor(block.tone)
            textSize = 8.2f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_DARK
            textSize = 7.6f
        }
        canvas.drawText(ellipsize(block.title, titlePaint, ReportPdfLayoutEngine.CONTENT_WIDTH - 16f), x + 8f, topY + 14f, titlePaint)
        block.bodyLines.forEachIndexed { idx, line ->
            canvas.drawText(
                ellipsize(line, bodyPaint, ReportPdfLayoutEngine.CONTENT_WIDTH - 16f),
                x + 8f,
                topY + 27f + (idx * 12.5f),
                bodyPaint
            )
        }
    }

    private fun drawHorizontalBarChart(
        canvas: Canvas,
        topY: Float,
        block: ReportPdfLayoutEngine.PdfBlock.HorizontalBarChart
    ) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val w = ReportPdfLayoutEngine.CONTENT_WIDTH
        val rect = RectF(x, topY, x + w, topY + block.heightPt)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_SUBTLE }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_BORDER
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        canvas.drawRoundRect(rect, 6f, 6f, bgPaint)
        canvas.drawRoundRect(rect, 6f, 6f, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_DARK
            textSize = 8.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText(block.title, x + 10f, topY + 16f, titlePaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_TEXT_DARK; textSize = 7.6f }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = toneColor(block.tone)
            textSize = 7.6f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            textAlign = Paint.Align.RIGHT
        }
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(226, 232, 240) }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        val maxShare = (block.bars.maxOfOrNull { it.sharePercent } ?: 100f).coerceAtLeast(1f)
        val barStartX = x + 130f
        val barMaxW = w - 255f

        block.bars.forEachIndexed { idx, row ->
            val rowY = topY + 26f + idx * 22f
            canvas.drawText(ellipsize(row.label, labelPaint, 114f), x + 10f, rowY + 11f, labelPaint)

            val trackRect = RectF(barStartX, rowY + 4f, barStartX + barMaxW, rowY + 12f)
            canvas.drawRoundRect(trackRect, 4f, 4f, trackPaint)

            val frac = (row.sharePercent / maxShare).coerceIn(0.03f, 1f)
            barPaint.color = row.colorHex.toInt()
            val fillRect = RectF(barStartX, rowY + 4f, barStartX + barMaxW * frac, rowY + 12f)
            canvas.drawRoundRect(fillRect, 4f, 4f, barPaint)

            val meta = "${row.valueLabel} (${ExportFormatting.formatPercentDisplay(row.sharePercent)} • ${row.countLabel})"
            canvas.drawText(meta, x + w - 10f, rowY + 11f, valuePaint)
        }
    }

    private fun drawEvolutionChart(
        canvas: Canvas,
        topY: Float,
        block: ReportPdfLayoutEngine.PdfBlock.EvolutionChart
    ) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val w = ReportPdfLayoutEngine.CONTENT_WIDTH
        val h = block.heightPt
        val rect = RectF(x, topY, x + w, topY + h)

        canvas.drawRoundRect(rect, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_SUBTLE })
        canvas.drawRoundRect(
            rect,
            6f,
            6f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 0.8f }
        )

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_DARK
            textSize = 8.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_TEXT_MUTED; textSize = 7f }
        canvas.drawText(block.title, x + 10f, topY + 15f, titlePaint)
        canvas.drawText(block.subtitle, x + 10f, topY + 25f, subPaint)

        if (block.points.isEmpty()) return

        val plotLeft = x + 14f
        val plotRight = x + w - 14f
        val plotTop = topY + 34f
        val plotBottom = topY + h - 22f
        val plotW = plotRight - plotLeft
        val plotH = plotBottom - plotTop

        val maxVal = block.points.maxOf { max(it.incomeCents, it.expenseCents) }.coerceAtLeast(1L)
        val slotW = plotW / block.points.size
        val barW = min(slotW * 0.28f, 14f)

        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; strokeWidth = 0.6f }
        canvas.drawLine(plotLeft, plotBottom, plotRight, plotBottom, gridPaint)
        canvas.drawLine(plotLeft, plotTop + plotH * 0.5f, plotRight, plotTop + plotH * 0.5f, gridPaint)

        val incPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_GREEN }
        val expPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_RED }
        val netLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_CYAN_DARK
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
        }
        val netDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_CYAN_DARK }
        val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = if (block.points.size > 8) 6.2f else 7.2f
            textAlign = Paint.Align.CENTER
        }

        val netPath = Path()
        val netMin = min(0L, block.points.minOf { it.netCents })
        val netMax = max(maxVal, block.points.maxOf { it.netCents }).coerceAtLeast(netMin + 1L)
        val netSpan = (netMax - netMin).toFloat()

        block.points.forEachIndexed { idx, pt ->
            val cx = plotLeft + slotW * idx + slotW * 0.5f
            val incH = (pt.incomeCents.toFloat() / maxVal.toFloat()) * plotH
            val expH = (pt.expenseCents.toFloat() / maxVal.toFloat()) * plotH

            if (incH > 0.5f) {
                canvas.drawRoundRect(RectF(cx - barW - 1.5f, plotBottom - incH, cx - 1.5f, plotBottom), 2f, 2f, incPaint)
            }
            if (expH > 0.5f) {
                canvas.drawRoundRect(RectF(cx + 1.5f, plotBottom - expH, cx + barW + 1.5f, plotBottom), 2f, 2f, expPaint)
            }

            val netY = plotBottom - ((pt.netCents - netMin).toFloat() / netSpan) * plotH
            if (idx == 0) netPath.moveTo(cx, netY) else netPath.lineTo(cx, netY)
            canvas.drawCircle(cx, netY, 2.4f, netDotPaint)

            canvas.drawText(pt.label, cx, topY + h - 8f, axisLabelPaint)
        }
        canvas.drawPath(netPath, netLinePaint)
    }

    private fun drawLineChart(
        canvas: Canvas,
        topY: Float,
        block: ReportPdfLayoutEngine.PdfBlock.LineChart
    ) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val w = ReportPdfLayoutEngine.CONTENT_WIDTH
        val h = block.heightPt
        val rect = RectF(x, topY, x + w, topY + h)

        canvas.drawRoundRect(rect, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SURFACE_SUBTLE })
        canvas.drawRoundRect(
            rect,
            6f,
            6f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; style = Paint.Style.STROKE; strokeWidth = 0.8f }
        )

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_DARK
            textSize = 8.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_TEXT_MUTED; textSize = 7f }
        canvas.drawText(block.title, x + 10f, topY + 15f, titlePaint)
        canvas.drawText(block.subtitle, x + 10f, topY + 25f, subPaint)

        if (block.points.isEmpty()) return

        val plotLeft = x + 16f
        val plotRight = x + w - 16f
        val plotTop = topY + 34f
        val plotBottom = topY + h - 22f
        val plotW = plotRight - plotLeft
        val plotH = plotBottom - plotTop

        val rawMin = block.points.minOf { it.valueCents }
        val rawMax = block.points.maxOf { it.valueCents }
        val minVal = if (block.showZeroLine) min(0L, rawMin) else rawMin
        val maxVal = max(rawMax, minVal + 100L)
        val span = (maxVal - minVal).toFloat().coerceAtLeast(1f)

        if (block.showZeroLine && minVal <= 0L && maxVal >= 0L) {
            val zeroY = plotBottom - ((0L - minVal).toFloat() / span) * plotH
            val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COLOR_RED
                strokeWidth = 0.8f
                pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
            }
            canvas.drawLine(plotLeft, zeroY, plotRight, zeroY, dashPaint)
        }

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = toneColor(block.accent)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_TEXT_MUTED
            textSize = 6.5f
            textAlign = Paint.Align.CENTER
        }

        val path = Path()
        val count = block.points.size
        val step = if (count > 1) plotW / (count - 1) else 0f
        val labelStep = max(1, count / 7)

        block.points.forEachIndexed { idx, pt ->
            val px = if (count == 1) plotLeft + plotW * 0.5f else plotLeft + idx * step
            val py = plotBottom - ((pt.valueCents - minVal).toFloat() / span) * plotH
            if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
            dotPaint.color = if (pt.isAlert) COLOR_RED else toneColor(block.accent)
            canvas.drawCircle(px, py, 2.8f, dotPaint)

            if (idx % labelStep == 0 || idx == count - 1) {
                canvas.drawText(pt.label, px, topY + h - 8f, axisPaint)
            }
        }
        canvas.drawPath(path, linePaint)
    }

    private fun drawTableHeader(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock.TableHeader) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val w = ReportPdfLayoutEngine.CONTENT_WIDTH
        val rect = RectF(x, topY, x + w, topY + block.heightPt)
        canvas.drawRect(rect, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_HEADER_BG })

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 7.4f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        var colX = x
        block.columns.forEach { col ->
            val colW = w * col.weight
            textPaint.textAlign = if (col.alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
            val tx = if (col.alignRight) colX + colW - 6f else colX + 6f
            canvas.drawText(ellipsize(col.header, textPaint, colW - 10f), tx, topY + 14.5f, textPaint)
            colX += colW
        }
    }

    private fun drawTableRow(canvas: Canvas, topY: Float, block: ReportPdfLayoutEngine.PdfBlock.TableRow) {
        val x = ReportPdfLayoutEngine.MARGIN_X
        val w = ReportPdfLayoutEngine.CONTENT_WIDTH
        if (block.striped) {
            canvas.drawRect(
                RectF(x, topY, x + w, topY + block.heightPt),
                Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_STRIPE }
            )
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_BORDER; strokeWidth = 0.5f }
        canvas.drawLine(x, topY + block.heightPt, x + w, topY + block.heightPt, borderPaint)

        val cellPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 7.4f
            typeface = Typeface.create(Typeface.SANS_SERIF, if (block.bold) Typeface.BOLD else Typeface.NORMAL)
        }
        var colX = x
        block.columns.forEachIndexed { idx, col ->
            val colW = w * col.weight
            val text = block.cells.getOrElse(idx) { "" }
            cellPaint.textAlign = if (col.alignRight) Paint.Align.RIGHT else Paint.Align.LEFT
            cellPaint.color = if (col.alignRight && block.highlightTone != null) {
                toneColor(block.highlightTone)
            } else if (block.bold) {
                COLOR_TEXT_DARK
            } else {
                COLOR_TEXT_DARK
            }
            val tx = if (col.alignRight) colX + colW - 6f else colX + 6f
            canvas.drawText(ellipsize(text, cellPaint, colW - 10f), tx, topY + 13.5f, cellPaint)
            colX += colW
        }
    }

    private fun toneColor(tone: ReportPdfLayoutEngine.AccentTone): Int = when (tone) {
        ReportPdfLayoutEngine.AccentTone.POSITIVE -> COLOR_GREEN
        ReportPdfLayoutEngine.AccentTone.NEGATIVE -> COLOR_RED
        ReportPdfLayoutEngine.AccentTone.CYAN -> COLOR_CYAN_DARK
        ReportPdfLayoutEngine.AccentTone.AMBER -> COLOR_AMBER
        ReportPdfLayoutEngine.AccentTone.NEUTRAL -> COLOR_TEXT_DARK
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}

/**
 * Lightweight valid PDF 1.4 binary writer with zero Android framework dependencies.
 * Used in local JVM unit tests to verify actual multi-page %PDF-1.4 file generation on disk.
 */
object JvmPdf14Backend : PdfRenderBackend {

    override fun render(plan: ReportPdfLayoutEngine.PdfDocumentPlan, targetFile: File) {
        val out = ByteArrayOutputStream()
        val offsets = mutableListOf<Int>()

        fun writeAscii(text: String) {
            out.write(text.toByteArray(StandardCharsets.ISO_8859_1))
        }

        fun pdfEscape(s: String): String = s
            .replace("\\", "\\\\")
            .replace("(", "\\(")
            .replace(")", "\\)")

        writeAscii("%PDF-1.4\n")

        val pageCount = plan.pages.size
        // Object 1: Catalog, Object 2: Pages, Object 3: Font
        // For each page i (0..pageCount-1): Page obj = 4 + i*2, Content obj = 5 + i*2
        val pageObjIds = (0 until pageCount).map { 4 + it * 2 }

        offsets.add(out.size())
        writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")

        offsets.add(out.size())
        writeAscii("2 0 obj\n<< /Type /Pages /Kids [${pageObjIds.joinToString(" ") { "$it 0 R" }}] /Count $pageCount >>\nendobj\n")

        offsets.add(out.size())
        writeAscii("3 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>\nendobj\n")

        plan.pages.forEachIndexed { idx, pagePlan ->
            val pageObjId = 4 + idx * 2
            val contentObjId = 5 + idx * 2

            val streamBuilder = StringBuilder()
            streamBuilder.append("BT /F1 11 Tf 36 810 Td (${pdfEscape("VexFin - ${plan.reportTitle}")}) Tj ET\n")
            streamBuilder.append("BT /F1 8 Tf 36 794 Td (${pdfEscape("Periodo: ${plan.periodLabel} | Regime: ${plan.regimeLabel} | Filtros: ${plan.filtersSummary}")}) Tj ET\n")
            pagePlan.blocks.forEach { positioned ->
                val yPdf = (ReportPdfLayoutEngine.PAGE_HEIGHT - positioned.topY).toInt().coerceIn(36, 780)
                val summary = when (val b = positioned.block) {
                    is ReportPdfLayoutEngine.PdfBlock.SectionTitle -> b.title
                    is ReportPdfLayoutEngine.PdfBlock.KpiRow -> b.metrics.joinToString(" | ") { "${it.label}: ${it.value}" }
                    is ReportPdfLayoutEngine.PdfBlock.CalloutBox -> "${b.title}: ${b.bodyLines.joinToString(" ")}"
                    is ReportPdfLayoutEngine.PdfBlock.HorizontalBarChart -> b.title
                    is ReportPdfLayoutEngine.PdfBlock.EvolutionChart -> b.title
                    is ReportPdfLayoutEngine.PdfBlock.LineChart -> b.title
                    is ReportPdfLayoutEngine.PdfBlock.TableHeader -> b.columns.joinToString(" | ") { it.header }
                    is ReportPdfLayoutEngine.PdfBlock.TableRow -> b.cells.joinToString(" | ")
                    is ReportPdfLayoutEngine.PdfBlock.SpacerBlock -> ""
                }
                if (summary.isNotBlank()) {
                    streamBuilder.append("BT /F1 8 Tf 36 $yPdf Td (${pdfEscape(summary)}) Tj ET\n")
                }
            }
            streamBuilder.append("BT /F1 8 Tf 460 18 Td (${pdfEscape("Pagina ${pagePlan.pageNumber} de ${pagePlan.totalPages}")}) Tj ET\n")
            val streamBytes = streamBuilder.toString().toByteArray(StandardCharsets.ISO_8859_1)

            offsets.add(out.size())
            writeAscii(
                "$pageObjId 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 3 0 R >> >> /Contents $contentObjId 0 R >>\nendobj\n"
            )

            offsets.add(out.size())
            writeAscii("$contentObjId 0 obj\n<< /Length ${streamBytes.size} >>\nstream\n")
            out.write(streamBytes)
            writeAscii("endstream\nendobj\n")
        }

        val xrefOffset = out.size()
        val totalObjs = offsets.size + 1
        writeAscii("xref\n0 $totalObjs\n0000000000 65535 f \n")
        offsets.forEach { offset ->
            writeAscii(String.format("%010d 00000 n \n", offset))
        }
        writeAscii("trailer\n<< /Size $totalObjs /Root 1 0 R >>\nstartxref\n$xrefOffset\n%%EOF\n")

        FileOutputStream(targetFile).use { fos ->
            fos.write(out.toByteArray())
            fos.flush()
        }
    }
}
