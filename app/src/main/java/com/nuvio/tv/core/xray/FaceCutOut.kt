package com.nuvio.tv.core.xray

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val FACE_SIZE_PX = 400
private const val FACE_JPEG_QUALITY = 85

/** The face at [box] (thousandths of the picture) with a little around it, as a square JPEG. */
internal suspend fun cutOutFace(jpeg: ByteArray, box: List<Int>): ByteArray? = withContext(Dispatchers.Default) {
    val picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return@withContext null
    val (left, top, side) = faceSquare(picture.width, picture.height, box)
    val face = Bitmap.createScaledBitmap(
        Bitmap.createBitmap(picture, left, top, side, side),
        FACE_SIZE_PX,
        FACE_SIZE_PX,
        true
    )
    val out = ByteArrayOutputStream()
    if (face.compress(Bitmap.CompressFormat.JPEG, FACE_JPEG_QUALITY, out)) out.toByteArray() else null
}

/** Left, top and side in pixels of a square one and a half times as large as the face, inside the picture. */
internal fun faceSquare(width: Int, height: Int, box: List<Int>): Triple<Int, Int, Int> {
    val (x, w) = box[0] * width / 1000f to box[2] * width / 1000f
    val (y, h) = box[1] * height / 1000f to box[3] * height / 1000f
    val largest = minOf(width, height)
    val side = (maxOf(w, h) * 1.5f).roundToInt().coerceIn(minOf(8, largest), largest)
    val left = (x + w / 2 - side / 2f).roundToInt().coerceIn(0, width - side)
    val top = (y + h / 2 - side / 2f).roundToInt().coerceIn(0, height - side)
    return Triple(left, top, side)
}
