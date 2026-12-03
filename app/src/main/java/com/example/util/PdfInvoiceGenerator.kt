package com.example.util

import android.content.Context
import com.example.data.model.ProductEntity
import com.example.data.model.PurchaseEntity
import com.example.data.model.PurchaseItemEntity
import com.example.data.model.SaleEntity
import com.example.data.model.SaleItemEntity
import com.example.data.model.StoreSettingsEntity
import com.example.util.invoice.InvoiceDocument
import com.example.util.invoice.InvoiceRenderer
import java.io.File

object PdfInvoiceGenerator {

    fun generateInvoicePdf(
        context: Context,
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        settings: StoreSettingsEntity
    ): File? {
        return generateInvoicePdf(
            context = context,
            sale = sale,
            items = items,
            settings = settings,
            customerPhone = "",
            productsById = emptyMap(),
            isReprint = false
        )
    }

    fun generateInvoicePdf(
        context: Context,
        sale: SaleEntity,
        items: List<SaleItemEntity>,
        settings: StoreSettingsEntity,
        customerPhone: String = "",
        productsById: Map<String, ProductEntity> = emptyMap(),
        isReprint: Boolean = false
    ): File? {
        val doc = InvoiceDocument.fromSale(
            sale = sale,
            items = items,
            settings = settings,
            customerPhone = customerPhone,
            productsById = productsById,
            isReprint = isReprint
        )
        return InvoiceRenderer.renderToPdfFile(context, doc, settings)
    }

    fun generatePurchaseInvoicePdf(
        context: Context,
        purchase: PurchaseEntity,
        items: List<PurchaseItemEntity>,
        settings: StoreSettingsEntity,
        supplierPhone: String = "",
        userName: String = "",
        productsById: Map<String, ProductEntity> = emptyMap(),
        isReprint: Boolean = false
    ): File? {
        val doc = InvoiceDocument.fromPurchase(
            purchase = purchase,
            items = items,
            settings = settings,
            supplierPhone = supplierPhone,
            userName = userName,
            productsById = productsById,
            isReprint = isReprint
        )
        return InvoiceRenderer.renderToPdfFile(context, doc, settings)
    }

    fun generateInvoicePdf(
        context: Context,
        document: InvoiceDocument,
        settings: StoreSettingsEntity
    ): File? {
        return InvoiceRenderer.renderToPdfFile(context, document, settings)
    }

    fun generateInvoicePng(
        context: Context,
        document: InvoiceDocument,
        settings: StoreSettingsEntity
    ): File? {
        return InvoiceRenderer.renderToPngFile(context, document, settings)
    }
}
