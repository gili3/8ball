package com.gili.billiards
import kotlin.math.*

// نظام معايرة الطاولة:
// 1) تخطيط مرجعي قيس من لقطات 2400×1080 يُحجَّم على الشاشة الحالية (المقياس من الارتفاع، والطاولة في المنتصف أفقياً)
// 2) تحقق بالصورة: بقع الجيوب الأربعة السوداء تُقارَن بالمتوقع؛ يُقبل المرجع إن تطابق ويُصحَّح الإزاحة الكبيرة فقط
// 3) إن فشل التحقق (تخطيط مختلف) نستعمل الكشف القديم، لكن حدود القماش والجيوب الوسطى تُشتق من الزوايا بنسب هندسية ثابتة
// 4) CalLock: وسيط عدة إطارات ثم قفل المعايرة (لا تتذبذب بكسلات) حتى تتغيّر الشاشة
object TableCalibrator {
  const val CW = 2400f; const val CH = 1080f
  val PX = floatArrayOf(448f, 1200f, 1952f, 448f, 1200f, 1952f)   // علوي أيسر/أوسط/أيمن ثم سفلي
  val PY = floatArrayOf(233f, 214f, 233f, 1008f, 1022f, 1008f)
  const val CL = 470f; const val CT = 253f; const val CR = 1928f; const val CB = 985f
  const val BALL_R_RATIO = 0.0170f                                   // نصف قطر الكرة ÷ عرض القماش (24.8 ÷ 1458)
  val TABLE_AR: Float = (1008f - 233f) / (1952f - 448f)              // dy/dx بين مراكز الجيوب الزاوية

  class Fit(val s: Float, val tx: Float, val ty: Float)

  fun prior(w: Int, h: Int): Fit { val s = h / CH; return Fit(s, (w - CW * s) / 2f, 0f) }

  fun build(w: Int, h: Int, f: Fit): Calib {
    val pk = FloatArray(12)
    for (k in 0 until 6) { pk[2 * k] = PX[k] * f.s + f.tx; pk[2 * k + 1] = PY[k] * f.s + f.ty }
    return Calib(w, h, pk, CL * f.s + f.tx, CT * f.s + f.ty, CR * f.s + f.tx, CB * f.s + f.ty)
  }

  // يبني معايرة كاملة (6 جيوب + حدود القماش) من مراكز الجيوب الزاوية الأربعة
  fun fromCorners(w: Int, h: Int, xL: Float, xR: Float, yT: Float, yB: Float): Calib {
    val dx = xR - xL; val dy = yB - yT
    fun fx(c: Float) = xL + (c - PX[0]) / (PX[2] - PX[0]) * dx
    fun fy(c: Float) = yT + (c - PY[0]) / (PY[3] - PY[0]) * dy
    val pk = FloatArray(12)
    for (k in 0 until 6) { pk[2 * k] = fx(PX[k]); pk[2 * k + 1] = fy(PY[k]) }
    return Calib(w, h, pk, fx(CL), fy(CT), fx(CR), fy(CB))
  }

  private fun median(l: List<Float>): Float { val s = l.sorted(); return s[s.size / 2] }

  // مركز البقعة السوداء حول موضع متوقع (null إن لم توجد)
  private fun blob(f: Full, ex: Float, ey: Float, win: Int): FloatArray? {
    var sx = 0L; var sy = 0L; var n = 0
    var yy = (ey - win).toInt()
    while (yy <= (ey + win).toInt()) {
      var xx = (ex - win).toInt()
      while (xx <= (ex + win).toInt()) {
        if (xx >= 0 && yy >= 0 && xx < f.w && yy < f.h) {
          val c = f.px(xx, yy)
          if (max((c shr 16) and 255, max((c shr 8) and 255, c and 255)) < 45) { sx += xx; sy += yy; n++ }
        }
        xx += 2
      }
      yy += 2
    }
    if (n < 30) return null
    return floatArrayOf(sx.toFloat() / n, sy.toFloat() / n)
  }

  // يتحقق من التخطيط المرجعي بالصورة. null = التخطيط مختلف (نستعمل الكشف القديم)
  fun verify(f: Full, w: Int, h: Int): Calib? {
    if (h <= 0 || w.toFloat() / h < 1.6f) return null
    val pr = prior(w, h)
    val dx = (PX[2] - PX[0]) * pr.s
    val win = (0.045f * dx).toInt()
    val rx = ArrayList<Float>(); val ry = ArrayList<Float>()
    for (k in intArrayOf(0, 2, 3, 5)) {
      val ex = PX[k] * pr.s + pr.tx; val ey = PY[k] * pr.s + pr.ty
      val b = blob(f, ex, ey, win) ?: return null
      rx.add(b[0] - ex); ry.add(b[1] - ey - 6f * pr.s)     // البقعة منحازة للأسفل ≈6 بكسل (ظل الجيب)
    }
    if (rx.any { abs(it) > 0.04f * dx } || ry.any { abs(it) > 0.05f * dx }) return null
    val mx = median(rx); val my = median(ry)
    val tx = pr.tx + (if (abs(mx) > 0.012f * dx) mx else 0f)
    val ty = pr.ty + (if (abs(my) > 0.012f * dx) my else 0f)
    return build(w, h, Fit(pr.s, tx, ty))
  }
}

// قفل المعايرة: وسيط آخر الإطارات؛ يُقفل عند اتساق 5 إطارات (≤4 بكسل) ونسبة أبعاد معقولة
class CalLock {
  private val hist = ArrayList<Calib>()
  var locked: Calib? = null; private set
  fun reset() { hist.clear(); locked = null }

  fun add(c: Calib): Calib? {
    locked?.let { return it }
    hist.add(c); if (hist.size > 9) hist.removeAt(0)
    if (hist.size < 5) return null
    fun med(sel: (Calib) -> Float): Float { val l = hist.map(sel).sorted(); return l[l.size / 2] }
    val pk = FloatArray(12) { i -> med { it.pk[i] } }
    val cal = Calib(c.w, c.h, pk, med { it.l }, med { it.t }, med { it.r }, med { it.b })
    val tol = 4f * (c.w / 2400f).coerceAtLeast(0.5f)
    val ok = hist.takeLast(5).all { abs(it.l - cal.l) <= tol && abs(it.r - cal.r) <= tol && abs(it.t - cal.t) <= tol && abs(it.b - cal.b) <= tol }
    val asp = (cal.r - cal.l) / (cal.b - cal.t)
    if (!ok || asp < 1.8f || asp > 2.2f) return null
    locked = cal
    return cal
  }
}
