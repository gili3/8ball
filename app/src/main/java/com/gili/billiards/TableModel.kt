package com.gili.billiards
import kotlin.math.*

// تقرير صحة المعايرة: score من 0 إلى 1، وissues قائمة بما لا يتسق (للتشخيص فقط؛ لا يوقف التطبيق)
class CalReport(
  val score: Float, val issues: List<String>, val aspect: Float,
  val rMeasured: Float, val rExpected: Float, val rUsed: Float,
  val pocketsSnapped: Boolean
) {
  val ok: Boolean get() = score >= 0.7f
  override fun toString() = "score=${"%.2f".format(score)} asp=${"%.2f".format(aspect)} r=${"%.1f".format(rUsed)}" +
    "(m=${"%.1f".format(rMeasured)},e=${"%.1f".format(rExpected)})" + (if (pocketsSnapped) " snapped" else "") +
    (if (issues.isEmpty()) "" else " issues=" + issues.joinToString("|"))
}

// نموذج الطاولة الموحَّد: يجمع (حدود القماش + الجيوب الستة + نصف قطر الكرة) في كائن واحد متسق،
// يتحقق من اتساقها هندسياً، يصحّح تذبذب الجيوب الصغير، ويوفّر تحويل الإحداثيات (شاشة ⇄ بوصة طاولة 100×50).
class TableModel private constructor(
  val cal: Calib, val pockets: List<Pk>, val r: Float, val report: CalReport
) {
  val map = TableMap(cal, r)

  // حدود مراكز الكرات (القماش مطروحاً منه نصف القطر)
  val lx: Float get() = cal.l + r
  val hx: Float get() = cal.r - r
  val ly: Float get() = cal.t + r
  val hy: Float get() = cal.b - r

  fun toTable(x: Float, y: Float) = map.u(x) to map.v(y)
  fun fromTable(u: Float, v: Float) = map.x(u) to map.y(v)

  companion object {
    private const val ASPECT_MIN = 1.8f; private const val ASPECT_MAX = 2.2f
    private const val SNAP_TOL = 0.02f          // انحراف الجيوب (÷ عرض القماش) الذي نصحّحه تلقائياً
    private const val WARN_TOL = 0.04f          // فوقه: لا نصحّح (قد يكون تخطيطاً مختلفاً) بل نُبلّغ
    // موضع مركز الجيب الزاوي بالنسبة لحافة القماش (÷ عرض القماش)، من التخطيط المرجعي
    private val CORNER_OUT_X = (TableCalibrator.CL - TableCalibrator.PX[0]) / (TableCalibrator.CR - TableCalibrator.CL)
    private val CORNER_OUT_Y = (TableCalibrator.CT - TableCalibrator.PY[0]) / (TableCalibrator.CR - TableCalibrator.CL)

    fun build(cal: Calib, pk: List<Pk>, rMeasured: Float): TableModel {
      val issues = ArrayList<String>()
      var score = 1f
      val w = cal.r - cal.l; val h = cal.b - cal.t
      val aspect = if (h > 0f) w / h else 0f
      if (w <= 0f || h <= 0f || aspect < ASPECT_MIN || aspect > ASPECT_MAX) { issues.add("aspect"); score -= 0.4f }

      // 1) نصف قطر الكرة: المقيس إن كان ضمن [0.85, 1.2]× المتوقع من عرض الطاولة، وإلا المتوقع
      val rExp = w * TableCalibrator.BALL_R_RATIO
      val rOk = rMeasured > 0f && rMeasured >= 0.85f * rExp && rMeasured <= 1.2f * rExp
      val r = if (rOk) rMeasured else rExp
      if (!rOk) { issues.add("radius"); score -= 0.1f }

      // 2) الجيوب: تناظر الزوايا + المنتصفان عند منتصف الطول، ثم تصحيح التذبذب الصغير بنموذج الزوايا
      var out = pk
      var snapped = false
      if (pk.size == 6 && w > 0f && h > 0f) {
        val xL = (pk[0].x + pk[3].x) / 2f; val xR = (pk[2].x + pk[5].x) / 2f
        val yT = (pk[0].y + pk[2].y) / 2f; val yB = (pk[3].y + pk[5].y) / 2f
        val model = TableCalibrator.fromCorners(cal.w, cal.h, xL, xR, yT, yB)
        var worst = 0f
        for (k in 0 until 6) worst = max(worst, hypot(pk[k].x - model.pk[2 * k], pk[k].y - model.pk[2 * k + 1]) / w)
        if (worst <= SNAP_TOL) {
          if (worst > 0.0005f) {
            out = pk.mapIndexed { k, p -> Pk(model.pk[2 * k], model.pk[2 * k + 1], p.ax, p.ay, p.minQ) }
            snapped = true
          }
        } else {
          issues.add("pockets"); score -= if (worst > WARN_TOL) 0.3f else 0.1f
        }
        // 3) اتساق الحدود مع الجيوب: مركز الجيب الزاوي خارج حافة القماش بنسبة ثابتة
        val dxo = ((cal.l - xL) / w - CORNER_OUT_X); val dxr = ((xR - cal.r) / w - CORNER_OUT_X)
        val dyo = ((cal.t - yT) / w - CORNER_OUT_Y); val dyb = ((yB - cal.b) / w - CORNER_OUT_Y)
        if (max(max(abs(dxo), abs(dxr)), max(abs(dyo), abs(dyb))) > WARN_TOL) { issues.add("bounds-vs-pockets"); score -= 0.2f }
      } else { issues.add("pocket-count"); score -= 0.5f }

      val rep = CalReport(score.coerceIn(0f, 1f), issues, aspect, rMeasured, rExp, r, snapped)
      return TableModel(cal, out, r, rep)
    }
  }
}
