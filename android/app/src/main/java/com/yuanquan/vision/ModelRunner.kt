package com.yuanquan.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipInputStream

/** All methods run on the same worker, so inference never races a model replacement. */
class ModelRunner(private val context: Context) : AutoCloseable {
    private val preferences = context.getSharedPreferences("model", Context.MODE_PRIVATE)
    private val root = File(context.filesDir, "models").apply { mkdirs() }
    private var interpreter: Interpreter? = null
    private var labels = emptyList<String>()
    private var imageSize = 0
    var version: String = "未下载"
        private set
    val ready: Boolean
        get() = interpreter != null

    fun loadSaved() {
        preferences.getString("directory", null)?.let { load(File(root, it)) }
    }

    fun install(bundle: File) {
        val directory = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        val old = preferences.getString("directory", null)
        var installed = false
        try {
            val names = mutableSetOf<String>()
            ZipInputStream(bundle.inputStream()).use { zip ->
                var total = 0L
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(entry.name in setOf("metadata.json", "model.tflite") && names.add(entry.name)) {
                        "模型包包含不支持的文件"
                    }
                    File(directory, entry.name).outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = zip.read(buffer)
                            if (count < 0) break
                            total += count
                            require(total <= 64L * 1024 * 1024) { "解压后的模型过大" }
                            output.write(buffer, 0, count)
                        }
                    }
                    zip.closeEntry()
                }
            }
            require(names.size == 2) { "模型包缺少文件" }
            // Validate everything before replacing the usable model and persistent pointer.
            val candidate = open(directory)
            if (!preferences.edit().putString("directory", directory.name).commit()) {
                candidate.first.close()
                error("保存模型设置失败")
            }
            replace(candidate)
            installed = true
            if (old != null && old != directory.name) File(root, old).deleteRecursively()
        } finally {
            if (!installed) directory.deleteRecursively()
        }
    }

    private fun open(directory: File): Pair<Interpreter, JSONObject> {
        val metadata = JSONObject(File(directory, "metadata.json").readText())
        require(metadata.getInt("schema_version") == 1 &&
            metadata.getString("input") == "float32_rgb_0_255" &&
            metadata.getString("resize") == "nearest_stretch") { "模型格式不兼容" }
        val size = metadata.getInt("image_size")
        require(size in 32..512) { "模型输入尺寸不支持" }
        val bytes = File(directory, "model.tflite").readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        require(hash == metadata.getString("sha256")) { "模型校验失败，请重新下载" }
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes).rewind()
        val candidate = Interpreter(buffer, Interpreter.Options().setNumThreads(2))
        try {
            candidate.allocateTensors()
            val input = candidate.getInputTensor(0)
            val output = candidate.getOutputTensor(0)
            require(input.dataType() == DataType.FLOAT32 && output.dataType() == DataType.FLOAT32 &&
                input.shape().contentEquals(intArrayOf(1, size, size, 3)) &&
                output.shape().contentEquals(intArrayOf(1, metadata.getJSONArray("labels").length())) &&
                metadata.getJSONArray("labels").length() >= 2) { "模型张量格式不兼容" }
            return candidate to metadata
        } catch (exception: Exception) {
            candidate.close()
            throw exception
        }
    }

    private fun load(directory: File) = replace(open(directory))

    private fun replace(candidate: Pair<Interpreter, JSONObject>) {
        interpreter?.close()
        interpreter = candidate.first
        val array = candidate.second.getJSONArray("labels")
        labels = List(array.length()) { array.getString(it) }
        imageSize = candidate.second.getInt("image_size")
        version = candidate.second.getString("run_id")
    }

    /** All labels with their probability, most likely first. */
    fun scores(file: File): List<Pair<String, Float>> {
        val model = requireNotNull(interpreter) { "请先下载训练好的模型" }
        val source = requireNotNull(BitmapFactory.decodeFile(file.path)) { "无法读取照片" }
        val bitmap = Bitmap.createScaledBitmap(source, imageSize, imageSize, false)
        val pixels = IntArray(imageSize * imageSize)
        bitmap.getPixels(pixels, 0, imageSize, 0, 0, imageSize, imageSize)
        val input = ByteBuffer.allocateDirect(imageSize * imageSize * 3 * 4).order(ByteOrder.nativeOrder())
        for (pixel in pixels) {
            input.putFloat(((pixel shr 16) and 255).toFloat())
            input.putFloat(((pixel shr 8) and 255).toFloat())
            input.putFloat((pixel and 255).toFloat())
        }
        input.rewind()
        val output = arrayOf(FloatArray(labels.size))
        model.run(input, output)
        if (bitmap !== source) bitmap.recycle()
        source.recycle()
        return output[0].indices.sortedByDescending { output[0][it] }
            .map { labels[it] to output[0][it] }
    }

    override fun close() { interpreter?.close(); interpreter = null }
}
