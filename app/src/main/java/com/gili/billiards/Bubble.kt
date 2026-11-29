package com.gili.billiards
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max

// زر عائم صغير (بشعار التطبيق) فوق كل التطبيقات: اضغطه لفتح لوحة التحكم، اسحبه لتحريكه
class Bubble(
  private val ctx: Context,
  private val wm: WindowManager,
  private val screen: () -> Pair<Int, Int>,
  private val onToggle: () -> Unit,
  private val onNext: () -> Unit,
  private val onClose: () -> Unit,
  private val onMoved: () -> Unit,
  private val prefs: Prefs,
  private val onSettings: () -> Unit,
  private val onCalibrate: () -> Unit
) {
  companion object {
    const val GREEN = 0xFF2ECC71.toInt()
    const val AMBER = 0xFFF2B632.toInt()
    const val GRAY = 0xFF8A8A8A.toInt()
    private const val OFF = 0xFF3B7A57.toInt()
    private const val ON = 0xFFD98E04.toInt()
  }
  private val d = ctx.resources.displayMetrics.density
  private fun dp(v: Int) = (v * d).toInt()
  private val size = dp(54)
  private val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(AMBER) }
  private val status = TextView(ctx).apply {
    setTextColor(Color.WHITE); textSize = 12f; gravity = Gravity.CENTER
    maxWidth = dp(190); text = "جارٍ التحليل..."
    setPadding(dp(6), dp(4), dp(6), dp(4))
  }
  private val pauseBtn = circle("⏸", 0xFF3B7A57.toInt()) { onToggle() }
  private val singleBtn = circle("", OFF) { prefs.single = !prefs.single; refresh(); onSettings() }
  private val thickBtn = circle("", OFF) { prefs.thick = (prefs.thick + 1) % 3; refresh(); onSettings() }
  private val hapticBtn = circle("", OFF) { prefs.haptic = !prefs.haptic; refresh(); onSettings() }
  private val groupBtn = circle("", OFF) { prefs.group = (prefs.group + 1) % 3; refresh(); onSettings() }
  private val calibBtn = circle("🎯", OFF) { collapsePanel(); onCalibrate() }
  private val modelBtn = circle("🧠", OFF) { prefs.useModel = !prefs.useModel; refresh(); onSettings() }
  private val collectBtn = circle("💾", OFF) { prefs.collect = !prefs.collect; refresh(); onSettings() }
  private val head = FrameLayout(ctx).apply {
    background = ring; elevation = dp(6).toFloat()
    addView(ImageView(ctx).apply { setImageResource(R.drawable.bubble_logo); scaleType = ImageView.ScaleType.FIT_XY },
      FrameLayout.LayoutParams(size - dp(6), size - dp(6), Gravity.CENTER))
  }
  private val panel = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; visibility = View.GONE
    background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0xE60B2A1D.toInt()) }
    setPadding(dp(6), dp(6), dp(6), dp(6))
    addView(status)
    addView(LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
      addView(pauseBtn)
      addView(circle("⏭", 0xFF3B7A57.toInt()) { onNext() })
      addView(circle("✕", 0xFFC0392B.toInt()) { onClose() })
    })
    addView(LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
      addView(singleBtn); addView(thickBtn); addView(hapticBtn)
    })
    addView(LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
      addView(groupBtn); addView(calibBtn); addView(collectBtn); addView(modelBtn)
    })
  }
  // LTR دائماً حتى لا ينقلب المكان في واجهة عربية
  private val root = LinearLayout(ctx).apply {
    orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_LTR
    gravity = Gravity.LEFT
    addView(head, LinearLayout.LayoutParams(size, size))
    addView(panel, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
  }
  private val lp = WindowManager.LayoutParams(-2, -2, TYPE_APPLICATION_OVERLAY,
    FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
    gravity = Gravity.TOP or Gravity.LEFT
    x = if (prefs.bx >= 0) prefs.bx else dp(8); y = if (prefs.by >= 0) prefs.by else dp(120)
    layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
  }
  private var expanded = false
  private var shift = 0
  private var shown = false

  private fun tint(v: TextView, color: Int) { (v.background as GradientDrawable).setColor(color) }

  // يحدّث أشكال أزرار الإعدادات حسب القيم المحفوظة
  private fun refresh() {
    singleBtn.text = if (prefs.single) "×1" else "×5"; tint(singleBtn, if (prefs.single) ON else OFF)
    thickBtn.text = arrayOf("─", "━", "▬")[prefs.thick]
    hapticBtn.text = if (prefs.haptic) "📳" else "🔕"; tint(hapticBtn, if (prefs.haptic) ON else OFF)
    groupBtn.text = arrayOf("🎱", "●", "◐")[prefs.group]; tint(groupBtn, if (prefs.group > 0) ON else OFF)
    tint(calibBtn, if (prefs.calibStr != null) ON else OFF)
    tint(collectBtn, if (prefs.collect) ON else OFF)
    tint(modelBtn, if (prefs.useModel) ON else OFF)
  }

  private fun savePos() { prefs.bx = lp.x + shift; prefs.by = lp.y }

  private fun circle(label: String, color: Int, click: () -> Unit) = TextView(ctx).apply {
    text = label; textSize = 18f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
    layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }
    setOnClickListener { click() }
  }

  init {
    head.setOnTouchListener(object : View.OnTouchListener {
      var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
      override fun onTouch(v: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
          MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
          MotionEvent.ACTION_MOVE -> {
            val dx = e.rawX - sx; val dy = e.rawY - sy
            if (!moved && hypot(dx, dy) > dp(8)) moved = true
            if (moved) { place(ox + dx.toInt(), oy + dy.toInt()); onMoved() }
          }
          MotionEvent.ACTION_UP -> { if (!moved) toggle() else { snap(); savePos() } }
        }
        return true
      }
    })
    refresh()
  }

  private fun place(x: Int, y: Int) {
    val (sw, sh) = screen()
    val w = if (root.width > 0) root.width else size; val h = if (root.height > 0) root.height else size
    lp.x = x.coerceIn(0, max(0, sw - w)); lp.y = y.coerceIn(0, max(0, sh - h))
    if (shown) wm.updateViewLayout(root, lp)
  }

  private fun snap() {
    if (expanded) return
    val (sw, _) = screen()
    place(if (lp.x + size / 2 < sw / 2) dp(4) else sw - size - dp(4), lp.y)
    onMoved()
  }

  private fun toggle() { if (expanded) collapse() else expand(); onMoved() }

  private fun expand() {
    val (sw, sh) = screen()
    panel.visibility = View.VISIBLE
    root.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    val w = root.measuredWidth; val h = root.measuredHeight
    val left = lp.x + size / 2 > sw / 2          // الزر على الجهة اليمنى → تتوسع اللوحة لليسار
    root.gravity = if (left) Gravity.RIGHT else Gravity.LEFT
    shift = if (left) w - size else 0
    expanded = true
    lp.x = (lp.x - shift).coerceIn(0, max(0, sw - w))
    lp.y = lp.y.coerceIn(0, max(0, sh - h))
    if (shown) wm.updateViewLayout(root, lp)
  }

  private fun collapse() {
    val (sw, _) = screen()
    panel.visibility = View.GONE
    root.gravity = Gravity.LEFT
    expanded = false
    lp.x = (lp.x + shift).coerceIn(0, max(0, sw - size)); shift = 0
    if (shown) wm.updateViewLayout(root, lp)
    savePos()
  }

  fun collapsePanel() { if (expanded) collapse() }

  fun show() { if (!shown) { place(lp.x, lp.y); wm.addView(root, lp); shown = true } }
  fun hide() { if (shown) { runCatching { wm.removeView(root) }; shown = false } }

  fun setStatus(text: String, color: Int) { status.text = text; ring.setColor(color) }
  fun setPaused(p: Boolean) { pauseBtn.text = if (p) "▶" else "⏸" }

  // مكان الزر على الشاشة (لتجاهله أثناء تحليل الصورة)
  fun screenRect(): Rect {
    val w = if (root.width > 0) root.width else size; val h = if (root.height > 0) root.height else size
    return Rect(lp.x, lp.y, lp.x + w, lp.y + h)
  }
}
