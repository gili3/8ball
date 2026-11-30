package com.gili.billiards
import android.content.Context
import android.graphics.*
import android.view.View

// طبقة الرسم فوق اللعبة — خطان فقط، ثابتان (يتغيّران بعد الضرب فقط):
// (1) أبيض حيّ مع العصا: من الكرة البيضاء حتى نقطة الارتطام، ثم مسار الكرة المصطدَم بها (دائماً ظاهر)
//     وإن لم تُقرأ عصا اللعبة يُرسم الاتجاه المقترح بدلها
// (2) أخضر ثابت: من الكرة الهدف المختارة تلقائياً إلى الجيب (مباشر، أو بارتداد إن لم يوجد مباشر)
class OverlayView(c: Context) : View(c) {
  var scene: Scene? = null
  var aimText = ""
  var aimCol = Color.WHITE
  var table: Calib? = null
  var tableUntil = 0L
  private val dn = c.resources.displayMetrics.density
  private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
  private val path = Path()

  private fun poly(cv: Canvas, a: FloatArray, col: Int, w: Float) {
    if (a.size < 4) return
    path.reset(); path.moveTo(a[0], a[1])
    var i = 2
    while (i + 1 < a.size) { path.lineTo(a[i], a[i + 1]); i += 2 }
    p.color = col; p.strokeWidth = w
    cv.drawPath(path, p)
  }

  override fun onDraw(cv: Canvas) {
    val sc = scene ?: return
    if (sc.cue() == null) return
    val sel = sc.selShot() ?: return
    val w = 2.8f * dn
    val sv = if (sc.frozen) cv.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), 90) else -1   // أثناء حركة الكرات: باهتة

    // الخط الأبيض: من البيضاء إلى آخر نقطة ارتطام
    val ar = sc.aimRes
    if (ar != null) { poly(cv, ar.path, Color.WHITE, w); poly(cv, ar.obj, Color.WHITE, w) }

    // الخط الأخضر: الكرة الهدف ← الجيب
    val g = if (sel.bx.isNaN()) floatArrayOf(sel.tx, sel.ty, sel.px, sel.py)
            else floatArrayOf(sel.tx, sel.ty, sel.bx, sel.by, sel.px, sel.py)
    poly(cv, g, Color.GREEN, w)

    if (sv >= 0) cv.restoreToCount(sv)
  }
}
