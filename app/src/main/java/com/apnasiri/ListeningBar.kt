package com.apnasiri

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * A small pill at the top of the screen (not full screen, not touchable, never takes focus)
 * showing that the assistant is active. Needs the "display over other apps" permission.
 */
class ListeningBar(private val service: Context) {
    private val ctx = ContextThemeWrapper(service, android.R.style.Theme_Material)
    private val wm = service.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var root: LinearLayout? = null
    private var label: TextView? = null
    private var progress: ProgressBar? = null
    private val hideRunnable = Runnable { remove() }

    /** Called when you tap the bar or anywhere else on the screen. Touches elsewhere still reach the app underneath. */
    var onDismiss: (() -> Unit)? = null

    /** busy = show the moving progress line; autoHideMs = 0 keeps it until changed or removed. */
    fun show(text: String, busy: Boolean, autoHideMs: Long = 0) {
        if (!Settings.canDrawOverlays(service)) return
        handler.removeCallbacks(hideRunnable)
        if (root == null && !create()) return
        label?.text = text
        progress?.visibility = if (busy) View.VISIBLE else View.GONE
        if (autoHideMs > 0) handler.postDelayed(hideRunnable, autoHideMs)
    }

    fun remove() {
        handler.removeCallbacks(hideRunnable)
        root?.let { runCatching { wm.removeView(it) } }
        root = null; label = null; progress = null
    }

    private fun create(): Boolean {
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val tv = TextView(ctx).apply {
            setTextColor(Color.WHITE); textSize = 15f; gravity = Gravity.CENTER
        }
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(0xFF8AB4F8.toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(4)).apply { topMargin = px(8) }
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            minimumWidth = px(180)
            setPadding(px(22), px(12), px(22), px(12))
            background = GradientDrawable().apply { setColor(0xEB202124.toInt()); cornerRadius = px(22).toFloat() }
            addView(tv); addView(bar)
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE || e.actionMasked == MotionEvent.ACTION_DOWN) { onDismiss?.invoke(); true } else false
            }
        }
        val lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = px(56) }
        return try {
            wm.addView(box, lp); root = box; label = tv; progress = bar; true
        } catch (e: Exception) { false }
    }
}
