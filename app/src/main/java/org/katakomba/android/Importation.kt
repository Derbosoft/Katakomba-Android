package org.katakomba.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import com.google.zxing.RGBLuminanceSource
import java.io.InputStream

/** Lit un .conf, ou l'image d'un QR code, choisi par l'utilisateur. */
object Importation {
    private const val IMAGE_MAX = 20 shl 20
    private const val COTE_MAX = 2000

    fun fichier(c: Context, uri: Uri): Serveur {
        val type = c.contentResolver.getType(uri).orEmpty()
        val nom = nom(c, uri)
        val octets = c.contentResolver.openInputStream(uri)!!.use { lire(it, IMAGE_MAX) }
        val image = if (type.startsWith("image/") || !ressembleAUnTexte(octets)) image(octets) else null
        if (image != null) {
            val texte = qr(image) ?: throw ConfRefusee(listOf(c.getString(R.string.pas_de_qr)))
            return Serveurs.ajouter(c, texte, null)
        }
        return Serveurs.ajouter(c, String(octets, Charsets.UTF_8), nom)
    }

    private fun ressembleAUnTexte(o: ByteArray) = o.take(512).none { it.toInt() == 0 }

    /** Au plus `max` octets, et un de plus : la suite refuse alors le fichier. */
    private fun lire(f: InputStream, max: Int): ByteArray {
        val sortie = java.io.ByteArrayOutputStream()
        val tampon = ByteArray(65536)
        while (sortie.size() <= max) {
            val n = f.read(tampon)
            if (n < 0) break
            sortie.write(tampon, 0, n)
        }
        if (sortie.size() > max) throw ConfRefusee(listOf("fichier trop volumineux"))
        return sortie.toByteArray()
    }

    private fun image(o: ByteArray): Bitmap? {
        val taille = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(o, 0, o.size, taille)
        if (taille.outWidth <= 0) return null
        var pas = 1
        while (maxOf(taille.outWidth, taille.outHeight) / pas > COTE_MAX) pas *= 2
        return BitmapFactory.decodeByteArray(o, 0, o.size, BitmapFactory.Options().apply { inSampleSize = pas })
    }

    private fun qr(b: Bitmap): String? {
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return Qr.lire(RGBLuminanceSource(b.width, b.height, pixels))
    }

    private fun nom(c: Context, uri: Uri): String? =
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
}
