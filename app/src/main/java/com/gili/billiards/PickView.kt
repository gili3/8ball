package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot

// وضع اختيار الكرة على شاشة اللعبة نفسها: تظهر حلقات حول الكرات، المس الكرة المطلوبة فتصبح هدفاً.
// لمسة بعيدة عن أي كرة أو على البيضاء = إلغاء. يُغلق تلقائياً بعد ثوانٍ (يُدار من الخدمة).
class PickView(c: Context, private val scene: Scene, private val onPick: (Int) -> Unit, private val onCancel: () -> Unit) : View(c) {
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * dn }
  private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
  private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD; color = Color.WHITE; textSize = 16f * dn }

  override fun onDraw(cv: Canvas) {
    f.color = Color.argb(60, 0, 0, 0); cv.drawRect(0f, 0f, width.toFloat(), height.toFloat(), f)
    for (t in scene.tracks) {
      if (!t.confirmed || t.id == scene.cueId) continue
      p.color = if (t.id == scene.manualTarget) 0xFFF2B632.toInt() else Color.WHITE
      cv.drawCircle(t.x, t.y, scene.r * 1.5f, p)
    }
    f.color = Color.argb(200, 8, 30, 22)
    cv.drawRoundRect(width / 2f - 150f * dn, 12f * dn, width / 2f + 150f * dn, 48f * dn, 12f * dn, 12f * dn, f)
    cv.drawText("المس الكرة المطلوبة", width / 2f, 36f * dn, tp)
  }

  override fun onTouchEvent(e: MotionEvent): Boolean {
    if (e.actionMasked == MotionEvent.ACTION_UP) {
      var bid = -1; var bd = Float.MAX_VALUE
      for (t in scene.tracks) {
        if (!t.confirmed || t.id == scene.cueId) continue
        val d = hypot(t.x - e.x, t.y - e.y)
        if (d < bd) { bd = d; bid = t.id }
      }
      if (bid >= 0 && bd <= scene.r * 2.2f) onPick(bid) else onCancel()
    }
    return true
  }
}
