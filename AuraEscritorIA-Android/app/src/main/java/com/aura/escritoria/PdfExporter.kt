package com.aura.escritoria

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * Gera um PDF completo do livro (formato A5: 420x595pt) 100% offline usando
 * a API nativa android.graphics.pdf.PdfDocument.
 * Inclui capa em pagina cheia, folha de rosto, sinopse, personagens e capitulos paginados.
 */
object PdfExporter {

    private const val PAGE_WIDTH = 420
    private const val PAGE_HEIGHT = 595
    private const val MARGIN_LEFT = 40f
    private const val MARGIN_RIGHT = 40f
    private const val MARGIN_TOP = 50f
    private const val MARGIN_BOTTOM = 48f
    private const val CONTENT_WIDTH = (PAGE_WIDTH - MARGIN_LEFT - MARGIN_RIGHT).toInt()

    fun generate(bookJson: String, coverBase64: String): ByteArray {
        val book = JSONObject(bookJson)
        val title = book.optString("title", "Sem título")
        val author = book.optString("author", "Autor")
        val genre = book.optString("genre", "")
        val tone = book.optString("tone", "")
        val synopsis = book.optString("synopsis", "").trim()
        val characters = book.optJSONArray("characters") ?: JSONArray()
        val chapters = book.optJSONArray("chapters") ?: JSONArray()

        val pdf = PdfDocument()
        var pageNumber = 0

        fun newPage(): PdfDocument.Page {
            pageNumber++
            val info = PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create()
            return pdf.startPage(info)
        }

        fun drawFooter(canvas: Canvas, num: Int) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#888B99")
                textSize = 9f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.SERIF
            }
            canvas.drawText(num.toString(), PAGE_WIDTH / 2f, PAGE_HEIGHT - 22f, paint)
        }

        fun drawWrappedParagraphs(
            initialPage: PdfDocument.Page,
            startY: Float,
            paragraphs: List<String>,
            paint: TextPaint,
            lineMult: Float = 1.38f,
            paraGap: Float = 9f
        ): Pair<PdfDocument.Page, Float> {
            var page = initialPage
            var canvas = page.canvas
            var y = startY
            val maxY = PAGE_HEIGHT - MARGIN_BOTTOM

            for (rawPara in paragraphs) {
                val clean = rawPara.trim()
                if (clean.isEmpty()) {
                    y += paraGap
                    continue
                }
                val layout = StaticLayout.Builder.obtain(clean, 0, clean.length, paint, CONTENT_WIDTH)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, lineMult)
                    .setIncludePad(false)
                    .build()

                for (i in 0 until layout.lineCount) {
                    val lineHeight = (layout.getLineBottom(i) - layout.getLineTop(i)).toFloat()
                    if (y + lineHeight > maxY) {
                        drawFooter(canvas, pageNumber)
                        pdf.finishPage(page)
                        page = newPage()
                        canvas = page.canvas
                        canvas.drawColor(Color.WHITE)
                        y = MARGIN_TOP
                    }
                    val lineText = clean.substring(layout.getLineStart(i), layout.getLineEnd(i))
                        .trimEnd('\r', '\n')
                    canvas.drawText(lineText, MARGIN_LEFT, y - paint.fontMetrics.ascent, paint)
                    y += lineHeight
                }
                y += paraGap
            }
            return page to y
        }

        // 1. Pagina da Capa
        val coverBitmap = decodeCoverBitmap(coverBase64)
        if (coverBitmap != null) {
            val coverPage = newPage()
            val canvas = coverPage.canvas
            drawCenterCrop(canvas, coverBitmap, PAGE_WIDTH, PAGE_HEIGHT)
            coverBitmap.recycle()
            pdf.finishPage(coverPage)
        }

        // 2. Folha de Rosto
        run {
            val page = newPage()
            val c = page.canvas
            c.drawColor(Color.WHITE)

            val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#C89B4B")
                strokeWidth = 1.2f
            }
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#181A24")
                textSize = 26f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            val layout = StaticLayout.Builder.obtain(title, 0, title.length, titlePaint, CONTENT_WIDTH)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(4f, 1.15f)
                .build()

            val titleY = 185f
            c.save()
            c.translate(MARGIN_LEFT, titleY)
            layout.draw(c)
            c.restore()

            val lineY = titleY + layout.height + 22f
            c.drawLine(PAGE_WIDTH / 2f - 45f, lineY, PAGE_WIDTH / 2f + 45f, lineY, rulePaint)

            val authorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#444858")
                textSize = 14f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.SERIF
            }
            c.drawText(author, PAGE_WIDTH / 2f, lineY + 34f, authorPaint)

            val meta = listOf(genre, tone).filter { it.isNotBlank() }.joinToString("  •  ")
            if (meta.isNotBlank()) {
                val metaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#888B99")
                    textSize = 10f
                    textAlign = Paint.Align.CENTER
                    typeface = Typeface.SANS_SERIF
                }
                c.drawText(meta.uppercase(), PAGE_WIDTH / 2f, PAGE_HEIGHT - 86f, metaPaint)
            }
            pdf.finishPage(page)
        }

        // 3. Sinopse e Personagens
        if (synopsis.isNotBlank() || characters.length() > 0) {
            var page = newPage()
            page.canvas.drawColor(Color.WHITE)
            var y = MARGIN_TOP + 12f

            val headingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#181A24")
                textSize = 15f
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#2A2D38")
                textSize = 10.5f
                typeface = Typeface.SERIF
            }

            if (synopsis.isNotBlank()) {
                page.canvas.drawText("Sinopse", MARGIN_LEFT, y, headingPaint)
                y += 18f
                val res = drawWrappedParagraphs(page, y, synopsis.split("\n"), bodyPaint, 1.4f, 8f)
                page = res.first
                y = res.second + 18f
            }

            if (characters.length() > 0) {
                if (y > PAGE_HEIGHT - 120f) {
                    drawFooter(page.canvas, pageNumber)
                    pdf.finishPage(page)
                    page = newPage()
                    page.canvas.drawColor(Color.WHITE)
                    y = MARGIN_TOP + 12f
                }
                page.canvas.drawText("Personagens", MARGIN_LEFT, y, headingPaint)
                y += 16f
                val charLines = mutableListOf<String>()
                for (i in 0 until characters.length()) {
                    val ch = characters.optJSONObject(i) ?: continue
                    val name = ch.optString("name", "").trim()
                    val role = ch.optString("role", "").trim()
                    val desc = ch.optString("desc", "").trim()
                    if (name.isEmpty()) continue
                    val header = if (role.isNotBlank()) "$name ($role)" else name
                    val full = if (desc.isNotBlank()) "• $header: $desc" else "• $header"
                    charLines.add(full)
                }
                val res = drawWrappedParagraphs(page, y, charLines, bodyPaint, 1.35f, 7f)
                page = res.first
            }

            drawFooter(page.canvas, pageNumber)
            pdf.finishPage(page)
        }

        // 4. Capitulos
        val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#9A7530")
            textSize = 9.5f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.SANS_SERIF
            letterSpacing = 0.16f
        }
        val chTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#181A24")
            textSize = 19f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val chRulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#D8C39E")
            strokeWidth = 1f
        }
        val chBodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#222530")
            textSize = 10.6f
            typeface = Typeface.SERIF
        }

        for (i in 0 until chapters.length()) {
            val ch = chapters.optJSONObject(i) ?: continue
            val chTitle = ch.optString("title", "Capítulo ${i + 1}").trim()
            val chContent = ch.optString("content", "")

            var page = newPage()
            val c = page.canvas
            c.drawColor(Color.WHITE)

            var y = MARGIN_TOP + 26f
            c.drawText("CAPÍTULO ${i + 1}", PAGE_WIDTH / 2f, y, eyebrowPaint)
            y += 14f

            val titleLayout = StaticLayout.Builder.obtain(chTitle, 0, chTitle.length, chTitlePaint, CONTENT_WIDTH)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(2f, 1.15f)
                .build()
            c.save()
            c.translate(MARGIN_LEFT, y)
            titleLayout.draw(c)
            c.restore()
            y += titleLayout.height + 14f

            c.drawLine(PAGE_WIDTH / 2f - 32f, y, PAGE_WIDTH / 2f + 32f, y, chRulePaint)
            y += 24f

            val paragraphs = chContent.split("\n")
            val res = drawWrappedParagraphs(page, y, paragraphs, chBodyPaint, 1.42f, 9f)
            page = res.first
            drawFooter(page.canvas, pageNumber)
            pdf.finishPage(page)
        }

        return try {
            val out = ByteArrayOutputStream()
            pdf.writeTo(out)
            out.toByteArray()
        } finally {
            pdf.close()
        }
    }

    private fun decodeCoverBitmap(rawBase64: String): Bitmap? {
        if (rawBase64.isBlank()) return null
        return try {
            val clean = if (rawBase64.contains(",")) rawBase64.substringAfter(",") else rawBase64
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    private fun drawCenterCrop(canvas: Canvas, bmp: Bitmap, dstW: Int, dstH: Int) {
        val srcRatio = bmp.width.toFloat() / bmp.height.toFloat()
        val dstRatio = dstW.toFloat() / dstH.toFloat()
        val srcRect = if (srcRatio > dstRatio) {
            val cropW = (bmp.height * dstRatio).toInt()
            val left = (bmp.width - cropW) / 2
            Rect(left, 0, left + cropW, bmp.height)
        } else {
            val cropH = (bmp.width / dstRatio).toInt()
            val top = (bmp.height - cropH) / 2
            Rect(0, top, bmp.width, top + cropH)
        }
        val dstRect = Rect(0, 0, dstW, dstH)
        canvas.drawBitmap(bmp, srcRect, dstRect, Paint(Paint.FILTER_BITMAP_FLAG))
    }
}
