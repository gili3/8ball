package com.gili.billiards
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

// اختبارات نموذج الطاولة الموحَّد: التحقق من الاتساق، التصحيح، نصف القطر، تحويل الإحداثيات
class TableModelTest {
  private fun pks(c: Calib, dx: FloatArray = FloatArray(6), dy: FloatArray = FloatArray(6)): List<Pk> {
    val sq = 0.7071f
    val ax = floatArrayOf(-sq, 0f, sq, -sq, 0f, sq); val ay = floatArrayOf(-sq, -1f, -sq, sq, 1f, sq)
    return (0 until 6).map { Pk(c.pk[2 * it] + dx[it], c.pk[2 * it + 1] + dy[it], ax[it], ay[it], if (it % 3 == 1) 0.7f else 0.8f) }
  }
  private fun base(w: Int = 2400, h: Int = 1080) = TableCalibrator.build(w, h, TableCalibrator.prior(w, h))

  @Test fun cleanLayoutIsFullyConsistent() {
    val c = base(); val m = TableModel.build(c, pks(c), 24.8f)
    assertEquals(emptyList<String>(), m.report.issues)
    assertEquals(1f, m.report.score, 1e-4f)
    assertFalse(m.report.pocketsSnapped)
    assertEquals(24.8f, m.r, 1e-4f)
    assertTrue(m.report.ok)
  }

  @Test fun smallPocketJitterIsSnappedToSymmetricLayout() {
    val c = base()
    val dx = floatArrayOf(3f, -2f, 2f, -3f, 3f, -2f); val dy = floatArrayOf(-3f, 2f, 3f, 2f, -3f, -2f)
    val m = TableModel.build(c, pks(c, dx, dy), 24.8f)
    assertTrue(m.report.pocketsSnapped)
    // بعد التصحيح: الزوايا متناظرة تماماً والمنتصفان عند منتصف الطول
    val p = m.pockets
    assertEquals(p[0].x, p[3].x, 1e-3f); assertEquals(p[2].x, p[5].x, 1e-3f)
    assertEquals(p[0].y, p[2].y, 1e-3f); assertEquals(p[3].y, p[5].y, 1e-3f)
    assertEquals((p[0].x + p[2].x) / 2f, p[1].x, 1e-3f); assertEquals((p[3].x + p[5].x) / 2f, p[4].x, 1e-3f)
    // التصحيح أقرب للحقيقة من القراءة المضطربة
    val noisy = pks(c, dx, dy)
    val before = (0 until 6).sumOf { hypot(noisy[it].x - c.pk[2 * it], noisy[it].y - c.pk[2 * it + 1]).toDouble() }
    val after = (0 until 6).sumOf { hypot(p[it].x - c.pk[2 * it], p[it].y - c.pk[2 * it + 1]).toDouble() }
    assertTrue("before=$before after=$after", after < before)
    // الاتجاهات تبقى كما هي
    for (k in 0 until 6) { assertEquals(noisy[k].ax, p[k].ax, 0f); assertEquals(noisy[k].minQ, p[k].minQ, 0f) }
  }

  @Test fun largePocketDeviationIsReportedNotSilentlyMoved() {
    val c = base()
    val dx = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f); val dy = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f)
    dx[1] = 150f   // الجيب الأوسط العلوي منحرف ~10% من العرض
    val given = pks(c, dx, dy)
    val m = TableModel.build(c, given, 24.8f)
    assertTrue("pockets" in m.report.issues)
    assertFalse(m.report.pocketsSnapped)
    assertEquals(given[1].x, m.pockets[1].x, 1e-3f)
    assertTrue(m.report.score < 1f)
  }

  @Test fun radiusUsesMeasuredWhenPlausibleElseExpected() {
    val c = base()
    val exp = (c.r - c.l) * TableCalibrator.BALL_R_RATIO
    assertEquals(exp * 1.05f, TableModel.build(c, pks(c), exp * 1.05f).r, 1e-3f)
    val bad = TableModel.build(c, pks(c), exp * 1.6f)
    assertEquals(exp, bad.r, 1e-3f); assertTrue("radius" in bad.report.issues)
    val zero = TableModel.build(c, pks(c), 0f)
    assertEquals(exp, zero.r, 1e-3f)
  }

  @Test fun wrongAspectAndPocketCountAreFlagged() {
    val c = base()
    val tall = Calib(c.w, c.h, c.pk, c.l, c.t, c.r, c.b + 500f)
    assertTrue("aspect" in TableModel.build(tall, pks(c), 24.8f).report.issues)
    val few = TableModel.build(c, pks(c).take(4), 24.8f)
    assertTrue("pocket-count" in few.report.issues); assertFalse(few.report.ok)
  }

  @Test fun boundsInconsistentWithPocketsIsFlagged() {
    val c = base()
    val shifted = Calib(c.w, c.h, c.pk, c.l + 80f, c.t, c.r + 80f, c.b)   // قماش مزاح 80 بكسل عن الجيوب
    assertTrue("bounds-vs-pockets" in TableModel.build(shifted, pks(c), 24.8f).report.issues)
  }

  // طاولة بموضع/مقياس مختلف عن المرجع (شاشة أخرى) تبقى متسقة، والإحداثيات بالبوصة ثابتة
  @Test fun otherScreensStayConsistentAndMapIdentically() {
    val ref = TableModel.build(base(), pks(base()), 24.8f)
    for ((w, h) in listOf(1200 to 540, 3200 to 1440, 2160 to 1080)) {
      val c = base(w, h); val sc = h / 1080f
      val m = TableModel.build(c, pks(c), 24.8f * sc)
      assertEquals("$w×$h ${m.report}", emptyList<String>(), m.report.issues)
      // مركز كل جيب بالبوصة متطابق مع المرجع
      for (k in 0 until 6) {
        val (u0, v0) = ref.toTable(ref.pockets[k].x, ref.pockets[k].y)
        val (u1, v1) = m.toTable(m.pockets[k].x, m.pockets[k].y)
        assertEquals(u0, u1, 0.05f); assertEquals(v0, v1, 0.05f)
      }
      assertEquals(ref.map.ballRadiusIn, m.map.ballRadiusIn, 0.02f)
    }
  }

  @Test fun coordinateRoundTrip() {
    val c = base(); val m = TableModel.build(c, pks(c), 24.8f)
    for ((u, v) in listOf(0f to 0f, 100f to 50f, 37.5f to 12.25f)) {
      val (x, y) = m.fromTable(u, v); val (u2, v2) = m.toTable(x, y)
      assertEquals(u, u2, 1e-3f); assertEquals(v, v2, 1e-3f)
    }
    assertEquals(m.cal.l + m.r, m.lx, 1e-3f); assertEquals(m.cal.b - m.r, m.hy, 1e-3f)
  }

  // جيوب مضطربة ضمن الضجيج الواقعي: الضربات المخطَّطة بعد التصحيح لا تسوء
  @Test fun snappingDoesNotHurtPlanning() {
    val rnd = java.util.Random(9)
    val c = base()
    var worstShift = 0f
    for (t in 0 until 50) {
      val dx = FloatArray(6) { (rnd.nextGaussian() * 1.2).toFloat() }; val dy = FloatArray(6) { (rnd.nextGaussian() * 1.2).toFloat() }
      val m = TableModel.build(c, pks(c, dx, dy), 24.8f)
      assertTrue(m.report.issues.isEmpty())
      for (k in 0 until 6) worstShift = maxOf(worstShift, hypot(m.pockets[k].x - c.pk[2 * k], m.pockets[k].y - c.pk[2 * k + 1]))
    }
    assertTrue("أسوأ انحراف بعد التصحيح $worstShift", worstShift < 3.5f)   // ضجيج 1.2px σ → بعد المتوسط يقلّ
  }
}
