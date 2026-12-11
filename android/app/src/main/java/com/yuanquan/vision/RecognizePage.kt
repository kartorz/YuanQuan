package com.yuanquan.vision

import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Recognition screen: pick or shoot a photo and the trained model labels it right away,
 * the way a normal image-recognition app does.
 */
class RecognizePage(host: MainActivity, saved: Bundle?) : AppPage(host) {
    private lateinit var modelText: TextView
    private lateinit var preview: ImageView
    private lateinit var topName: TextView
    private lateinit var topScore: TextView
    private lateinit var others: TextView
    private var photo: File? = null
    private var lastScores: List<Pair<String, Float>>? = null

    init {
        build("识别") { column ->
            modelText = text("当前模型：读取中…", 14f, 0xFF66717E.toInt())
            column.addView(modelText)
            preview = ImageView(host).apply {
                adjustViewBounds = false
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "待识别的照片"
                setBackgroundColor(0xFFE1E8F0.toInt())
            }
            column.addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, dp(300)).apply {
                topMargin = dp(8)
            })

            val row = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            row.addView(rowButton("拍照") { host.capture(this) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(8) })
            row.addView(rowButton("从相册选择") { host.pick(this) },
                LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            column.addView(row)

            val result = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.BOTTOM
                setPadding(0, dp(22), 0, 0)
            }
            topName = TextView(host).apply {
                text = "等待照片"
                textSize = 30f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFF1B2430.toInt())
            }
            topScore = TextView(host).apply {
                textSize = 30f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(0xFF1565C0.toInt())
                setPadding(dp(12), 0, 0, 0)
            }
            result.addView(topName, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            result.addView(topScore, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            column.addView(result)

            others = text("", 16f, 0xFF3A4A5A.toInt())
            others.setLineSpacing(dp(4).toFloat(), 1f)
            column.addView(others)
            column.addView(text("分数只表示模型在已知类别中的倾向，未知物体也可能得高分。", 13f,
                0xFF8A95A1.toInt()))
        }
        setStatus("拍一张照片或从相册选择，会自动识别")
        saved?.let { restoreState(it) }
        refresh()
    }

    private fun rowButton(value: String, onClick: () -> Unit) = Button(host).apply {
        text = value
        controls.add(this)
        setOnClickListener {
            runCatching { onClick() }.onFailure { setStatus("操作失败：${it.message}") }
        }
    }

    override fun onPhotoReady(file: File) {
        photo?.takeIf { it != file }?.delete()
        photo = file
        preview.setImageBitmap(BitmapFactory.decodeFile(file.path))
        topName.text = "识别中…"
        topScore.text = ""
        others.text = ""
        if (!host.model.ready) {
            topName.text = "还没有可用的模型"
            others.text = "请回到主页进入「训练」，连接电脑并下载模型后再识别。"
            setStatus("未加载模型，无法识别")
            return
        }
        host.work(this, "正在识别…", { host.model.scores(file) }) { scores ->
            show(scores)
            setStatus("识别完成；请对照真实情况判断结果是否可信")
        }
    }

    private fun show(scores: List<Pair<String, Float>>) {
        val best = scores.firstOrNull() ?: return
        lastScores = scores
        topName.text = best.first
        topScore.text = "%.1f%%".format(best.second * 100)
        others.text = scores.drop(1).take(2)
            .joinToString("\n") { "${it.first}：${"%.1f".format(it.second * 100)}%" }
    }

    override fun saveState(out: Bundle) {
        out.putString("photo", photo?.path)
        lastScores?.let { scores ->
            out.putStringArrayList("labels", ArrayList(scores.map { it.first }))
            out.putFloatArray("scores", scores.map { it.second }.toFloatArray())
        }
    }

    override fun restoreState(saved: Bundle) {
        val file = saved.getString("photo")?.let { File(it).takeIf { path -> path.exists() } } ?: return
        photo = file
        preview.setImageBitmap(BitmapFactory.decodeFile(file.path))
        val names = saved.getStringArrayList("labels")
        val scores = saved.getFloatArray("scores")
        if (names != null && scores != null && names.size == scores.size) {
            show(names.indices.map { names[it] to scores[it] })
            setStatus("已恢复上次的识别结果；重新拍照或选图即可再次识别")
        } else {
            topName.text = "等待照片"
        }
    }

    override fun refresh() {
        if (::modelText.isInitialized) {
            modelText.text = if (host.model.ready) {
                "当前模型：${host.model.version}"
            } else {
                "当前模型：未下载（请先到「训练」页更新模型）"
            }
        }
    }
}