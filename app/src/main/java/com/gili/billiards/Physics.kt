package com.gili.billiards
import kotlin.math.abs
import kotlin.math.max

// معاملات الفيزياء — تُقاس من تجارب فعلية على خط اللعبة نفسه (الساق المنعكسة عن الجدار) وتُحفظ بين التشغيلات
object Physics {
  const val E_MIN = 0.6f; const val E_MAX = 1.1f
  private const val MIN_SAMPLES = 8        // أقل عدد عيّنات قبل اعتماد القياس
  private const val KEEP = 40              // نحتفظ بآخر 40 عيّنة
  private const val HYST = 0.005f          // لا نغيّر المعامل لفرق أصغر من هذا (يمنع التذبذب)

  @Volatile private var base = 1f          // المعامل العام (وسيط كل العيّنات)
  @Volatile private var exLearn = Float.NaN   // جدران عمودية (يسار/يمين): الحركة العمودية على المحور x
  @Volatile private var eyLearn = Float.NaN   // جدران أفقية (أعلى/أسفل): الحركة العمودية على المحور y

  // معامل ارتداد الجدار العام (1 = انعكاس مثالي). التعيين المباشر (من الإعدادات/الاختبارات) يمسح قيم المحاور المتعلَّمة
  var eN: Float
    get() = base
    set(v) { base = v; exLearn = Float.NaN; eyLearn = Float.NaN }

  // معامل جدار بعينه: x = true للجدار الأيسر/الأيمن، false للأعلى/الأسفل. نستعمل قيمة المحور إن تعلّمناها وإلا العام
  fun eFor(wallX: Boolean): Float {
    val v = if (wallX) exLearn else eyLearn
    return if (v.isNaN()) base else v
  }
  // استعادة قيم المحاور المحفوظة (NaN = غير متعلَّمة) دون مسحها
  fun restoreAxes(x: Float, y: Float) {
    exLearn = if (x.isNaN() || x < E_MIN || x > E_MAX) Float.NaN else x
    eyLearn = if (y.isNaN() || y < E_MIN || y > E_MAX) Float.NaN else y
  }
  val eX: Float get() = eFor(true)
  val eY: Float get() = eFor(false)

  private val samples = ArrayList<Float>()
  private val sx = ArrayList<Float>()
  private val sy = ArrayList<Float>()

  // وسيط مع رفض الشواذ: بعد توفّر عيّنات كافية نرفض أي قيمة تبعد عن الوسيط أكثر من max(0.08، 4×MAD)
  private fun median(l: List<Float>): Float { val s = l.sorted(); return s[s.size / 2] }

  private fun accept(l: MutableList<Float>, e: Float): Boolean {
    if (l.size >= MIN_SAMPLES) {
      val m = median(l)
      val mad = median(l.map { abs(it - m) })
      if (abs(e - m) > max(0.08f, 4f * mad)) return false
    }
    l.add(e); if (l.size > KEEP) l.removeAt(0)
    return true
  }

  // يضيف عيّنة قياس. axis: 1 = جدار عمودي (x)، 0 = جدار أفقي (y)، -1 = غير معروف (للعام فقط).
  // يرجع true إذا تغيّر أي معامل فعلاً (بعد 8 عيّنات على الأقل)
  fun addEsample(e: Float, axis: Int = -1): Boolean {
    if (e.isNaN() || e < E_MIN || e > E_MAX) return false
    if (!accept(samples, e)) return false
    var changed = false
    if (samples.size >= MIN_SAMPLES) {
      val m = median(samples)
      if (abs(m - base) >= HYST) { base = m; changed = true }
    }
    if (axis >= 0) {
      val l = if (axis == 1) sx else sy
      if (accept(l, e) && l.size >= MIN_SAMPLES) {
        val m = median(l)
        val cur = if (axis == 1) exLearn else eyLearn
        if (cur.isNaN() || abs(m - cur) >= HYST) {
          if (axis == 1) exLearn = m else eyLearn = m
          changed = true
        }
      }
    }
    return changed
  }
  fun clearSamples() { samples.clear(); sx.clear(); sy.clear(); exLearn = Float.NaN; eyLearn = Float.NaN }
  val sampleCount: Int get() = samples.size
  val sampleCountX: Int get() = sx.size
  val sampleCountY: Int get() = sy.size

  // نقطة «الفرد» للجدار: الهدف المنعكس الذي يجعل الخط المستقيم نحوه هو المسار الحقيقي بعد الارتداد
  fun unfold(coord: Float, wall: Float, e: Float): Float = wall + (wall - coord) / e
}
