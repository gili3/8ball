package com.gili.billiards
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

// اختبارات دقة: المسارات (ارتداد الجدار)، التصادمات (الكرة الشبحية 90°)، المعايرة، الفيزياء، تحويل الإحداثيات
class AccuracyTest {
  @After fun reset() { Physics.eN = 1f; Physics.clearSamples() }

  private fun ball(x: Float, y: Float, r: Float) = Ball(x, y, r, Analyzer.T_SOLID, 0f)
  private val noPk = emptyList<Pair<Float, Float>>()

  // ---------- المسارات ----------
  @Test fun straightShotStopsAtContact() {
    val r = 10f
    val rr = Geo.trace(0f, 0f, 1f, 0f, 0f, 1000f, -100f, 100f, r, listOf(ball(500f, 0f, r)), null, noPk, 3)
    assertNotNull(rr.hit)
    assertEquals(480f, rr.gx, 0.01f)   // تماس المركزين على بعد 2r
    assertEquals(0f, rr.gy, 0.01f)
  }

  @Test fun idealWallBounce() {
    val rr = Geo.trace(100f, 250f, 1f, 1f, 0f, 1000f, 0f, 500f, 5f, emptyList(), null, noPk, 1)
    assertEquals(6, rr.pts.size)
    assertEquals(350f, rr.pts[2], 0.5f); assertEquals(500f, rr.pts[3], 0.5f)
    assertEquals(850f, rr.pts[4], 0.5f); assertEquals(0f, rr.pts[5], 0.5f)
  }

  @Test fun bounceWithRestitution() {
    Physics.eN = 0.8f
    val rr = Geo.trace(100f, 250f, 1f, 1f, 0f, 1000f, 0f, 500f, 5f, emptyList(), null, noPk, 1)
    assertEquals(975f, rr.pts[4], 0.5f)   // 500 / 0.8 + 350
    assertEquals(0f, rr.pts[5], 0.5f)
  }

  // الفرد الهندسي في Planner يجب أن يطابق تتبّع Geo.trace لأي معامل ارتداد
  @Test fun bankUnfoldMatchesTrace() {
    for (e in floatArrayOf(1f, 0.9f, 0.8f)) {
      Physics.eN = e
      val tx = 400f; val ty = 250f; val px = 900f; val py = 300f; val hy = 500f
      val ay = Physics.unfold(py, hy, e)
      val k = (hy - ty) / (ay - ty)
      val bx = tx + (px - tx) * k
      val rr = Geo.trace(tx, ty, bx - tx, hy - ty, 0f, 1000f, 0f, hy, 1f, emptyList(), null, listOf(px to py), 3)
      assertTrue("e=$e", rr.pocket)
    }
  }

  // ---------- التصادمات ----------
  @Test fun ghostBallGeometry() {
    val r = 10f
    val t = ball(600f, 250f, r)
    val g = 600f - 2 * r; val gy = 250f                       // الكرة الشبحية لإدخال الهدف نحو +x
    val ang = atan2((gy - 300f).toDouble(), (g - 200f).toDouble())
    val ar = Planner.buildAim(ang, 200f, 300f, listOf(t), 0f, 1000f, 0f, 500f, r, noPk)
    assertEquals(g, ar.gx, 0.3f); assertEquals(gy, ar.gy, 0.3f)
    // الكرة الهدف تنطلق على خط المركزين (+x)
    assertEquals(600f, ar.obj[0], 0.3f)
    assertEquals(0f, ar.obj[3] - ar.obj[1], 0.5f)
    assertTrue(ar.obj[2] > ar.obj[0])
    // البيضاء بعد التصادم تتجه عمودياً على خط المركزين (قاعدة 90°)
    assertTrue(ar.cue.size >= 4)
    assertEquals(0f, ar.cue[2] - ar.cue[0], 0.5f)
    assertTrue(ar.cue[3] < ar.cue[1])
  }

  // ---------- التخطيط على طاولة حقيقية ----------
  private fun scene(): Scene {
    val cal = TableCalibrator.build(2400, 1080, TableCalibrator.prior(2400, 1080))
    val sq = 0.7071f
    val ax = floatArrayOf(-sq, 0f, sq, -sq, 0f, sq); val ay = floatArrayOf(-sq, -1f, -sq, sq, 1f, sq)
    val pk = (0 until 6).map { Pk(cal.pk[2 * it], cal.pk[2 * it + 1], ax[it], ay[it], if (it % 3 == 1) 0.7f else 0.8f) }
    val sc = Scene(); sc.setTable(cal, pk, 24.8f)
    return sc
  }

  @Test fun plannedShotsAreGeometricallyConsistent() {
    val sc = scene()
    val c = Track(1, 1200f, 650f, Analyzer.T_CUE, 1f).apply { confirmed = true }
    val t = Track(2, 900f, 500f, Analyzer.T_SOLID, 0f).apply { confirmed = true }
    sc.tracks.add(c); sc.tracks.add(t); sc.cueId = 1
    Planner.replan(sc, 0L)
    assertTrue("لا ضربات", sc.shots.isNotEmpty())
    for (s in sc.shots) {
      assertEquals(2f * 24.8f, hypot(s.tx - s.gx, s.ty - s.gy), 0.5f)        // الشبحية على بعد 2r من الهدف
      assertTrue(s.gx >= sc.lx && s.gx <= sc.hx && s.gy >= sc.ly && s.gy <= sc.hy)
      val near = sc.pockets.minOf { hypot(it.x - s.px, it.y - s.py) }
      assertTrue("نقطة الجيب بعيدة: $near", near <= 0.6f * 24.8f)             // داخل فم الجيب
    }
  }

  // ---------- المعايرة والإحداثيات ----------
  @Test fun calibrationPriorMatchesMeasuredPreset() {
    val a = TableCalibrator.build(2400, 1080, TableCalibrator.prior(2400, 1080))
    val b = Calib.preset(2400, 1080)!!
    for (i in 0 until 12) assertEquals(b.pk[i], a.pk[i], 0.5f)
    assertEquals(b.l, a.l, 0.5f); assertEquals(b.t, a.t, 0.5f); assertEquals(b.r, a.r, 0.5f); assertEquals(b.b, a.b, 0.5f)
  }

  @Test fun fromCornersReproducesLayout() {
    val a = TableCalibrator.fromCorners(2400, 1080, 448f, 1952f, 233f, 1008f)
    for (k in 0 until 6) { assertEquals(TableCalibrator.PX[k], a.pk[2 * k], 0.01f); assertEquals(TableCalibrator.PY[k], a.pk[2 * k + 1], 0.01f) }
    assertEquals(TableCalibrator.CL, a.l, 0.01f); assertEquals(TableCalibrator.CB, a.b, 0.01f)
  }

  @Test fun tableMapUnits() {
    val cal = TableCalibrator.build(2400, 1080, TableCalibrator.prior(2400, 1080))
    val m = TableMap(cal, 24.8f)
    assertEquals(1.99f, m.aspect, 0.05f)                       // طاولة 2:1 تقريباً
    assertEquals(1.70f, m.ballRadiusIn, 0.05f)
    assertEquals(24.8f, m.expectedRadiusPx, 0.3f)
    assertEquals(37.5f, m.u(m.x(37.5f)), 1e-3f); assertEquals(12.25f, m.v(m.y(12.25f)), 1e-3f)
    // نفس الطاولة على شاشة بدقة مختلفة: نفس الإحداثيات بالبوصة
    val c2 = TableCalibrator.build(1200, 540, TableCalibrator.prior(1200, 540))
    val m2 = TableMap(c2, 12.4f)
    assertEquals(m.ballRadiusIn, m2.ballRadiusIn, 0.01f)
    assertEquals(m.heightIn, m2.heightIn, 0.05f)
  }

  @Test fun calLockNeedsConsistentFrames() {
    val base = TableCalibrator.build(2400, 1080, TableCalibrator.prior(2400, 1080))
    val l1 = CalLock()
    var res: Calib? = null
    for (i in 0 until 5) res = l1.add(base)
    assertNotNull(res); assertNotNull(l1.locked)
    val l2 = CalLock()
    for (i in 0 until 9) {
      val j = if (i % 2 == 0) 12f else -12f
      l2.add(Calib(2400, 1080, base.pk, base.l + j, base.t, base.r, base.b))
    }
    assertNull(l2.locked)                                         // تذبذب كبير: لا قفل
  }

  // ---------- الفيزياء ----------
  @Test fun physicsLearnsMedianAndRejectsOutliers() {
    for (i in 0 until 7) assertFalse(Physics.addEsample(0.9f))
    assertTrue(Physics.addEsample(0.9f))
    assertEquals(0.9f, Physics.eN, 1e-4f)
    assertFalse(Physics.addEsample(2.0f))                          // خارج المدى
    for (i in 0 until 3) Physics.addEsample(0.5f)                  // شواذ لا تغيّر الوسيط
    assertEquals(0.9f, Physics.eN, 1e-4f)
  }
}
