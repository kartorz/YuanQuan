package com.yuanquan.vision

import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import java.io.File
import java.util.concurrent.Executors

/**
 * Hosts three pages that share one [ModelRunner]: home, training and recognition.
 * All inference and file work runs on [worker], so the model never races itself.
 */
class MainActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    lateinit var store: PhotoStore
        private set
    lateinit var model: ModelRunner
        private set

    private lateinit var container: FrameLayout
    private var active: AppPage? = null
    private var busy = 0
    private var home: HomePage? = null
    private var train: TrainPage? = null
    private var recognize: RecognizePage? = null
    private var restoredTrain: Bundle? = null
    private var restoredRecognize: Bundle? = null
    private var cameraFile: File? = null
    private var photoOwner: AppPage? = null

    private val camera = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = cameraFile
        val owner = photoOwner
        cameraFile = null
        photoOwner = null
        if (success && file != null) {
            owner?.importPhoto(Uri.fromFile(file)) { file.delete() }
        } else {
            file?.delete()
            owner?.setStatus("已取消拍照")
        }
    }
    private val gallery = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val owner = photoOwner
        photoOwner = null
        if (uri != null && owner != null) owner.importPhoto(uri)
        else owner?.setStatus("已取消选择")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PhotoStore(applicationContext)
        model = ModelRunner(applicationContext)
        restoredTrain = savedInstanceState?.getBundle("train")
        restoredRecognize = savedInstanceState?.getBundle("recognize")
        savedInstanceState?.getString("cameraFile")?.let { cameraFile = File(it) }
        container = FrameLayout(this)
        setContentView(container)
        // The pages are light, so the status bar icons must be dark.
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        // Back from a sub-page returns home; back on home leaves the app.
        onBackPressedDispatcher.addCallback(this) {
            if (active != null && active !== home) {
                goHome()
            } else {
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        }
        when (savedInstanceState?.getString("page")) {
            "train" -> openTrain()
            "recognize" -> openRecognize()
            else -> goHome()
        }
        // A camera result arriving after a rebuild belongs to the restored page.
        if (cameraFile != null) photoOwner = active
        worker.execute {
            val error = runCatching { model.loadSaved() }.exceptionOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (error == null) active?.refresh()
                else active?.setStatus("本地模型无法读取，请重新下载：${error.message}")
            }
        }
    }

    fun goHome() = show(home ?: HomePage(this).also { home = it })

    fun openTrain() = show(
        train ?: TrainPage(this, restoredTrain).also {
            train = it
            restoredTrain = null
        }
    )

    fun openRecognize() = show(
        recognize ?: RecognizePage(this, restoredRecognize).also {
            recognize = it
            restoredRecognize = null
        }
    )

    private fun show(page: AppPage) {
        active = page
        container.removeAllViews()
        container.addView(page.root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // A page added after the first insets dispatch gets no automatic one, so ask for it;
        // otherwise the header would start underneath the status bar.
        ViewCompat.requestApplyInsets(page.root)
        page.setControlsEnabled(busy == 0)
        page.refresh()
    }

    fun capture(owner: AppPage) {
        val directory = File(cacheDir, "camera").apply { mkdirs() }
        cameraFile = File.createTempFile("capture-", ".jpg", directory)
        photoOwner = owner
        camera.launch(FileProvider.getUriForFile(this, "$packageName.files", cameraFile!!))
    }

    fun pick(owner: AppPage) {
        photoOwner = owner
        gallery.launch("image/*")
    }

    fun <T> work(page: AppPage, message: String, task: () -> T, done: (T) -> Unit) {
        page.setStatus(message)
        busy++
        page.setControlsEnabled(false)
        worker.execute {
            val result = runCatching(task)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy--
                if (active === page) page.setControlsEnabled(busy == 0)
                result.fold(done) {
                    page.setStatus("操作失败：${it.message}\n已保存的照片和原有模型仍可继续使用。")
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", when {
            active === train -> "train"
            active === recognize -> "recognize"
            else -> "home"
        })
        outState.putString("cameraFile", cameraFile?.path)
        train?.let { page -> Bundle().also { page.saveState(it); outState.putBundle("train", it) } }
        recognize?.let { page -> Bundle().also { page.saveState(it); outState.putBundle("recognize", it) } }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        worker.execute { model.close() }
        worker.shutdown()
        super.onDestroy()
    }
}
