package com.example.utils

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.example.model.HistoryPeriodFilter
import com.example.model.RecentTransactionSummary
import com.example.model.formatRupiah
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HistoryReportSummary(
    val count: Int = 0,
    val totalMasuk: Double = 0.0,
    val totalKeluar: Double = 0.0,
    val saldoAkhir: Double = 0.0
)

data class PdfExportResult(
    val uri: Uri,
    val fileName: String,
    val savedToDownloads: Boolean
)

object MutationPdfExporter {

    private const val PAGE_WIDTH = 595 // A4 width in points (72 dpi)
    private const val PAGE_HEIGHT = 842 // A4 height in points (72 dpi)
    private const val MARGIN_H = 28f
    private const val CONTENT_WIDTH = PAGE_WIDTH - (MARGIN_H * 2f)

    fun buildFileName(period: HistoryPeriodFilter): String {
        val dateStamp = SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(Date())
        return "Laporan_Mutasi_Kas_${period.fileSlug}_$dateStamp.pdf"
    }

    fun calculateSummary(
        transactions: List<RecentTransactionSummary>,
        fallbackBalance: Double
    ): HistoryReportSummary {
        var totalMasuk = 0.0
        var totalKeluar = 0.0
        for (tx in transactions) {
            when (tx.tipeMutasi.lowercase(Locale.ROOT)) {
                "keluar" -> totalKeluar += tx.total
                "sistem" -> Unit
                else -> totalMasuk += tx.total
            }
        }
        val latestSaldo = transactions.firstOrNull { it.saldoAkhir != null }?.saldoAkhir ?: fallbackBalance
        return HistoryReportSummary(
            count = transactions.size,
            totalMasuk = totalMasuk,
            totalKeluar = totalKeluar,
            saldoAkhir = latestSaldo
        )
    }

    fun exportToDownloads(
        context: Context,
        transactions: List<RecentTransactionSummary>,
        period: HistoryPeriodFilter,
        searchQuery: String,
        fallbackBalance: Double
    ): PdfExportResult {
        val fileName = buildFileName(period)
        val document = renderPdfDocument(transactions, period, searchQuery, fallbackBalance)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Gagal membuat file PDF di folder Download.")
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        document.writeTo(out)
                    } ?: throw IllegalStateException("Gagal membuka stream file PDF.")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    return PdfExportResult(uri = uri, fileName = fileName, savedToDownloads = true)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
            } else {
                val dir = File(context.cacheDir, "reports").apply { mkdirs() }
                val file = File(dir, fileName)
                file.outputStream().use { out ->
                    document.writeTo(out)
                }
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                return PdfExportResult(uri = uri, fileName = fileName, savedToDownloads = false)
            }
        } finally {
            document.close()
        }
    }

    fun writePdfToStream(
        outputStream: OutputStream,
        transactions: List<RecentTransactionSummary>,
        period: HistoryPeriodFilter,
        searchQuery: String,
        fallbackBalance: Double
    ) {
        val document = renderPdfDocument(transactions, period, searchQuery, fallbackBalance)
        try {
            document.writeTo(outputStream)
        } finally {
            document.close()
        }
    }

    private fun renderPdfDocument(
        transactions: List<RecentTransactionSummary>,
        period: HistoryPeriodFilter,
        searchQuery: String,
        fallbackBalance: Double
    ): PdfDocument {
        val document = PdfDocument()
        val summary = calculateSummary(transactions, fallbackBalance)
        val printTimestamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        val periodText = when (period) {
            HistoryPeriodFilter.TODAY -> "Hari Ini (${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())})"
            HistoryPeriodFilter.THIS_MONTH -> "Bulan Ini (${SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(Date())})"
            HistoryPeriodFilter.ALL -> "Semua Periode"
        }

        // Column widths summing to CONTENT_WIDTH (539pt)
        val colWidths = floatArrayOf(24f, 64f, 76f, 137f, 64f, 64f, 66f, 44f)
        val headers = listOf("No", "Tanggal", "No. Struk", "Keterangan", "Masuk (+)", "Keluar (-)", "Saldo", "Metode")

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 15f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#DBEAFE")
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 8f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = 7f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 9.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val tableHeaderTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 7.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val cellTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1E293B")
            textSize = 7.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val cellBoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#0F172A")
            textSize = 7.5f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = 7.5f
        }
        val borderPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.6f
            style = Paint.Style.STROKE
        }
        val fillPaint = Paint().apply {
            style = Paint.Style.FILL
        }

        // Pre-compute row data & wrapped lines for deterministic pagination
        data class PreparedRow(
            val index: Int,
            val dateLines: List<String>,
            val strukLines: List<String>,
            val descLines: List<String>,
            val masukText: String,
            val keluarText: String,
            val saldoText: String,
            val metodeText: String,
            val rowHeight: Float
        )

        val preparedRows = transactions.mapIndexed { idx, tx ->
            val descRaw = tx.items.joinToString(", ") { item ->
                if (item.satuan.equals("trx", ignoreCase = true)) item.namaProduk
                else "${item.namaProduk} (${com.example.model.formatQuantity(item.jumlah)} ${item.satuan})"
            }.ifBlank { "-" }

            val dateLines = listOf(tx.tanggal, tx.jam)
            val strukLines = wrapText(tx.noStruk, cellBoldPaint, colWidths[2] - 8f, maxLines = 2)
            val descLines = wrapText(descRaw, cellTextPaint, colWidths[3] - 8f, maxLines = 3)
            val lineCount = maxOf(dateLines.size, strukLines.size, descLines.size, 1)
            val rowH = (lineCount * 10.5f) + 8f

            val isKeluar = tx.tipeMutasi.equals("keluar", ignoreCase = true)
            val isMasuk = tx.tipeMutasi.equals("masuk", ignoreCase = true)
            val masukText = if (isMasuk) formatRupiah(tx.total) else "-"
            val keluarText = if (isKeluar) formatRupiah(tx.total) else "-"
            val saldoText = tx.saldoAkhir?.let { formatRupiah(it) } ?: "-"

            PreparedRow(
                index = idx + 1,
                dateLines = dateLines,
                strukLines = strukLines,
                descLines = descLines,
                masukText = masukText,
                keluarText = keluarText,
                saldoText = saldoText,
                metodeText = tx.metodeBayar.ifBlank { "-" },
                rowHeight = rowH
            )
        }

        var pageNumber = 1
        var rowCursor = 0

        // First calculate total pages quickly
        val totalPages = run {
            var pages = 0
            var cursor = 0
            while (cursor < preparedRows.size || pages == 0) {
                pages++
                var y = if (pages == 1) 158f else 64f
                val maxBottom = PAGE_HEIGHT - 38f
                if (y + 22f > maxBottom) break
                y += 22f // table header
                while (cursor < preparedRows.size && y + preparedRows[cursor].rowHeight <= maxBottom) {
                    y += preparedRows[cursor].rowHeight
                    cursor++
                }
                if (cursor >= preparedRows.size) break
            }
            pages
        }

        while (rowCursor < preparedRows.size || pageNumber == 1) {
            val pageInfo = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            val page = document.startPage(pageInfo)
            val canvas: Canvas = page.canvas

            var currentY = if (pageNumber == 1) {
                // Header Banner
                fillPaint.color = Color.parseColor("#1E40AF")
                canvas.drawRect(0f, 0f, PAGE_WIDTH.toFloat(), 76f, fillPaint)

                canvas.drawText("KASIR PET SHOP", MARGIN_H, 28f, titlePaint)
                canvas.drawText("Laporan Resmi Riwayat Mutasi & Transaksi Kas", MARGIN_H, 44f, subtitlePaint)
                val filterSuffix = if (searchQuery.isNotBlank()) "  |  Filter: \"$searchQuery\"" else ""
                canvas.drawText("Periode: $periodText$filterSuffix", MARGIN_H, 62f, metaPaint)
                val rightPrint = "Dicetak: $printTimestamp"
                val printW = metaPaint.measureText(rightPrint)
                canvas.drawText(rightPrint, PAGE_WIDTH - MARGIN_H - printW, 62f, metaPaint)

                // 4 Summary KPI Boxes
                val boxY = 90f
                val boxH = 44f
                val gap = 8f
                val boxW = (CONTENT_WIDTH - gap * 3f) / 4f

                val boxes = listOf(
                    Triple("JUMLAH CATATAN", "${summary.count} Transaksi", Triple("#F8FAFC", "#CBD5E1", "#0F172A")),
                    Triple("TOTAL MASUK (+)", formatRupiah(summary.totalMasuk), Triple("#ECFDF5", "#A7F3D0", "#047857")),
                    Triple("TOTAL KELUAR (-)", formatRupiah(summary.totalKeluar), Triple("#FFF1F2", "#FECDD3", "#BE123C")),
                    Triple("SALDO KAS AKHIR", formatRupiah(summary.saldoAkhir), Triple("#EFF6FF", "#BFDBFE", "#1D4ED8"))
                )

                boxes.forEachIndexed { idx, (label, valText, colors) ->
                    val x = MARGIN_H + idx * (boxW + gap)
                    val rect = RectF(x, boxY, x + boxW, boxY + boxH)
                    fillPaint.color = Color.parseColor(colors.first)
                    canvas.drawRoundRect(rect, 6f, 6f, fillPaint)
                    borderPaint.color = Color.parseColor(colors.second)
                    canvas.drawRoundRect(rect, 6f, 6f, borderPaint)

                    canvas.drawText(label, x + 8f, boxY + 15f, labelPaint)
                    valuePaint.color = Color.parseColor(colors.third)
                    val fitted = fitText(valText, valuePaint, boxW - 14f)
                    canvas.drawText(fitted, x + 8f, boxY + 33f, valuePaint)
                }

                150f
            } else {
                canvas.drawText("KASIR PET SHOP — Lanjutan Laporan Mutasi ($periodText)", MARGIN_H, 34f, labelPaint.apply { textSize = 8.5f })
                labelPaint.textSize = 7f
                46f
            }

            // Table Header
            val headerHeight = 22f
            fillPaint.color = Color.parseColor("#064E3B")
            canvas.drawRect(MARGIN_H, currentY, MARGIN_H + CONTENT_WIDTH, currentY + headerHeight, fillPaint)

            var colX = MARGIN_H
            headers.forEachIndexed { idx, hText ->
                val w = colWidths[idx]
                val tw = tableHeaderTextPaint.measureText(hText)
                val txX = colX + ((w - tw) / 2f).coerceAtLeast(3f)
                canvas.drawText(hText, txX, currentY + 14f, tableHeaderTextPaint)
                colX += w
            }
            currentY += headerHeight

            val maxBottom = PAGE_HEIGHT - 38f
            borderPaint.color = Color.parseColor("#CBD5E1")

            while (rowCursor < preparedRows.size && currentY + preparedRows[rowCursor].rowHeight <= maxBottom) {
                val row = preparedRows[rowCursor]
                if (rowCursor % 2 == 1) {
                    fillPaint.color = Color.parseColor("#F8FAFC")
                    canvas.drawRect(MARGIN_H, currentY, MARGIN_H + CONTENT_WIDTH, currentY + row.rowHeight, fillPaint)
                }
                canvas.drawRect(MARGIN_H, currentY, MARGIN_H + CONTENT_WIDTH, currentY + row.rowHeight, borderPaint)

                var cx = MARGIN_H
                // Col 0: No
                drawCentered(canvas, row.index.toString(), cx, colWidths[0], currentY + 13f, cellTextPaint)
                cx += colWidths[0]

                // Col 1: Date & Time
                row.dateLines.forEachIndexed { lineIdx, line ->
                    drawCentered(canvas, line, cx, colWidths[1], currentY + 12f + lineIdx * 10.5f, cellTextPaint)
                }
                cx += colWidths[1]

                // Col 2: No. Struk
                row.strukLines.forEachIndexed { lineIdx, line ->
                    canvas.drawText(line, cx + 4f, currentY + 12f + lineIdx * 10.5f, cellBoldPaint)
                }
                cx += colWidths[2]

                // Col 3: Keterangan
                row.descLines.forEachIndexed { lineIdx, line ->
                    canvas.drawText(line, cx + 4f, currentY + 12f + lineIdx * 10.5f, cellTextPaint)
                }
                cx += colWidths[3]

                // Col 4: Masuk (+)
                val masukPaint = Paint(cellBoldPaint).apply {
                    color = if (row.masukText == "-") Color.parseColor("#94A3B8") else Color.parseColor("#047857")
                }
                drawRight(canvas, fitText(row.masukText, masukPaint, colWidths[4] - 6f), cx, colWidths[4], currentY + 13f, masukPaint)
                cx += colWidths[4]

                // Col 5: Keluar (-)
                val keluarPaint = Paint(cellBoldPaint).apply {
                    color = if (row.keluarText == "-") Color.parseColor("#94A3B8") else Color.parseColor("#BE123C")
                }
                drawRight(canvas, fitText(row.keluarText, keluarPaint, colWidths[5] - 6f), cx, colWidths[5], currentY + 13f, keluarPaint)
                cx += colWidths[5]

                // Col 6: Saldo
                val saldoPaint = Paint(cellBoldPaint).apply {
                    color = if (row.saldoText == "-") Color.parseColor("#94A3B8") else Color.parseColor("#1D4ED8")
                }
                drawRight(canvas, fitText(row.saldoText, saldoPaint, colWidths[6] - 6f), cx, colWidths[6], currentY + 13f, saldoPaint)
                cx += colWidths[6]

                // Col 7: Metode
                drawCentered(canvas, fitText(row.metodeText, cellTextPaint, colWidths[7] - 4f), cx, colWidths[7], currentY + 13f, cellTextPaint)

                // Column vertical grid lines
                var vx = MARGIN_H
                for (i in 0 until colWidths.size - 1) {
                    vx += colWidths[i]
                    canvas.drawLine(vx, currentY, vx, currentY + row.rowHeight, borderPaint)
                }

                currentY += row.rowHeight
                rowCursor++
            }

            // Footer
            canvas.drawText("Kasir Pet Shop — Laporan Mutasi Kas Otomatis", MARGIN_H, PAGE_HEIGHT - 16f, footerPaint)
            val pageText = "Halaman $pageNumber dari $totalPages"
            canvas.drawText(pageText, PAGE_WIDTH - MARGIN_H - footerPaint.measureText(pageText), PAGE_HEIGHT - 16f, footerPaint)

            document.finishPage(page)
            if (rowCursor >= preparedRows.size) break
            pageNumber++
        }

        return document
    }

    private fun drawCentered(canvas: Canvas, text: String, x: Float, width: Float, y: Float, paint: Paint) {
        val tw = paint.measureText(text)
        canvas.drawText(text, x + ((width - tw) / 2f).coerceAtLeast(2f), y, paint)
    }

    private fun drawRight(canvas: Canvas, text: String, x: Float, width: Float, y: Float, paint: Paint) {
        val tw = paint.measureText(text)
        canvas.drawText(text, x + (width - tw - 4f).coerceAtLeast(2f), y, paint)
    }

    private fun fitText(text: String, paint: Paint, maxWidth: Float): String {
        if (paint.measureText(text) <= maxWidth) return text
        var truncated = text
        while (truncated.length > 3 && paint.measureText("$truncated...") > maxWidth) {
            truncated = truncated.dropLast(1)
        }
        return "$truncated..."
    }

    private fun wrapText(text: String, paint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf("-")
        val lines = mutableListOf<String>()
        var current = StringBuilder()

        for (word in words) {
            val candidate = if (current.isEmpty()) word else "${current} $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = StringBuilder(candidate)
            } else {
                if (current.isNotEmpty()) {
                    lines.add(current.toString())
                    if (lines.size >= maxLines) break
                    current = StringBuilder(fitText(word, paint, maxWidth))
                } else {
                    lines.add(fitText(word, paint, maxWidth))
                    if (lines.size >= maxLines) break
                }
            }
        }
        if (lines.size < maxLines && current.isNotEmpty()) {
            lines.add(current.toString())
        }
        if (lines.size == maxLines && words.joinToString(" ").length > lines.joinToString(" ").length) {
            val last = lines.last()
            lines[lines.lastIndex] = fitText(last.removeSuffix("...") + "...", paint, maxWidth)
        }
        return lines.ifEmpty { listOf("-") }
    }
}
