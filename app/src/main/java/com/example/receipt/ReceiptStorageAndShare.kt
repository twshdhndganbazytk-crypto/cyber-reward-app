package com.example.receipt

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class ReceiptExportFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String
) {
    PNG("png", "image/png", "تصویر رسید (PNG)")
}

data class ReceiptExportResult(
    val format: ReceiptExportFormat,
    val fileName: String,
    val uri: Uri,
    val savedLocationMessage: String
)

/**
 * 100% offline image-only receipt exporter & FileProvider share manager.
 * Uses scoped Android MediaStore APIs — ZERO broad storage permissions needed.
 */
object ReceiptStorageAndShare {

    private const val IMAGE_ALBUM_PATH = "Pictures/ReqabatReceipts"
    private const val SHARE_DIR_NAME = "shared_receipts"

    fun buildFileName(receipt: PaymentReceipt): String {
        val cleanTrack = receipt.trackingNumber
            .replace(Regex("[^a-zA-Z0-9_-]"), "")
            .take(24)
            .ifBlank { receipt.receiptId.take(12) }
        return "receipt_${cleanTrack}.png"
    }

    fun buildShareCaption(receipt: PaymentReceipt): String {
        return buildString {
            appendLine("✅ رسید پرداخت موفق — رقابت کن، جایزه ببر")
            appendLine("مبلغ: ${PersianDateFormatter.formatAmountToman(receipt.amountToman)}")
            appendLine("تاریخ و ساعت: ${receipt.formattedDateTime}")
            appendLine("شماره پیگیری: ${receipt.trackingNumber}")
            appendLine("شناسه تراکنش: ${receipt.transactionId}")
            append("توضیحات: ${receipt.description}")
        }
    }

    suspend fun saveToGallery(
        context: Context,
        receipt: PaymentReceipt
    ): Result<ReceiptExportResult> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = buildFileName(receipt)
            val cacheFile = renderToCacheFile(context, receipt, fileName).getOrThrow()
            val uri = writeImageToMediaStore(context, cacheFile, fileName)
            ReceiptExportResult(
                format = ReceiptExportFormat.PNG,
                fileName = fileName,
                uri = uri,
                savedLocationMessage = "تصویر رسید در گالری (Pictures/ReqabatReceipts) ذخیره شد."
            )
        }
    }

    suspend fun prepareShareIntent(
        context: Context,
        receipt: PaymentReceipt
    ): Result<Intent> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = buildFileName(receipt)
            val cacheFile = renderToCacheFile(context, receipt, fileName).getOrThrow()
            val authority = "${context.packageName}.receipt_fileprovider"
            val shareUri = FileProvider.getUriForFile(context, authority, cacheFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = ReceiptExportFormat.PNG.mimeType
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_TEXT, buildShareCaption(receipt))
                putExtra(Intent.EXTRA_SUBJECT, "رسید پرداخت — رقابت کن، جایزه ببر")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(sendIntent, "اشتراک‌گذاری تصویر رسید")
        }
    }

    fun renderToCacheFile(
        context: Context,
        receipt: PaymentReceipt,
        fileName: String = buildFileName(receipt)
    ): Result<File> = runCatching {
        val dir = File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
        val outFile = File(dir, fileName)
        val typeface = ReceiptBitmapRenderer.loadTypeface(context)
        val logo = ReceiptBitmapRenderer.loadLogoBitmap(context)

        try {
            val bmp = ReceiptBitmapRenderer.renderFrame(
                context = context,
                receipt = receipt,
                progress = 1f,
                width = ReceiptBitmapRenderer.DEFAULT_PNG_WIDTH,
                height = ReceiptBitmapRenderer.DEFAULT_PNG_HEIGHT,
                cachedTypeface = typeface,
                cachedLogo = logo
            )
            try {
                FileOutputStream(outFile).use { fos ->
                    check(bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)) {
                        "ذخیره تصویر رسید (PNG) ناموفق بود."
                    }
                }
            } finally {
                bmp.recycle()
            }
            outFile
        } finally {
            logo?.recycle()
        }
    }

    private fun writeImageToMediaStore(
        context: Context,
        sourceFile: File,
        displayName: String
    ): Uri {
        val resolver = context.contentResolver
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, ReceiptExportFormat.PNG.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, IMAGE_ALBUM_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection, values)
                ?: throw IllegalStateException("ایجاد فایل تصویر در گالری (MediaStore) ناموفق بود.")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    sourceFile.inputStream().use { input -> input.copyTo(out) }
                } ?: throw IllegalStateException("امکان نوشتن تصویر در گالری وجود ندارد.")
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                return uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            // API 24-28 fallback: scoped app-specific external pictures directory (no permission required)
            val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            val albumDir = File(baseDir, "ReqabatReceipts").apply { mkdirs() }
            val destFile = File(albumDir, displayName)
            sourceFile.copyTo(destFile, overwrite = true)
            val authority = "${context.packageName}.receipt_fileprovider"
            return FileProvider.getUriForFile(context, authority, destFile)
        }
    }
}
