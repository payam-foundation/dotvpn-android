// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.resume

/** First QR payload in the picked image, or null when none decodes. */
internal suspend fun readQrPayload(ctx: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
    val scanner = BarcodeScanning.getClient(
        BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
    )
    try {
        val image = InputImage.fromFilePath(ctx, uri)
        suspendCancellableCoroutine<String?> { cont ->
            scanner.process(image)
                .addOnSuccessListener { codes -> cont.resume(codes.firstNotNullOfOrNull { it.rawValue }) }
                .addOnFailureListener { cont.resume(null) }
        }
    } catch (_: IOException) {
        null
    } finally {
        scanner.close()
    }
}
