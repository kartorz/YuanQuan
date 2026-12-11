package com.yuanquan.vision

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File

/**
 * One screen inside [MainActivity]. Pages are kept alive while hidden, so a captured
 * photo and the shared [ModelRunner] survive moving between the home, training and
 * recognition screens.
 */
abstract class AppPage(protected val host: MainActivity) {
    protected val controls = mutableListOf<View>()
    lateinit var root: LinearLayout
        protected set
    lateinit var status: TextView
        private set

    protected fun dp(value: Int) = (value * host.resources.displayMetrics.density).toInt()

    /** Builds a page with an optional back arrow header and a status bar pinned at the bottom. */
    @Suppress("DEPRECATION") // window insets, not the edge-to-edge APIs that need API 30
    protected fun build(title: String?, content: (LinearLayout) -> Unit) {
        root = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF5F7FA.toInt())
            // Every page clears the status bar, including pages without a header.
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                insets
            }
        }
        if (title != null) {
            val header = LinearLayout(host).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                // The root already adds the top inset, so the header only handles sides.
                setOnApplyWindowInsetsListener { view, insets ->
                    view.setPadding(
                        dp(4) + insets.systemWindowInsetLeft,
                        dp(4),
                        dp(16) + insets.systemWindowInsetRight,
                        dp(4)
                    )
                    insets
                }
            }
            header.addView(ImageButton(host).apply {
                setImageResource(R.drawable.ic_back)
                background = null
                contentDescription = "返回主页"
                setPadding(dp(12), dp(12), dp(12), dp(12))
                controls.add(this)
                setOnClickListener { host.goHome() }
            })
            header.addView(TextView(host).apply {
                text = title
                textSize = 20f
                setTextColor(0xFF1B2430.toInt())
                setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(4), 0, 0, 0)
            })
            root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val column = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        root.addView(
            ScrollView(host).apply { addView(column) },
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        )
        status = TextView(host).apply {
            textSize = 14f
            setTextColor(0xFF3A4A5A.toInt())
            setBackgroundColor(0xFFE6ECF3.toInt())
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        root.addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        content(column)
    }

    protected fun text(value: String = "", size: Float = 16f, color: Int = 0xFF1B2430.toInt()) =
        TextView(host).apply {
            text = value
            textSize = size
            setTextColor(color)
            setPadding(0, dp(12), 0, dp(6))
        }

    protected fun action(column: LinearLayout, value: String, onClick: () -> Unit) =
        Button(host).apply {
            text = value
            column.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
            controls.add(this)
            setOnClickListener {
                runCatching { onClick() }.onFailure { setStatus("操作失败：${it.message}") }
            }
        }

    fun setStatus(value: String) {
        status.text = value
    }

    fun setControlsEnabled(enabled: Boolean) {
        controls.forEach { it.isEnabled = enabled }
    }

    /** Copies a picked image into a normalised preview file, then hands it to the page. */
    fun importPhoto(uri: Uri, cleanup: () -> Unit = {}) {
        host.work(this, "正在处理照片方向与尺寸…", {
            try {
                host.store.normalize(uri)
            } finally {
                cleanup()
            }
        }) { onPhotoReady(it) }
    }

    open fun onPhotoReady(file: File) {}

    /** Called whenever the page becomes visible or the shared model changes. */
    open fun refresh() {}

    open fun saveState(out: Bundle) {}

    open fun restoreState(saved: Bundle) {}
}