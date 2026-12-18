package com.inkhtml.app.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import com.inkhtml.app.ink.InkOverlayView
import com.inkhtml.app.web.InkWebView
import java.io.OutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

object PdfAndImageExporter {

    private const val MAX_PNG_HEIGHT_PX = 14_000

    /**
     * Exports the full scrollable HTML page + all visible ink strokes as a multi-page vector PDF.
     * Must be invoked on the main thread (WebView draw requirement).
     */
    fun exportPdf(
        webView: InkWebView,
        inkOverlay: InkOverlayView,
        output: OutputStream
    ) {
        val baseWidth = webView.width.coerceAtLeast(800)
        val scale = webView.currentScale.coerceAtLeast(0.1f)
        val (minStrokeX, maxStrokeX) = inkOverlay.computeVisibleStrokeViewXRange(scale, baseWidth)
        val leftMarginOffset = (-minStrokeX).coerceAtLeast(0f)
        val pageWidth = ceil((maxStrokeX + leftMarginOffset).coerceAtLeast(baseWidth.toFloat())).toInt()
        @Suppress("DEPRECATION")
        val contentHeightPx = (webView.contentHeight * scale).toInt().coerceAtLeast(webView.height.coerceAtLeast(1000))
        val pageHeight = (pageWidth * 1.414f).toInt().coerceAtLeast(1000)

        val oldScrollX = webView.scrollX
        val oldScrollY = webView.scrollY

        val pdf = PdfDocument()
        try {
            webView.scrollTo(0, 0)
            val totalPages = max(1, ceil(contentHeightPx / pageHeight.toFloat()).toInt())
            for (pageIndex in 0 until totalPages) {
                val sliceTop = pageIndex * pageHeight
                val sliceHeight = min(pageHeight, contentHeightPx - sliceTop).coerceAtLeast(1)
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, sliceHeight, pageIndex + 1).create()
                val page = pdf.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                val saveWeb = canvas.save()
                canvas.translate(leftMarginOffset, -sliceTop.toFloat())
                webView.draw(canvas)
                canvas.restoreToCount(saveWeb)

                val saveInk = canvas.save()
                inkOverlay.drawAllVisibleStrokesToCanvas(canvas, scale, -leftMarginOffset, sliceTop.toFloat())
                canvas.restoreToCount(saveInk)

                pdf.finishPage(page)
            }
            pdf.writeTo(output)
        } finally {
            webView.scrollTo(oldScrollX, oldScrollY)
            pdf.close()
        }
    }

    /**
     * Exports the full scrollable HTML page + all visible ink strokes as a continuous PNG image.
     * Must be invoked on the main thread.
     */
    fun exportLongPng(
        webView: InkWebView,
        inkOverlay: InkOverlayView,
        output: OutputStream
    ) {
        val baseWidth = webView.width.coerceAtLeast(800)
        val scale = webView.currentScale.coerceAtLeast(0.1f)
        val (minStrokeX, maxStrokeX) = inkOverlay.computeVisibleStrokeViewXRange(scale, baseWidth)
        val leftMarginOffset = (-minStrokeX).coerceAtLeast(0f)
        val rawWidth = ceil((maxStrokeX + leftMarginOffset).coerceAtLeast(baseWidth.toFloat())).toInt()
        @Suppress("DEPRECATION")
        val rawHeight = (webView.contentHeight * scale).toInt().coerceAtLeast(webView.height.coerceAtLeast(1000))

        val downscale = if (rawHeight > MAX_PNG_HEIGHT_PX) {
            MAX_PNG_HEIGHT_PX.toFloat() / rawHeight.toFloat()
        } else {
            1f
        }
        val outWidth = (rawWidth * downscale).toInt().coerceAtLeast(1)
        val outHeight = (rawHeight * downscale).toInt().coerceAtLeast(1)

        val oldScrollX = webView.scrollX
        val oldScrollY = webView.scrollY

        val bitmap = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        try {
            webView.scrollTo(0, 0)
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            if (downscale != 1f) {
                canvas.scale(downscale, downscale)
            }
            val saveWeb = canvas.save()
            canvas.translate(leftMarginOffset, 0f)
            webView.draw(canvas)
            canvas.restoreToCount(saveWeb)
            inkOverlay.drawAllVisibleStrokesToCanvas(canvas, scale, -leftMarginOffset, 0f)
            bitmap.compress(Bitmap.CompressFormat.PNG, 95, output)
        } finally {
            webView.scrollTo(oldScrollX, oldScrollY)
            bitmap.recycle()
        }
    }

    /**
     * Captures a compact viewport thumbnail for the bookshelf card.
     */
    fun captureThumbnail(webView: InkWebView, inkOverlay: InkOverlayView): Bitmap? {
        if (webView.width <= 0 || webView.height <= 0) return null
        val targetWidth = 480
        val aspect = webView.height.toFloat() / webView.width.toFloat()
        val targetHeight = (targetWidth * aspect).toInt().coerceIn(240, 640)
        val bmp = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val scaleFactor = targetWidth.toFloat() / webView.width.toFloat()
        canvas.drawColor(Color.WHITE)
        canvas.scale(scaleFactor, scaleFactor)
        webView.draw(canvas)
        inkOverlay.drawAllVisibleStrokesToCanvas(
            canvas,
            webView.currentScale,
            webView.scrollX.toFloat(),
            webView.scrollY.toFloat()
        )
        return bmp
    }
}
