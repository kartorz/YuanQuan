package com.yuanquan.vision

import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Landing screen with two large icon buttons: training and recognition. */
class HomePage(host: MainActivity) : AppPage(host) {
    private lateinit var modelText: TextView

    init {
        build(null) { column ->
            column.addView(TextView(host).apply {
                text = "源泉图像识别系统"
                textSize = 30f
                setTextColor(0xFF1B2430.toInt())
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(24), 0, dp(4))
            })
            column.addView(TextView(host).apply {
                text = "手机拍照采集，电脑训练模型，手机离线识别。请选择要做的事："
                textSize = 15f
                setTextColor(0xFF66717E.toInt())
                setPadding(0, 0, 0, dp(24))
            })
            card(column, R.drawable.ic_train, "训练",
                "连接电脑，拍照或选图并标注，上传数据、更新模型") { host.openTrain() }
            card(column, R.drawable.ic_recognize, "识别",
                "拍一张照片或从相册选择，直接用当前模型识别") { host.openRecognize() }
            modelText = TextView(host).apply {
                textSize = 14f
                setTextColor(0xFF8A95A1.toInt())
                setPadding(0, dp(10), 0, 0)
            }
            column.addView(modelText)
        }
        setStatus("拍照 → 标注上传 → 电脑训练 → 更新模型 → 离线识别")
        refresh()
    }

    private fun card(
        column: LinearLayout,
        icon: Int,
        title: String,
        hint: String,
        onClick: () -> Unit
    ) {
        val card = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundResource(R.drawable.card_button)
            setPadding(dp(16), dp(18), dp(16), dp(18))
            isClickable = true
            isFocusable = true
            contentDescription = title
            setOnClickListener {
                runCatching { onClick() }.onFailure { setStatus("操作失败：${it.message}") }
            }
        }
        card.addView(ImageView(host).apply {
            setImageResource(icon)
            contentDescription = null
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
        })
        card.addView(TextView(host).apply {
            text = title
            textSize = 24f
            setTextColor(0xFF1B2430.toInt())
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(2))
        })
        card.addView(TextView(host).apply {
            text = hint
            textSize = 14f
            setTextColor(0xFF66717E.toInt())
            gravity = Gravity.CENTER
        })
        column.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, dp(186)).apply {
            bottomMargin = dp(18)
        })
    }

    override fun refresh() {
        if (::modelText.isInitialized) {
            modelText.text = if (host.model.ready) {
                "当前模型：${host.model.version}"
            } else {
                "还没有可用的模型。先进入「训练」连接电脑并更新模型。"
            }
        }
    }
}