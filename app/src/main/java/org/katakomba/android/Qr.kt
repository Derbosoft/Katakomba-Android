package org.katakomba.android

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

object Qr {
    private val INDICES = mapOf(DecodeHintType.TRY_HARDER to true)

    /** Le texte du QR code, ou null.  Essaie aussi en négatif : beaucoup de
     *  sites en thème sombre affichent le code clair sur fond noir. */
    fun lire(image: LuminanceSource): String? {
        for (source in listOf(image, image.invert())) {
            try {
                return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source)), INDICES).text
            } catch (_: ReaderException) {
                // pas de code dans cette image
            }
        }
        return null
    }
}
