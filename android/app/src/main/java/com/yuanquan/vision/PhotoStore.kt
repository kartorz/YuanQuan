package com.yuanquan.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

data class PhotoRecord(val id: String, val label: String, val capturedAt: String, val uploaded: Boolean)

/** App-private originals and JSON sidecars survive closing the app and upload failures. */
class PhotoStore(private val context: Context) {
    private val directory = File(context.filesDir, "photos").apply { mkdirs() }

    fun normalize(uri: Uri): File {
        val temp = File.createTempFile("source-", ".img", context.cacheDir)
        try {
            context.contentResolver.openInputStream(uri).use { input ->
                requireNotNull(input) { "无法读取照片" }
                temp.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 50L * 1024 * 1024) { "请选择小于 50 MB 的照片" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.path, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "不支持的图片" }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
            val bitmap = requireNotNull(BitmapFactory.decodeFile(temp.path,
                BitmapFactory.Options().apply { inSampleSize = sample })) { "无法解码图片" }
            val exif = ExifInterface(temp)
            val matrix = Matrix()
            // AndroidX handles rotations and mirrored EXIF orientations.
            if (exif.isFlipped) matrix.postScale(-1f, 1f)
            matrix.postRotate(exif.rotationDegrees.toFloat())
            val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            val output = File.createTempFile("preview-", ".jpg", context.cacheDir)
            output.outputStream().use { require(upright.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
            if (upright !== bitmap) upright.recycle()
            bitmap.recycle()
            return output
        } finally {
            temp.delete()
        }
    }

    fun save(file: File, label: String): PhotoRecord {
        require(label.isNotBlank()) { "请先选择标签" }
        val record = PhotoRecord(UUID.randomUUID().toString(), label, Instant.now().toString(), false)
        file.copyTo(image(record))
        write(record)
        return record
    }

    fun image(record: PhotoRecord) = File(directory, "${record.id}.jpg")

    private fun write(record: PhotoRecord) {
        val value = JSONObject().put("id", record.id).put("label", record.label)
            .put("captured_at", record.capturedAt).put("uploaded", record.uploaded)
        val target = File(directory, "${record.id}.json")
        val temp = File(directory, "${record.id}.tmp")
        temp.writeText(value.toString())
        check(temp.renameTo(target)) { "保存照片标签失败" }
    }

    fun all(): List<PhotoRecord> = directory.listFiles().orEmpty()
        .filter { it.extension == "json" }.map { file ->
            val value = JSONObject(file.readText())
            PhotoRecord(value.getString("id"), value.getString("label"),
                value.getString("captured_at"), value.getBoolean("uploaded"))
        }.sortedBy { it.capturedAt }

    fun markUploaded(record: PhotoRecord) = write(record.copy(uploaded = true))
}
