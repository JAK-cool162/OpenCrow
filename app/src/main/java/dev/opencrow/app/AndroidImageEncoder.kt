package dev.opencrow.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.opencrow.agent.EncodedImage
import dev.opencrow.agent.ImageEncoder
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Shrinks images before they go to the model. DeepSeek resizes anything larger than about
 * 1300x1300 pixels anyway and caps an image at 1024 tokens, so sending more only wastes
 * upload time and storage in the chat.
 */
object AndroidImageEncoder : ImageEncoder {
    private const val MAX_SIDE = 1600

    override fun encode(file: File): EncodedImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = MAX_SIDE.toFloat() / maxOf(decoded.width, decoded.height)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true) else decoded
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return EncodedImage("image/jpeg", out.toByteArray(), bmp.width, bmp.height)
    }
}
