// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume

private fun qrClient() = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
)

private suspend fun decodeQr(image: InputImage): String? {
    val scanner = qrClient()
    return try {
        suspendCancellableCoroutine { cont ->
            scanner.process(image)
                .addOnSuccessListener { codes -> cont.resume(codes.firstNotNullOfOrNull { it.rawValue }) }
                .addOnFailureListener { cont.resume(null) }
        }
    } finally {
        scanner.close()
    }
}

/** First QR payload in the picked image, or null when none decodes. */
internal suspend fun readQrPayload(ctx: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    try {
        decodeQr(InputImage.fromFilePath(ctx, uri))
    } catch (_: IOException) {
        null
    }
}

/** First QR payload in a bitmap (clipboard paste / drag-drop), or null. */
internal suspend fun readQrPayload(bitmap: Bitmap): String? = withContext(Dispatchers.IO) {
    decodeQr(InputImage.fromBitmap(bitmap, 0))
}

/** Decode a QR from the first image item on the clipboard, if any. */
internal suspend fun readQrFromClipboard(ctx: Context): String? = withContext(Dispatchers.IO) {
    val cm = ctx.getSystemService(ClipboardManager::class.java) ?: return@withContext null
    val clip = cm.primaryClip ?: return@withContext null
    bitmapFromClip(ctx, clip)?.let { bmp ->
        try {
            readQrPayload(bmp)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }
}

/** Load a bitmap from a content/file URI for QR decode. */
internal fun loadBitmap(ctx: Context, uri: Uri): Bitmap? = try {
    if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { decoder, _, _ ->
            // ML Kit rejects HARDWARE bitmaps; force a software copy.
            decoder.isMutableRequired = true
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        @Suppress("DEPRECATION")
        MediaStore.Images.Media.getBitmap(ctx.contentResolver, uri)
    }
} catch (_: Exception) {
    null
}

private fun bitmapFromClip(ctx: Context, clip: ClipData): Bitmap? {
    for (i in 0 until clip.itemCount) {
        val item = clip.getItemAt(i)
        val uri = item.uri
        if (uri != null) {
            val type = ctx.contentResolver.getType(uri).orEmpty()
            if (type.startsWith("image/") || type.isEmpty()) {
                loadBitmap(ctx, uri)?.let { return it }
            }
        }
    }
    return null
}
