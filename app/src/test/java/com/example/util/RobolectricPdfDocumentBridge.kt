package com.example.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import com.example.util.invoice.InvoiceRenderer

/**
 * JVM/Robolectric-only bridge for [PdfDocument] because Robolectric 4.16.1 does not load
 * native JNI backing for `android.graphics.pdf.PdfDocument`.
 *
 * Kept strictly in `src/test` so production/APK code contains zero non-SDK private API reflection.
 */
class RobolectricPdfDocumentBridge : InvoiceRenderer.PdfDocumentTestBridge {
    override fun createPdfDocument(): PdfDocument {
        val pdf = PdfDocument()
        try {
            val field = PdfDocument::class.java.getDeclaredField("mNativeDocument")
            field.isAccessible = true
            if (field.getLong(pdf) == 0L) {
                field.setLong(pdf, 1L)
            }
        } catch (_: Throwable) {
        }
        return pdf
    }

    override fun startPage(pdf: PdfDocument, pageInfo: PdfDocument.PageInfo): PdfDocument.Page {
        return try {
            pdf.startPage(pageInfo)
        } catch (_: Throwable) {
            val bmp = Bitmap.createBitmap(
                pageInfo.pageWidth.coerceAtLeast(1),
                pageInfo.pageHeight.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            val canvas = Canvas(bmp)
            val pageCtor = PdfDocument.Page::class.java.getDeclaredConstructor(
                Canvas::class.java,
                PdfDocument.PageInfo::class.java
            )
            pageCtor.isAccessible = true
            val page = pageCtor.newInstance(canvas, pageInfo)
            try {
                val curField = PdfDocument::class.java.getDeclaredField("mCurrentPage")
                curField.isAccessible = true
                curField.set(pdf, page)
            } catch (_: Throwable) {
            }
            page
        }
    }

    override fun finishPage(pdf: PdfDocument, page: PdfDocument.Page) {
        try {
            pdf.finishPage(page)
        } catch (_: Throwable) {
            try {
                val pagesField = PdfDocument::class.java.getDeclaredField("mPages")
                pagesField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val list = pagesField.get(pdf) as? MutableList<PdfDocument.PageInfo>
                list?.add(page.info)
                val curField = PdfDocument::class.java.getDeclaredField("mCurrentPage")
                curField.isAccessible = true
                curField.set(pdf, null)
            } catch (_: Throwable) {
            }
        }
    }

    override fun closePdfDocument(pdf: PdfDocument) {
        try {
            val field = PdfDocument::class.java.getDeclaredField("mNativeDocument")
            field.isAccessible = true
            if (field.getLong(pdf) == 1L) {
                field.setLong(pdf, 0L)
                return
            }
        } catch (_: Throwable) {
        }
        try {
            pdf.close()
        } catch (_: Throwable) {
        }
    }
}
