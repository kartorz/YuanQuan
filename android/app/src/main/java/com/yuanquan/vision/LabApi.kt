package com.yuanquan.vision

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/** No network requests on the UI thread. No automatic clear-text internet endpoint. */
class LabApi(address: String, private val token: String) {
    private val base = address.trim().trimEnd('/')

    init {
        val uri = URI(base)
        require(uri.scheme in listOf("http", "https") && uri.host != null &&
            uri.userInfo == null && uri.rawQuery == null && uri.fragment == null &&
            uri.path.orEmpty().isEmpty()) { "地址格式例如 http://192.168.1.10:8765" }
        require(token.isNotBlank()) { "请填写电脑显示的连接口令" }
    }

    private fun connection(path: String): HttpURLConnection =
        (URI(base + path).toURL().openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 60_000
            instanceFollowRedirects = false
            setRequestProperty("Authorization", "Bearer $token")
        }

    private fun checkResponse(connection: HttpURLConnection) {
        if (connection.responseCode !in 200..299) {
            val text = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val message = runCatching { JSONObject(text).getString("error") }.getOrDefault(text.take(200))
            error("HTTP ${connection.responseCode}：$message")
        }
    }

    fun labels(): List<String> {
        val connection = connection("/labels")
        try {
            checkResponse(connection)
            val array = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                .getJSONArray("labels")
            return List(array.length()) { array.getString(it) }
        } finally { connection.disconnect() }
    }

    fun upload(record: PhotoRecord, file: File) {
        fun encoded(value: String) = URLEncoder.encode(value, "UTF-8")
        val connection = connection("/photos?label=${encoded(record.label)}&captured_at=${encoded(record.capturedAt)}")
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "image/jpeg")
            connection.setFixedLengthStreamingMode(file.length())
            connection.outputStream.use { output -> file.inputStream().use { it.copyTo(output) } }
            checkResponse(connection)
            connection.inputStream.use { it.readBytes() }
        } finally { connection.disconnect() }
    }

    fun downloadModel(destination: File) {
        val connection = connection("/model")
        try {
            checkResponse(connection)
            connection.inputStream.use { input ->
                destination.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        total += size
                        require(total <= 32L * 1024 * 1024) { "模型包过大" }
                        output.write(buffer, 0, size)
                    }
                }
            }
        } finally { connection.disconnect() }
    }
}
