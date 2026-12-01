package com.gili.billiards
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// شريط التحكم السفلي: كبسولة زجاجية واحدة فوق كل التطبيقات.
// [مقبض] [الحالة] [● ◐ 8] | [اختيار] [المسار] [التالي] | [إغلاق → يطوى إلى زر دائري]
// اسحب المقبض لتحريك الشريط؛ اضغط ✕ ليطوى إلى زر دائري؛ اضغط الزر الدائري لإعادته (ضغطة مطوّلة = إيقاف المساعد).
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
  private val onCalibrate: () -> Unit,
  private val onFix: () -> Unit,
  private val onPanel: () -> Unit,
  private val onMode: () -> Unit,
  private val onShot: () -> Unit,
  private val onTurn: () -> Unit,
  private val onRoute: () -> Unit,
  private val onPickBall: () -> Unit
) {
  companion object {
    const val GREEN = 0xFF2ECC71.toInt()
    const val AMBER = 0xFFF2B632.toInt()
    const val GRAY = 0xFF8A8A8A.toInt()
    private const val ACC_DEFAULT = 0xFF40C4FF.toInt()
    // لون مؤشر كل مجموعة: مصمتة / مخططة / الثمانية
    private val ACC = intArrayOf(0xFF42A5F5.toInt(), 0xFFFFA726.toInt(), 0xFFF2F4F5.toInt())
  }
  private val d = ctx.resources.displayMetrics.density
  private fun dp(v: Int) = (v * d).toInt()
  private fun dpf(v: Float) = v * d
  private val btn = dp(44)

  private var statusColor = AMBER
  private var minimized = false
  private var shown = false
  private var k = 1f                       // تصغير الشريط إن كانت الشاشة أضيق منه
  private var barW = 0; private var barH = 0
  private val fabS = dp(50)

  // ───────── أيقونة مرسومة (بدون ملفات) ─────────
  private inner class IconView(c: Context, var kind: String, private val iconDp: Int = 22, var tint: Int = Color.WHITE) : View(c) {
    private val st = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fl = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22FFFFFF }
    private val path = Path()
    init { isClickable = true }
    override fun setPressed(pressed: Boolean) { super.setPressed(pressed); invalidate() }
    private fun ln(cv: Canvas, a: Float, b: Float, c: Float, e: Float) = cv.drawLine(a, b, c, e, st)
    override fun onDraw(cv: Canvas) {
      if (isPressed && kind != "grip") cv.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), dpf(17f), dpf(17f), bg)
      val s = dp(iconDp) / 24f
      cv.save(); cv.translate((width - 24 * s) / 2f, (height - 24 * s) / 2f); cv.scale(s, s)
      st.color = tint; fl.color = tint
      when (kind) {
        "sol" -> {
          fl.color = 0xFF42A5F5.toInt(); cv.drawCircle(12f, 12f, 10f, fl)
          fl.color = 0x66FFFFFF; cv.drawCircle(8.5f, 8.5f, 3f, fl)
        }
        "str" -> {
          path.reset(); path.addCircle(12f, 12f, 10f, Path.Direction.CW)
          cv.save(); cv.clipPath(path)
          fl.color = 0xFFFFA726.toInt(); cv.drawRect(0f, 0f, 24f, 24f, fl)
          fl.color = Color.WHITE; cv.drawRect(0f, 8f, 24f, 16f, fl)
          cv.restore()
        }
        "eig" -> {
          fl.color = 0xFF15191A.toInt(); cv.drawCircle(12f, 12f, 10f, fl)
          st.color = 0x40FFFFFF; st.strokeWidth = 1f; cv.drawCircle(12f, 12f, 10f, st); st.strokeWidth = 1.8f
          fl.color = Color.WHITE; cv.drawCircle(12f, 12f, 5f, fl)
          fl.color = 0xFF111111.toInt(); fl.textSize = 7.5f; fl.textAlign = Paint.Align.CENTER; fl.typeface = Typeface.DEFAULT_BOLD
          cv.drawText("8", 12f, 14.8f, fl)
        }
        "pick" -> {
          cv.drawCircle(12f, 12f, 6f, st); cv.drawCircle(12f, 12f, 1.4f, fl)
          ln(cv, 12f, 2.5f, 12f, 6f); ln(cv, 12f, 18f, 12f, 21.5f); ln(cv, 2.5f, 12f, 6f, 12f); ln(cv, 18f, 12f, 21.5f, 12f)
        }
        "auto" -> {
          path.reset(); path.moveTo(13f, 3f); path.lineTo(5f, 14f); path.lineTo(11f, 14f); path.lineTo(10f, 21f)
          path.lineTo(18f, 10f); path.lineTo(12f, 10f); path.close(); cv.drawPath(path, st)
        }
        "direct" -> { ln(cv, 5f, 19f, 19f, 5f); ln(cv, 19f, 5f, 12f, 5f); ln(cv, 19f, 5f, 19f, 12f) }
        "bounce" -> {
          path.reset(); path.moveTo(3.5f, 19f); path.lineTo(9f, 6f); path.lineTo(14f, 18f); path.lineTo(20.5f, 5f); cv.drawPath(path, st)
        }
        "next" -> {
          path.reset(); path.moveTo(6f, 5.5f); path.lineTo(15f, 12f); path.lineTo(6f, 18.5f); path.close(); cv.drawPath(path, st)
          ln(cv, 18.5f, 5f, 18.5f, 19f)
        }
        "x" -> { ln(cv, 6.5f, 6.5f, 17.5f, 17.5f); ln(cv, 17.5f, 6.5f, 6.5f, 17.5f) }
        "grip" -> for (x in floatArrayOf(9f, 15f)) for (y in floatArrayOf(6f, 12f, 18f)) cv.drawCircle(x, y, 1.5f, fl)
      }
      cv.restore()
    }
  }

  // نقطة الحالة مع نبضة هادئة
  private inner class DotView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var color = AMBER; set(v) { field = v; invalidate() }
    var t = 0f
    override fun onDraw(cv: Canvas) {
      val cx = width / 2f; val cy = height / 2f; val r = dpf(4f)
      p.color = color; p.alpha = (110 * (1f - t)).toInt(); cv.drawCircle(cx, cy, r + dpf(3.5f) * t, p)
      p.color = color; p.alpha = 255; cv.drawCircle(cx, cy, r, p)
    }
  }
  private val pulse = ValueAnimator.ofFloat(0f, 1f).apply {
    duration = 2200; repeatCount = ValueAnimator.INFINITE; interpolator = LinearInterpolator()
    addUpdateListener { dot.t = it.animatedValue as Float; dot.invalidate() }
  }

  private val dot = DotView(ctx)
  private val statText = TextView(ctx).apply {
    setTextColor(0xD9FFFFFF.toInt()); textSize = 11.5f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    layoutDirection = View.LAYOUT_DIRECTION_RTL; textAlignment = View.TEXT_ALIGNMENT_VIEW_START
    setLineSpacing(0f, 1.05f); text = "جارٍ التحليل..."
  }
  private val stat = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
    setPadding(dp(6), 0, dp(6), 0)
    addView(dot, LinearLayout.LayoutParams(dp(15), dp(15)))
    addView(statText, LinearLayout.LayoutParams(dp(112), -2).apply { marginStart = dp(5) })
  }

  private val grip = IconView(ctx, "grip", 22, 0x66FFFFFF)
  private val groups = listOf("sol" to "المصمتة", "str" to "المخططة", "eig" to "الثمانية").map { (kd, nm) ->
    IconView(ctx, kd, 26).apply { contentDescription = nm }
  }
  private val pick = IconView(ctx, "pick").apply { contentDescription = "اختيار الكرة" }
  private val route = IconView(ctx, "auto").apply { contentDescription = "نوع المسار: تلقائي" }
  private val next = IconView(ctx, "next").apply { contentDescription = "الضربة التالية" }
  private val close = IconView(ctx, "x", 22, 0xFFFF8A7A.toInt()).apply { contentDescription = "إغلاق" }

  private val thumbBg = GradientDrawable().apply { cornerRadius = dpf(17f) }
  private val thumb = View(ctx).apply { background = thumbBg }
  private var thumbIdx = -2

  private val seg = FrameLayout(ctx).apply {
    setPadding(dp(3), dp(3), dp(3), dp(3))
    background = GradientDrawable().apply { cornerRadius = dpf(21f); setColor(0x4D000000) }
    addView(thumb, FrameLayout.LayoutParams(btn, btn))
    addView(LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      groups.forEach { addView(it, LinearLayout.LayoutParams(btn, btn)) }
    }, FrameLayout.LayoutParams(-2, -2))
  }

  private fun sep() = View(ctx).apply { setBackgroundColor(0x26FFFFFF) }
  private fun lpBtn() = LinearLayout.LayoutParams(btn, btn).apply { setMargins(dp(2), 0, dp(2), 0) }

  private val bar = LinearLayout(ctx).apply {
    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_LTR
    setPadding(dp(6), dp(6), dp(6), dp(6)); elevation = dpf(8f)
    background = GradientDrawable().apply { cornerRadius = dpf(28f); setColor(0xBD0C1210.toInt()); setStroke(dp(1), 0x1FFFFFFF) }
    addView(grip, LinearLayout.LayoutParams(dp(22), btn))
    addView(stat, LinearLayout.LayoutParams(-2, -2))
    addView(seg, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(2), 0, dp(2), 0) })
    addView(sep(), LinearLayout.LayoutParams(dp(1), dp(26)).apply { setMargins(dp(3), 0, dp(3), 0) })
    addView(pick, lpBtn()); addView(route, lpBtn()); addView(next, lpBtn())
    addView(sep(), LinearLayout.LayoutParams(dp(1), dp(26)).apply { setMargins(dp(3), 0, dp(3), 0) })
    addView(close, lpBtn())
  }

  // الزر الدائري بعد الطيّ (شعار التطبيق بحلقة بلون الحالة)
  private val ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(AMBER) }
  private val fab = FrameLayout(ctx).apply {
    background = ring; elevation = dpf(6f); visibility = View.GONE
    addView(ImageView(ctx).apply { setImageResource(R.drawable.bubble_logo); scaleType = ImageView.ScaleType.FIT_XY },
      FrameLayout.LayoutParams(fabS - dp(6), fabS - dp(6), Gravity.CENTER))
  }

  private val root = FrameLayout(ctx).apply {
    layoutDirection = View.LAYOUT_DIRECTION_LTR
    addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT))
    addView(fab, FrameLayout.LayoutParams(fabS, fabS, Gravity.TOP or Gravity.LEFT))
  }

  private val lp = WindowManager.LayoutParams(-2, -2, TYPE_APPLICATION_OVERLAY,
    FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
    gravity = Gravity.TOP or Gravity.LEFT
    layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
  }

  // موضع الشريط (الزاوية العليا اليسرى)؛ الزر الدائري يُحسب منه
  private var barX = prefs.barX; private var barY = prefs.barY

  init {
    // مجموعتك: الضغط على المحدّد مرة ثانية يعيد «الكل»
    groups.forEachIndexed { i, v -> v.setOnClickListener { tap(v); prefs.group = if (prefs.group == i + 1) 0 else i + 1; refresh(true); onSettings() } }
    pick.setOnClickListener { tap(it); collapsePanel(); onPickBall() }
    route.setOnClickListener { tap(it); onRoute() }
    next.setOnClickListener { tap(it); onNext() }
    close.setOnClickListener { tap(it); minimize(true) }
    drag(grip) { saveBar() }
    drag(fab) { saveBar() }      // نقرة = إعادة الشريط، ضغطة مطوّلة = إيقاف المساعد (تُعالَج داخل drag)
    refresh(false)
  }

  private fun tap(v: View) { v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }

  // سحب نافذة الشريط/الزر من أي مقبض
  private fun drag(v: View, done: () -> Unit) {
    v.setOnTouchListener(object : View.OnTouchListener {
      var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false; var down = 0L
      override fun onTouch(view: View, e: MotionEvent): Boolean {
        when (e.actionMasked) {
          MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false; down = e.eventTime; if (view === fab) view.isPressed = true }
          MotionEvent.ACTION_MOVE -> {
            val dx = e.rawX - sx; val dy = e.rawY - sy
            if (!moved && hypot(dx, dy) > dp(8)) { moved = true; view.cancelLongPress() }
            if (moved) { place(ox + dx.toInt(), oy + dy.toInt()); onMoved() }
          }
          MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            view.isPressed = false
            if (moved) { done(); onMoved() }
            else if (view === fab && e.actionMasked == MotionEvent.ACTION_UP) {
              if (e.eventTime - down >= 600) onClose() else minimize(false)
            }
          }
        }
        return view === fab || view === grip
      }
    })
  }

  // ───────── الحالة ─────────
  private fun refresh(animate: Boolean) {
    val gi = prefs.group - 1                      // -1 = لا مجموعة
    val acc = if (gi >= 0) ACC[gi] else ACC_DEFAULT
    thumbBg.setStroke(dp(2) * 3 / 4, acc)
    thumbBg.setColor((acc and 0x00FFFFFF) or (0x2E shl 24))
    groups.forEachIndexed { i, v -> v.isSelected = i == gi }
    val tx = (max(0, gi) * btn).toFloat()
    if (gi != thumbIdx) {
      thumb.animate().cancel()
      if (animate && thumbIdx >= 0 && gi >= 0) thumb.animate().translationX(tx).setDuration(400).setInterpolator(OvershootInterpolator(1.35f)).start()
      else thumb.translationX = tx
      thumb.animate().alpha(if (gi >= 0) 1f else 0f).setDuration(200).start()
      thumbIdx = gi
    }
  }

  fun update() = refresh(true)

  fun setRouteLabel(m: Int) {
    route.kind = when (m) { 1 -> "direct"; 2 -> "bounce"; else -> "auto" }
    route.contentDescription = "نوع المسار: " + when (m) { 1 -> "مباشر"; 2 -> "ارتداد"; else -> "تلقائي" }
    route.invalidate()
  }

  fun setStatus(text: String, color: Int) {
    statText.text = text; statusColor = color; dot.color = color; ring.setColor(color)
  }
  fun setPaused(p: Boolean) { /* الإيقاف المؤقت متاح من إشعار الخدمة */ }

  // ───────── الموضع والحجم ─────────
  private fun measureBar() {
    val (sw, _) = screen()
    bar.layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT)
    bar.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    barW = bar.measuredWidth; barH = bar.measuredHeight
    k = min(1f, (sw - dp(10)).toFloat() / max(1, barW))        // شاشة ضيقة: يُصغَّر الشريط ليتّسع
    bar.layoutParams = FrameLayout.LayoutParams(barW, barH, Gravity.TOP or Gravity.LEFT)
    bar.pivotX = 0f; bar.pivotY = 0f; bar.scaleX = k; bar.scaleY = k
  }
  private fun curW() = if (minimized) fabS else (barW * k).toInt()
  private fun curH() = if (minimized) fabS else (barH * k).toInt()

  private fun place(x: Int, y: Int) {
    val (sw, sh) = screen()
    lp.x = x.coerceIn(0, max(0, sw - curW())); lp.y = y.coerceIn(0, max(0, sh - curH()))
    if (shown) wm.updateViewLayout(root, lp)
  }

  private fun saveBar() {
    barX = if (minimized) lp.x + fabS / 2 - (barW * k).toInt() / 2 else lp.x
    barY = if (minimized) lp.y + fabS - (barH * k).toInt() else lp.y
    prefs.barX = barX; prefs.barY = barY
  }

  // إعادة ضبط الحجم والموضع (عند الإظهار وبعد تدوير الشاشة)
  fun clamp() {
    if (!shown) return
    measureBar()
    applyMode()
  }

  private fun applyMode() {
    val (sw, sh) = screen()
    val bw = (barW * k).toInt(); val bh = (barH * k).toInt()
    if (barX < 0) barX = (sw - bw) / 2                      // الافتراضي: أسفل الشاشة في الوسط
    if (barY < 0) barY = sh - bh - dp(10)
    barX = barX.coerceIn(0, max(0, sw - bw)); barY = barY.coerceIn(0, max(0, sh - bh))
    bar.visibility = if (minimized) View.GONE else View.VISIBLE
    fab.visibility = if (minimized) View.VISIBLE else View.GONE
    lp.width = curW(); lp.height = curH()
    lp.x = if (minimized) barX + bw / 2 - fabS / 2 else barX
    lp.y = if (minimized) barY + bh - fabS else barY
    lp.x = lp.x.coerceIn(0, max(0, sw - lp.width)); lp.y = lp.y.coerceIn(0, max(0, sh - lp.height))
    wm.updateViewLayout(root, lp)
  }

  private fun minimize(m: Boolean) {
    if (minimized == m) return
    if (shown) saveBar()
    minimized = m
    if (shown) {
      applyMode()
      if (m) pulse.pause() else { pulse.resume() }
      if (!m) { bar.alpha = 0f; bar.translationY = dpf(12f); bar.animate().alpha(1f).translationY(0f).setDuration(300).setInterpolator(OvershootInterpolator(1.2f)).start() }
    }
    onMoved()
  }

  fun collapsePanel() { minimize(true) }

  fun show() {
    if (shown) return
    measureBar()
    val (sw, sh) = screen()
    val bw = (barW * k).toInt(); val bh = (barH * k).toInt()
    lp.width = curW(); lp.height = curH()
    lp.x = if (barX >= 0) barX else (sw - bw) / 2
    lp.y = if (barY >= 0) barY else sh - bh - dp(10)
    wm.addView(root, lp); shown = true
    applyMode()
    bar.alpha = 0f; bar.translationY = dpf(12f)
    bar.animate().alpha(1f).translationY(0f).setDuration(500).setInterpolator(OvershootInterpolator(1.2f)).start()
    pulse.start()
  }

  fun hide() {
    if (!shown) return
    pulse.cancel(); thumb.animate().cancel(); bar.animate().cancel()
    runCatching { wm.removeView(root) }; shown = false
  }

  // مكان الشريط على الشاشة (لتجاهله أثناء تحليل الصورة)
  fun screenRect(): Rect = Rect(lp.x, lp.y, lp.x + curW(), lp.y + curH())
}
