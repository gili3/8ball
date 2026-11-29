package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.min

// شاشة معايرة كاملة: 6 لمسات على مراكز الجيوب + 4 لمسات على حواف القماش الداخلية
class CalibView(c: Context, private val onDone: (FloatArray) -> Unit, private val onCancel: () -> Unit) : View(c) {
  private val dn = c.resources.displayMetrics.density
  private val steps = arrayOf(
    "المس مركز الجيب العلوي الأيسر", "المس مركز الجيب العلوي الأوسط", "المس مركز الجيب العلوي الأيمن",
    "المس مركز الجيب السفلي الأيسر", "المس مركز الجيب السفلي الأوسط", "المس مركز الجيب السفلي الأيمن",
    "المس الحافة الداخلية العليا للقماش (أي نقطة عليها)", "المس الحافة الداخلية السفلى للقماش",
    "المس الحافة الداخلية اليسرى للقماش", "المس الحافة الداخلية اليمنى للقماش")
  private val pts = ArrayList<Float>()
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE }

  private fun pill(): RectF {
    val pw = min(width * 0.9f, 460 * dn); val ph = 56 * dn
    return RectF(width / 2f - pw / 2, height / 2f - ph / 2, width / 2f + pw / 2, height / 2f + ph / 2)
  }

  override fun onDraw(cv: Canvas) {
    val n = pts.size / 2
    for (i in 0 until n) {
      val x = pts[2 * i]; val y = pts[2 * i + 1]
      if (i < 6) {
        p.color = Color.YELLOW; p.strokeWidth = 2.5f * dn; cv.drawCircle(x, y, 14 * dn, p)
        cv.drawLine(x - 20 * dn, y, x + 20 * dn, y, p); cv.drawLine(x, y - 20 * dn, x, y + 20 * dn, p)
      } else {
        p.color = Color.CYAN; p.strokeWidth = 1.5f * dn
        if (i < 8) cv.drawLine(0f, y, width.toFloat(), y, p) else cv.drawLine(x, 0f, x, height.toFloat(), p)
      }
    }
    val r = pill()
    f.color = Color.argb(215, 0, 0, 0); cv.drawRoundRect(r, 18 * dn, 18 * dn, f)
    val msg = if (n < steps.size) "${n + 1}/${steps.size}  " + steps[n] else ""
    tp.textSize = 15 * dn
    val avail = r.width() - 120 * dn
    while (tp.measureText(msg) > avail && tp.textSize > 9 * dn) tp.textSize -= dn
    cv.drawText(msg, r.centerX(), r.centerY() + tp.textSize * 0.35f, tp)
    tp.textSize = 22 * dn
    cv.drawText("✕", r.left + 28 * dn, r.centerY() + tp.textSize * 0.35f, tp)
    cv.drawText("↩", r.right - 28 * dn, r.centerY() + tp.textSize * 0.35f, tp)
  }

  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (e.actionMasked != MotionEvent.ACTION_UP) return true
    val r = pill()
    if (r.contains(e.x, e.y)) {
      if (e.x < r.left + 56 * dn) { onCancel() }
      else if (e.x > r.right - 56 * dn && pts.size >= 2) { pts.removeAt(pts.size - 1); pts.removeAt(pts.size - 1); invalidate() }
      return true
    }
    pts.add(e.x); pts.add(e.y); invalidate()
    if (pts.size == steps.size * 2) onDone(pts.toFloatArray())
    return true
  }
}
