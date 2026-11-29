package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.hypot
import kotlin.math.max

class OverlayView(c: Context) : View(c) {
  var shots: List<Shot> = emptyList()
  var idx = 0
  var single = false   // وضع «ضربة واحدة»: أفضل ضربة فقط بخط أوضح
  var thick = 1        // 0 رفيع، 1 متوسط، 2 سميك
  var aimText = ""     // تصحيح التصويب الحالي مقارنة بالضربة المقترحة
  var aimCol = Color.WHITE
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
  private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(190, 0, 0, 0) }

  // في وضع «ضربة واحدة» نرسم ظلاً داكناً تحت الخط ليبرز فوق القماش
  private fun ln(cv: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, col: Int, w: Float) {
    if (single) { p.color = Color.argb(140, 0, 0, 0); p.strokeWidth = w + 3 * dn; cv.drawLine(x1, y1, x2, y2, p) }
    p.color = col; p.strokeWidth = w; cv.drawLine(x1, y1, x2, y2, p)
  }
  private fun ring(cv: Canvas, x: Float, y: Float, r: Float, col: Int, w: Float) {
    if (single) { p.color = Color.argb(140, 0, 0, 0); p.strokeWidth = w + 3 * dn; cv.drawCircle(x, y, r, p) }
    p.color = col; p.strokeWidth = w; cv.drawCircle(x, y, r, p)
  }

  override fun onDraw(cv: Canvas) {
    if (shots.isEmpty()) return
    val s = shots[(if (single) 0 else idx) % shots.size]
    val w = (when (thick) { 0 -> 1.8f; 2 -> 4.5f; else -> 2.8f }) * (if (single) 1.35f else 1f) * dn
    // خط الكرة البيضاء → موضع التماس
    ln(cv, s.cx, s.cy, s.gx, s.gy, Color.YELLOW, w)
    // الكرة الشبحية
    ring(cv, s.gx, s.gy, s.r, Color.WHITE, w)
    // مسار الكرة الهدف نحو الجيب
    if (s.bx.isNaN()) ln(cv, s.tx, s.ty, s.px, s.py, Color.GREEN, w)
    else { ln(cv, s.tx, s.ty, s.bx, s.by, Color.GREEN, w); ln(cv, s.bx, s.by, s.px, s.py, Color.GREEN, w) }
    // علامة الكرة الهدف والجيب
    ring(cv, s.tx, s.ty, s.r * 1.15f, Color.GREEN, w)
    f.color = Color.argb(150, 0, 255, 0); cv.drawCircle(s.px, s.py, s.r * 0.6f, f)

    // تلميح القوة بجانب الكرة البيضاء (على الجانب، بعيداً عن عصا اللعبة التي تكون خلف الكرة)
    val dx = s.gx - s.cx; val dy = s.gy - s.cy
    val l = max(1f, hypot(dx, dy))
    val off = s.r * 2.8f
    val txt = "${s.power}%"
    tp.textSize = (if (single) 20f else 16f) * dn
    val hw = tp.measureText(txt) / 2 + 8 * dn; val hh = tp.textSize / 2 + 4 * dn
    val lx = (s.cx - dy / l * off).coerceIn(hw, max(hw, width - hw))
    val ly = (s.cy + dx / l * off).coerceIn(hh, max(hh, height - hh))
    cv.drawRoundRect(lx - hw, ly - hh, lx + hw, ly + hh, hh, hh, bg)
    tp.color = when { s.power < 45 -> Bubble.GREEN; s.power < 75 -> Bubble.AMBER; else -> 0xFFFF6B5B.toInt() }
    cv.drawText(txt, lx, ly + tp.textSize * 0.35f, tp)
    if (aimText.isNotEmpty()) {
      tp.textSize = 15f * dn
      val aw = tp.measureText(aimText) / 2 + 8 * dn; val ah = tp.textSize / 2 + 4 * dn
      val ay = (ly + hh + ah + 4 * dn).coerceAtMost(height - ah)
      cv.drawRoundRect(lx - aw, ay - ah, lx + aw, ay + ah, ah, ah, bg)
      tp.color = aimCol; cv.drawText(aimText, lx, ay + tp.textSize * 0.35f, tp)
    }
  }
}
