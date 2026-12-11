package com.yuanquan.vision

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Bundle
import android.text.InputType
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import java.io.File

/** The original main screen: connect, capture, label, upload and install a model. */
class TrainPage(host: MainActivity, saved: Bundle?) : AppPage(host) {
    private lateinit var address: EditText
    private lateinit var token: EditText
    private lateinit var labels: Spinner
    private lateinit var preview: ImageView
    private lateinit var modelVersion: TextView
    private var selectedPhoto: File? = null
    private var photoSaved = false

    init {
        val preferences = host.getSharedPreferences("connection", Context.MODE_PRIVATE)
        build("训练") { column ->
            address = EditText(host).apply {
                hint = "电脑地址：http://192.168.1.10:8765"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                setSingleLine()
                setText(preferences.getString("address", ""))
            }
            column.addView(address, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.add(address)
            token = EditText(host).apply {
                hint = "电脑启动时显示的连接口令"
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setSingleLine()
                setText(preferences.getString("token", ""))
            }
            column.addView(token, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.add(token)
            labels = Spinner(host)
            column.addView(labels, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            controls.add(labels)
            val savedLabels = JSONArray(
                preferences.getString("labels", "[\"cat\",\"dog\",\"rooster\",\"chair\",\"table\"]")
            )
            setLabels(List(savedLabels.length()) { savedLabels.getString(it) })
            labels.setSelection(saved?.getInt("labelIndex", 0) ?: 0, false)

            action(column, "连接电脑 / 同步标签") {
                val api = api()
                host.work(this, "正在连接电脑…", { api.labels() }) { received ->
                    setLabels(received)
                    preferences.edit().putString("labels", JSONArray(received).toString()).apply()
                    setStatus("已连接，收到 ${received.size} 个标签")
                }
            }
            action(column, "拍照") { host.capture(this) }
            action(column, "从相册选择") { host.pick(this) }
            preview = ImageView(host).apply {
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "当前待标注的照片"
            }
            column.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, dp(300)))
            column.addView(text("请手动选择真实标签。预测结果不会自动充当训练标签。", 14f,
                0xFF66717E.toInt()))
            action(column, "保存照片与所选标签") {
                val file = requireNotNull(selectedPhoto) { "请先拍照或选择图片" }
                require(!photoSaved) { "这张照片已保存；如需重新标注，请在电脑端使用 relabel" }
                val label = labels.selectedItem?.toString().orEmpty()
                host.work(this, "正在保存…", { host.store.save(file, label); queueSummary() }) {
                    photoSaved = true
                    setStatus("已保存为 $label。$it")
                }
            }
            action(column, "上传所有待传照片") {
                val api = api()
                host.work(this, "正在上传，已保存的照片会在失败后保留…", {
                    val pending = host.store.all().filterNot { it.uploaded }
                    var count = 0
                    for (record in pending) {
                        api.upload(record, host.store.image(record))
                        host.store.markUploaded(record)
                        count++
                    }
                    "本次上传 $count 张。${queueSummary()}"
                }) { setStatus(it) }
            }
            action(column, "下载 / 更新电脑训练的模型") {
                val api = api()
                host.work(this, "正在下载和校验模型…", {
                    val bundle = File.createTempFile("model-", ".zip", host.cacheDir)
                    try {
                        api.downloadModel(bundle)
                        host.model.install(bundle)
                        host.model.version
                    } finally {
                        bundle.delete()
                    }
                }) {
                    modelVersion.text = "当前模型：$it"
                    setStatus("模型更新成功，现在可以到主页进入「识别」")
                }
            }
            modelVersion = text("当前模型：读取中…", 15f, 0xFF3A4A5A.toInt())
            column.addView(modelVersion)
        }
        setStatus("准备就绪")
        saved?.let { restoreState(it) }
        refresh()
    }

    private fun api(): LabApi {
        val base = address.text.toString().trim()
        val secret = token.text.toString().trim()
        val api = LabApi(base, secret)
        host.getSharedPreferences("connection", Context.MODE_PRIVATE).edit()
            .putString("address", base).putString("token", secret).apply()
        return api
    }

    private fun setLabels(values: List<String>) {
        labels.adapter = ArrayAdapter(host, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun queueSummary(): String {
        val all = host.store.all()
        return "本机共 ${all.size} 张，待上传 ${all.count { !it.uploaded }} 张"
    }

    override fun onPhotoReady(file: File) {
        selectedPhoto?.takeIf { it != file }?.delete()
        selectedPhoto = file
        preview.setImageBitmap(BitmapFactory.decodeFile(file.path))
        photoSaved = false
        setStatus("照片已准备好，请选择真实标签并保存")
    }

    override fun refresh() {
        if (::modelVersion.isInitialized) {
            modelVersion.text = "当前模型：${if (host.model.ready) host.model.version else "未下载"}"
        }
    }

    override fun saveState(out: Bundle) {
        out.putString("selectedPhoto", selectedPhoto?.path)
        out.putBoolean("photoSaved", photoSaved)
        out.putInt("labelIndex", labels.selectedItemPosition)
    }

    override fun restoreState(saved: Bundle) {
        val wasSaved = saved.getBoolean("photoSaved", false)
        val file = saved.getString("selectedPhoto")?.let { File(it).takeIf { path -> path.exists() } }
        if (file != null) {
            onPhotoReady(file)
            photoSaved = wasSaved
            if (wasSaved) setStatus("已恢复上次的照片；这张已保存，可继续上传")
        } else {
            photoSaved = wasSaved
        }
    }
}