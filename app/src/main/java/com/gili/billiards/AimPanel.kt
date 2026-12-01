package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams.*
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// نافذة التصويب: نافذة عائمة مستقلة وثابتة (قابلة للسحب والطيّ) تعرض الطاولة مصغّرة وتحليل التصويبة.
// ترسم دائماً من المشهد الدائم (Scene) فلا تختفي عند تحريك الكرات أو بعد الضربة، وتتحدّث تدريجياً فقط.
class AimPanel(private val ctx: Context, private val wm: WindowManager, private val screen: () -> Pair<Int, Int>,
               private val prefs: Prefs, private val onSelect: (Int) -> Unit, private val onPick: (Int) -> Unit,
               private val onRoute: (Int) -> Unit) {
  private val dn = ctx.resources.displayMetrics.density
  private fun dp(v: Int) = (v * dn).toInt()
  private val pw = dp(264); private val ph = dp(246); private val hh = dp(28)
  private var collapsed = prefs.panelCollapsed
  private var shown = false
  var scene: Scene? = null
  var aimText = ""
  var aimCol = Color.WHITE

  private val lp = WindowManager.LayoutParams(pw, if (collapsed) hh else ph, TYPE_APPLICATION_OVERLAY,
    FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
    gravity = Gravity.TOP or Gravity.LEFT
    val (sw, sh) = screen()
    x = if (prefs.px >= 0) prefs.px.coerceIn(0, max(0, sw - pw)) else dp(8)
    y = if (prefs.py >= 0) prefs.py.coerceIn(0, max(0, sh - hh)) else max(0, sh - ph - dp(8))
    layoutInDisplayCutoutMode = LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
  }

  private val v = PanelView(ctx)

  fun show() { if (!shown) { wm.addView(v, lp); shown = true } }
  fun hide() { if (shown) { runCatching { wm.removeView(v) }; shown = false } }
  fun isShown() = shown
  fun refresh() { if (shown) v.invalidate() }
  fun rect(): Rect = Rect(lp.x, lp.y, lp.x + pw, lp.y + (if (collapsed) hh else ph))
  // بعد تدوير الشاشة: نُبقي النافذة داخل الحدود
  fun clamp() {
    val (sw, sh) = screen()
    lp.x = lp.x.coerceIn(0, max(0, sw - pw)); lp.y = lp.y.coerceIn(0, max(0, sh - (if (collapsed) hh else ph)))
    if (shown) wm.updateViewLayout(v, lp)
  }

  private fun setCollapsed(c: Boolean) {
    collapsed = c; prefs.panelCollapsed = c
    lp.height = if (c) hh else ph
    clamp()
    v.invalidate()
  }

  private inner class PanelView(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val path = Path()
    private val chipRects = ArrayList<RectF>()
    private val routeRects = ArrayList<RectF>()   // أزرار نوع المسار: تلقائي / مباشر / ارتداد
    private var sx = 0f; private var sy = 0f; private var ox = 0; private var oy = 0; private var moved = false
    private val blue = 0xFF40C4FF.toInt()

    // خريطة من إحداثيات الشاشة إلى إحداثيات النافذة المصغّرة
    private var mx = 0f; private var my = 0f; private var ms = 1f

    private fun mapX(x: Float) = mx + x * ms
    private fun mapY(y: Float) = my + y * ms

    private fun poly(cv: Canvas, a: FloatArray, col: Int, w: Float, dashed: Boolean) {
      if (a.size < 4) return
      path.reset(); path.moveTo(mapX(a[0]), mapY(a[1]))
      var i = 2
      while (i + 1 < a.size) { path.lineTo(mapX(a[i]), mapY(a[i + 1])); i += 2 }
      p.color = col; p.strokeWidth = w
      if (dashed) p.pathEffect = DashPathEffect(floatArrayOf(6 * dn, 4 * dn), 0f)
      cv.drawPath(path, p); p.pathEffect = null
    }

    private fun ballColor(t: Int): Int = when (t) {
      Analyzer.T_SOLID -> 0xFF42A5F5.toInt()
      Analyzer.T_STRIPE -> 0xFFFFA726.toInt()
      Analyzer.T_EIGHT -> 0xFF222222.toInt()
      Analyzer.T_CUE -> 0xFFFFFFFF.toInt()
      else -> 0xFFB0BEC5.toInt()
    }

    override fun onDraw(cv: Canvas) {
      val W = pw.toFloat()
      f.color = Color.argb(225, 8, 30, 22); cv.drawRoundRect(0f, 0f, W, (if (collapsed) hh else ph).toFloat(), 12 * dn, 12 * dn, f)
      val sc = scene
      val fresh = sc != null && SystemClock.uptimeMillis() - sc.lastUpdate < 2500
      // الترويسة
      f.color = if (sc == null || !sc.has()) Bubble.GRAY else if (fresh) Bubble.GREEN else Bubble.AMBER
      cv.drawCircle(14 * dn, hh / 2f, 4.5f * dn, f)
      tp.color = Color.WHITE; tp.textSize = 12.5f * dn; tp.textAlign = Paint.Align.LEFT
      cv.drawText("نافذة التصويب" + (if (sc != null && sc.has() && !fresh) "  (آخر حالة)" else ""), 26 * dn, hh / 2f + 4.5f * dn, tp)
      tp.textAlign = Paint.Align.CENTER; tp.textSize = 15 * dn
      cv.drawText(if (collapsed) "▴" else "▾", W - 18 * dn, hh / 2f + 5 * dn, tp)
      chipRects.clear(); routeRects.clear()
      if (collapsed) return
      if (sc == null || !sc.has() || sc.cal == null) {
        tp.textSize = 12 * dn; tp.color = Color.argb(200, 255, 255, 255)
        cv.drawText(if (sc != null && sc.status.isNotEmpty()) sc.status else "بانتظار قراءة الطاولة…", W / 2, ph / 2f, tp)
        return
      }
      val cal = sc.cal!!
      // حدود الرسم: القماش + الجيوب
      var minX = cal.l; var maxX = cal.r; var minY = cal.t; var maxY = cal.b
      for (k in 0 until 6) { minX = min(minX, cal.pk[2 * k]); maxX = max(maxX, cal.pk[2 * k]); minY = min(minY, cal.pk[2 * k + 1]); maxY = max(maxY, cal.pk[2 * k + 1]) }
      val padM = 6 * dn
      val areaL = padM; val areaT = hh + 2 * dn; val areaW = W - 2 * padM; val areaH = 118 * dn
      ms = min(areaW / max(1f, maxX - minX), areaH / max(1f, maxY - minY))
      mx = areaL + (areaW - (maxX - minX) * ms) / 2 - minX * ms
      my = areaT + (areaH - (maxY - minY) * ms) / 2 - minY * ms
      // الطاولة
      f.color = 0xFF14664A.toInt()
      cv.drawRoundRect(mapX(cal.l), mapY(cal.t), mapX(cal.r), mapY(cal.b), 4 * dn, 4 * dn, f)
      f.color = 0xFF050505.toInt()
      for (k in 0 until 6) cv.drawCircle(mapX(cal.pk[2 * k]), mapY(cal.pk[2 * k + 1]), max(3f * dn, sc.r * 1.1f * ms), f)
      val rb = max(2.6f * dn, sc.r * ms)
      val lw = 1.6f * dn
      val sel = sc.selShot()
      val ar = sc.aimRes
      // الخط 1: اتجاه التصويب مع الارتدادات (سماوي، متقطع إن كان مقترحاً)
      if (ar != null) {
        poly(cv, ar.path, Color.WHITE, lw, false)
      }
      // الخط 2: إدخال الكرة (مباشر أو بارتداد) + الكرة الشبحية المثالية
      if (sel != null) {
        p.color = Color.GREEN; p.strokeWidth = lw * 1.2f
        if (sel.bx.isNaN()) cv.drawLine(mapX(sel.tx), mapY(sel.ty), mapX(sel.px), mapY(sel.py), p)
        else {
          cv.drawLine(mapX(sel.tx), mapY(sel.ty), mapX(sel.bx), mapY(sel.by), p); cv.drawLine(mapX(sel.bx), mapY(sel.by), mapX(sel.px), mapY(sel.py), p)
          f.color = Color.WHITE; cv.drawCircle(mapX(sel.bx), mapY(sel.by), 2.4f * dn, f)   // نقطة الارتداد على الجدار
        }
      }
      // الكرات
      for (t in sc.tracks) {
        if (!t.confirmed) continue
        val bx = mapX(t.x); val by = mapY(t.y)
        f.color = ballColor(t.type); cv.drawCircle(bx, by, rb, f)
        if (t.type == Analyzer.T_STRIPE) { p.color = Color.WHITE; p.strokeWidth = 1.2f * dn; cv.drawCircle(bx, by, rb * 0.55f, p) }
        if (t.type == Analyzer.T_EIGHT) { p.color = Color.WHITE; p.strokeWidth = 1f * dn; cv.drawCircle(bx, by, rb, p) }
        if (sel != null && hypot(t.x - sel.tx, t.y - sel.ty) < 0.5f) { p.color = Color.GREEN; p.strokeWidth = 1.8f * dn; cv.drawCircle(bx, by, rb + 2 * dn, p) }
        if (t.id == sc.manualTarget) { p.color = 0xFFF2B632.toInt(); p.strokeWidth = 1.6f * dn; cv.drawCircle(bx, by, rb + 4.5f * dn, p) }   // اخترتها بيدك
      }
      // النصوص
      var ty = hh + 118 * dn + 18 * dn
      tp.textSize = 12 * dn
      if (sel != null) {
        val i = sc.selIndex()
        tp.color = Color.WHITE
        cv.drawText("ضربة ${i + 1}/${sc.shots.size} • قطع ${sel.cut.toInt()}° • قوة ${sel.power}%" + (if (sel.bx.isNaN()) " • مباشر" else " • ارتداد " + Planner.wallName(sel.wall) + " " + Planner.bankAngle(sel).toInt() + "°") + (if (sel.scratch) " • ⚠" else ""), W / 2, ty, tp)
        ty += 16 * dn
        // انحراف خطك عن المثالي — يُحسب من الاتجاه الحالي للبيضاء
        val cue = sc.cue()
        var line2 = aimText; var col2 = aimCol
        if (line2.isEmpty() && cue != null && !sc.aimAngle.isNaN()) {
          val want = atan2((sel.gy - cue.y).toDouble(), (sel.gx - cue.x).toDouble())
          var dd = Math.toDegrees(sc.aimAngle.toDouble() - want)
          while (dd > 180) dd -= 360
          while (dd < -180) dd += 360
          line2 = if (abs(dd) < 0.35) "✅ التصويب ممتاز" else String.format(java.util.Locale.US, "انحراف خطك %.1f°", abs(dd))
          col2 = Bubble.AMBER
        }
        if (line2.isEmpty()) { line2 = ""; col2 = Color.argb(190, 255, 255, 255) }
        tp.color = col2; cv.drawText(line2, W / 2, ty, tp)
        // أزرار اختيار الضربة
        val n = sc.shots.size; val cw = 30 * dn; val chh = 22 * dn; val gap = 6 * dn
        var cx0 = W / 2 - (n * cw + (n - 1) * gap) / 2
        val shotBottom = ph - 6 * dn - 20 * dn - 4 * dn
        for (k in 0 until n) {
          val rc = RectF(cx0, shotBottom - chh, cx0 + cw, shotBottom)
          chipRects.add(rc)
          f.color = if (k == i) 0xFFF2B632.toInt() else 0x44FFFFFF
          cv.drawRoundRect(rc, 8 * dn, 8 * dn, f)
          tp.color = if (k == i) 0xFF0B3D2A.toInt() else Color.WHITE; tp.textSize = 13 * dn
          cv.drawText("${k + 1}", rc.centerX(), rc.centerY() + 4.5f * dn, tp)
          cx0 += cw + gap
        }
      } else {
        tp.color = Color.argb(210, 255, 255, 255)
        cv.drawText(if (sc.status.isNotEmpty()) sc.status else "لا توجد ضربة واضحة", W / 2, ty, tp)
      }
      // نوع مسار الكرة الهدف: تلقائي (مباشر إن وُجد) • مباشر فقط • ارتداد من الجدار فقط — يظهر دائماً حتى لو لا ضربات
      val labels = arrayOf("تلقائي", "مباشر", "ارتداد")
      val rw = 70 * dn; val rh = 20 * dn; val rg = 6 * dn
      var rx = W / 2 - (3 * rw + 2 * rg) / 2
      for (m in 0 until 3) {
        val rc = RectF(rx, ph - 6 * dn - rh, rx + rw, ph - 6 * dn)
        routeRects.add(rc)
        val on = sc.routeMode == m
        f.color = if (on) 0xFF2ECC71.toInt() else 0x44FFFFFF
        cv.drawRoundRect(rc, 8 * dn, 8 * dn, f)
        tp.color = if (on) 0xFF0B3D2A.toInt() else Color.WHITE; tp.textSize = 11.5f * dn
        cv.drawText(labels[m], rc.centerX(), rc.centerY() + 4f * dn, tp)
        rx += rw + rg
      }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
      when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false }
        MotionEvent.ACTION_MOVE -> {
          val dx = e.rawX - sx; val dy = e.rawY - sy
          if (!moved && hypot(dx, dy) > 8 * dn) moved = true
          if (moved) {
            val (sw, sh) = screen()
            lp.x = (ox + dx.toInt()).coerceIn(0, max(0, sw - pw)); lp.y = (oy + dy.toInt()).coerceIn(0, max(0, sh - (if (collapsed) hh else ph)))
            wm.updateViewLayout(this, lp)
          }
        }
        MotionEvent.ACTION_UP -> {
          if (moved) { prefs.px = lp.x; prefs.py = lp.y }
          else if (e.y < hh && e.x > pw - 44 * dn) setCollapsed(!collapsed)
          else if (!collapsed) {
            val rk = routeRects.indexOfFirst { it.contains(e.x, e.y) }
            val k = chipRects.indexOfFirst { it.contains(e.x, e.y) }
            if (rk >= 0) onRoute(rk)
            else if (k >= 0) onSelect(k)
            else if (e.y > hh) {
              // لمسة على كرة هدف = اختيار ضربتها؛ لمسة على فراغ = الضربة التالية
              // لمسة على أي كرة = اختيارها هدفاً يدوياً (لمسها ثانية أو لمس البيضاء = رجوع للتلقائي)؛ لمسة على فراغ = الضربة التالية
              val sc = scene
              var bid = -1; var bd = Float.MAX_VALUE
              if (sc != null) for (t in sc.tracks) {
                if (!t.confirmed) continue
                val d = hypot(mapX(t.x) - e.x, mapY(t.y) - e.y)
                if (d < bd) { bd = d; bid = t.id }
              }
              if (bid >= 0 && bd <= 20 * dn) onPick(bid) else onSelect(-1)
            }
          }
        }
      }
      return true
    }
  }
}
