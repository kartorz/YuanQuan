package com.yuanquan.vision

import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val controls = mutableListOf<View>()
    private lateinit var store: PhotoStore
    private lateinit var model: ModelRunner
    private lateinit var address: EditText
    private lateinit var token: EditText
    private lateinit var labels: Spinner
    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var prediction: TextView
    private lateinit var modelVersion: TextView
    private var selectedPhoto: File? = null
    private var cameraFile: File? = null
    private var photoSaved = false
    private var activeJobs = 0

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile
        if (success && file != null) {
            importPhoto(Uri.fromFile(file)) { file.delete() }
        } else {
            file?.delete()
            status.text = "已取消拍照"
        }
        cameraFile = null
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PhotoStore(applicationContext)
        model = ModelRunner(applicationContext)
        val preferences = getSharedPreferences("connection", MODE_PRIVATE)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
            setOnApplyWindowInsetsListener { view, insets ->
                @Suppress("DEPRECATION")
                view.setPadding(24 + insets.systemWindowInsetLeft, 24 + insets.systemWindowInsetTop,
                    24 + insets.systemWindowInsetRight, 24 + insets.systemWindowInsetBottom)
                insets
            }
        }
        setContentView(ScrollView(this).apply { addView(column) })
        fun text(value: String, size: Float = 16f): TextView = TextView(this).apply {
            text = value
            textSize = size
            setPadding(0, 16, 0, 12)
            column.addView(this)
        }
        fun button(value: String, action: () -> Unit) = Button(this).apply {
            text = value
            column.addView(this)
            controls.add(this)
            setOnClickListener {
                try { action() } catch (exception: Exception) {
                    status.text = "操作失败：${exception.message}"
                }
            }
        }
        text("源泉图像识别系统", 26f)
        text("拍照 → 人工确认标签 → 上传 → 电脑训练 → 更新模型 → 再试一次")
        address = EditText(this).apply {
            hint = "电脑地址：http://192.168.1.10:8765"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(preferences.getString("address", ""))
            column.addView(this)
            controls.add(this)
        }
        token = EditText(this).apply {
            hint = "电脑启动时显示的连接口令"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
            setText(preferences.getString("token", ""))
            column.addView(this)
            controls.add(this)
        }
        labels = Spinner(this).apply { column.addView(this); controls.add(this) }
        val savedLabels = JSONArray(preferences.getString("labels", "[\"cat\",\"dog\",\"rooster\",\"chair\",\"table\"]"))
        setLabels(List(savedLabels.length()) { savedLabels.getString(it) })
        labels.setSelection(savedInstanceState?.getInt("labelIndex", 0) ?: 0)
        button("连接电脑 / 同步标签") {
            val api = api()
            work("正在连接电脑…", { api.labels() }) { received ->
                setLabels(received)
                preferences.edit().putString("labels", JSONArray(received).toString()).apply()
                status.text = "已连接，收到 ${received.size} 个标签"
            }
        }
        button("拍照") {
            val directory = File(cacheDir, "camera").apply { mkdirs() }
            cameraFile = File.createTempFile("capture-", ".jpg", directory)
            camera.launch(FileProvider.getUriForFile(this, "$packageName.files", cameraFile!!))
        }
        button("从相册选择") { gallery.launch("image/*") }
        preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "当前待标注或识别的照片"
            column.addView(this, LinearLayout.LayoutParams(-1, 550))
        }
        text("请手动选择真实标签。预测结果不会自动充当训练标签。")
        button("保存照片与所选标签") {
            val file = requireNotNull(selectedPhoto) { "请先拍照或选择图片" }
            require(!photoSaved) { "这张照片已保存；如需重新标注，请在电脑端使用 relabel" }
            val label = labels.selectedItem?.toString().orEmpty()
            work("正在保存…", { store.save(file, label); queueSummary() }) {
                photoSaved = true
                status.text = "已保存为 $label。$it"
            }
        }
        button("上传所有待传照片") {
            val api = api()
            work("正在上传，已保存的照片会在失败后保留…", {
                val pending = store.all().filterNot { it.uploaded }
                var count = 0
                for (record in pending) {
                    api.upload(record, store.image(record))
                    store.markUploaded(record)
                    count++
                }
                "本次上传 $count 张。${queueSummary()}"
            }) { status.text = it }
        }
        button("下载 / 更新电脑训练的模型") {
            val api = api()
            work("正在下载和校验模型…", {
                val bundle = File.createTempFile("model-", ".zip", cacheDir)
                try { api.downloadModel(bundle); model.install(bundle); model.version }
                finally { bundle.delete() }
            }) {
                modelVersion.text = "当前模型：$it"
                prediction.text = "模型已更新，请重新识别照片。"
                status.text = "模型更新成功，现在可以离线识别"
            }
        }
        button("用当前模型离线识别") {
            val file = requireNotNull(selectedPhoto) { "请先拍照或选择图片" }
            work("正在识别…", { model.predict(file) }) {
                prediction.text = it
                status.text = "识别完成；请对照真实标签决定下一轮补拍什么"
            }
        }
        modelVersion = text("当前模型：读取中…")
        prediction = text("尚未识别")
        status = text("准备就绪")
        savedInstanceState?.getString("cameraFile")?.let { cameraFile = File(it) }
        savedInstanceState?.getString("selectedPhoto")?.let {
            val file = File(it)
            if (file.exists()) showPhoto(file)
        }
        photoSaved = savedInstanceState?.getBoolean("photoSaved", false) ?: false
        work("读取本地数据…", {
            val error = runCatching { model.loadSaved() }.exceptionOrNull()
            Triple(model.version, queueSummary(), error?.message)
        }) { (version, summary, error) ->
            modelVersion.text = "当前模型：$version"
            status.text = if (error == null) summary else "$summary\n本地模型无法读取，请重新下载：$error"
        }
    }

    private fun api(): LabApi {
        val base = address.text.toString().trim()
        val secret = token.text.toString().trim()
        val api = LabApi(base, secret)
        getSharedPreferences("connection", MODE_PRIVATE).edit()
            .putString("address", base).putString("token", secret).apply()
        return api
    }

    private fun setLabels(values: List<String>) {
        labels.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, values).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun queueSummary(): String {
        val all = store.all()
        return "本机共 ${all.size} 张，待上传 ${all.count { !it.uploaded }} 张"
    }

    private fun importPhoto(uri: Uri, after: () -> Unit = {}) {
        work("正在处理照片方向与尺寸…", {
            try { store.normalize(uri) } finally { after() }
        }) { file ->
            selectedPhoto?.takeIf { it != file }?.delete()
            showPhoto(file)
            photoSaved = false
            prediction.text = "尚未识别"
            status.text = "照片已准备好，请选择真实标签并保存"
        }
    }

    private fun showPhoto(file: File) {
        selectedPhoto = file
        preview.setImageBitmap(BitmapFactory.decodeFile(file.path))
    }

    private fun <T> work(message: String, task: () -> T, done: (T) -> Unit) {
        status.text = message
        activeJobs++
        controls.forEach { it.isEnabled = false }
        worker.execute {
            val result = runCatching(task)
            runOnUiThread {
                if (!isDestroyed) {
                    activeJobs--
                    controls.forEach { it.isEnabled = activeJobs == 0 }
                    result.fold(done) { status.text = "操作失败：${it.message}\n已保存的照片和原有模型仍可继续使用。" }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedPhoto", selectedPhoto?.path)
        outState.putString("cameraFile", cameraFile?.path)
        outState.putBoolean("photoSaved", photoSaved)
        outState.putInt("labelIndex", labels.selectedItemPosition)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        worker.execute { model.close() }
        worker.shutdown()
        super.onDestroy()
    }
}
