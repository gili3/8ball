package com.gili.billiards
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.*

// اختيار الكرة يدوياً/بالتصويب، ونوع المسار (مباشر/ارتداد)، وقياس الارتداد لكل محور
class RouteSelectTest {
  @After fun reset() { Physics.eN = 1f; Physics.clearSamples() }

  private val W = 2400; private val H = 1080
  private fun table(): Scene {
    val cal = TableCalibrator.build(W, H, TableCalibrator.prior(W, H))
    val sq = 0.7071f
    val ax = floatArrayOf(-sq, 0f, sq, -sq, 0f, sq); val ay = floatArrayOf(-sq, -1f, -sq, sq, 1f, sq)
    val pk = (0 until 6).map { Pk(cal.pk[2 * it], cal.pk[2 * it + 1], ax[it], ay[it], if (it % 3 == 1) 0.7f else 0.8f) }
    return Scene().also { it.setTable(cal, pk, 24.8f) }
  }

  private fun randomScene(rnd: Random, n: Int): Scene {
    val sc = table()
    val pts = ArrayList<Pair<Float, Float>>()
    while (pts.size < n + 1) {
      val x = sc.lx + rnd.nextFloat() * (sc.hx - sc.lx); val y = sc.ly + rnd.nextFloat() * (sc.hy - sc.ly)
      if (pts.all { hypot(it.first - x, it.second - y) > 3.2f * sc.r }) pts.add(x to y)
    }
    for ((i, p) in pts.withIndex()) {
      val t = Track(i + 1, p.first, p.second, if (i == 0) Analyzer.T_CUE else Analyzer.T_SOLID, if (i == 0) 1f else 0f)
      t.confirmed = true; sc.tracks.add(t)
    }
    sc.cueId = 1
    return sc
  }

  @Test fun directModeGivesOnlyDirectShots() {
    val rnd = Random(3); var total = 0
    for (trial in 0 until 80) {
      val sc = randomScene(rnd, 3); sc.routeMode = 1
      Planner.replan(sc, 0L)
      for (s in sc.shots) { assertTrue(s.bx.isNaN()); assertEquals(0, s.wall); total++ }
    }
    assertTrue("لا ضربات مباشرة", total > 0)
  }

  @Test fun bankModeGivesOnlyBankShots() {
    val rnd = Random(4); var total = 0
    for (trial in 0 until 80) {
      val sc = randomScene(rnd, 3); sc.routeMode = 2
      Planner.replan(sc, 0L)
      for (s in sc.shots) { assertFalse(s.bx.isNaN()); assertTrue(s.wall in 1..4); total++ }
    }
    assertTrue("لا ضربات ارتداد", total > 0)
  }

  @Test fun manualTargetRestrictsShotsToThatBall() {
    val rnd = Random(5); var checked = 0
    for (trial in 0 until 60) {
      val sc = randomScene(rnd, 4)
      sc.manualTarget = 3
      Planner.replan(sc, 0L)
      for (s in sc.shots) { assertEquals(3, s.key / 100); checked++ }
    }
    assertTrue(checked > 0)
  }

  @Test fun aimedBallFollowsLiveAimLine() {
    val sc = table()
    val cue = Track(1, sc.lx + 200f, (sc.ly + sc.hy) / 2, Analyzer.T_CUE, 1f)
    val tgt = Track(2, sc.lx + 700f, (sc.ly + sc.hy) / 2 + 40f, Analyzer.T_SOLID, 0f)
    cue.confirmed = true; tgt.confirmed = true; sc.tracks.add(cue); sc.tracks.add(tgt); sc.cueId = 1
    sc.aimAngle = atan2(tgt.y - cue.y, tgt.x - cue.x); sc.aimIsLive = true
    Planner.refreshAim(sc, 0L)
    assertEquals(2, Planner.aimedBall(sc))
    sc.aimAngle = (-PI / 2).toFloat(); Planner.refreshAim(sc, 0L)     // تصويب عمودي بعيداً عن الكرة (يرتد بين الجدارين ولا يلمسها)
    assertEquals(-1, Planner.aimedBall(sc))
    sc.aimAngle = atan2(tgt.y - cue.y, tgt.x - cue.x); sc.aimIsLive = false; Planner.refreshAim(sc, 0L)
    assertEquals(-1, Planner.aimedBall(sc))                            // خط غير حيّ (مقترح) لا يختار شيئاً
  }

  @Test fun bankAngleMatchesGeometry() {
    // جدار أيسر: السقوط من (100,100) إلى (0,40) → dx=100, dy=60 → زاوية عن العمود = atan(60/100)
    val s = Shot(0f, 0f, 0f, 0f, 100f, 100f, 0f, 0f, 10f, 0f, 50, 0f, 40f)
    s.wall = 1
    assertEquals(Math.toDegrees(atan2(60.0, 100.0)).toFloat(), Planner.bankAngle(s), 0.01f)
    s.wall = 3                       // جدار علوي: العمود محور y
    assertEquals(Math.toDegrees(atan2(100.0, 60.0)).toFloat(), Planner.bankAngle(s), 0.01f)
  }

  @Test fun bounceIsMeasuredPerAxis() {
    for (i in 0 until 9) Physics.addEsample(0.90f, 1)      // جدران عمودية 0.90
    for (i in 0 until 9) Physics.addEsample(0.96f, 0)      // جدران أفقية 0.96
    assertEquals(0.90f, Physics.eFor(true), 0.011f)
    assertEquals(0.96f, Physics.eFor(false), 0.011f)
    Physics.eN = 0.8f                                       // التعيين المباشر يمسح قيم المحاور
    assertEquals(0.8f, Physics.eFor(true), 1e-4f)
    assertEquals(0.8f, Physics.eFor(false), 1e-4f)
  }

  @Test fun bounceOutliersAreRejected() {
    for (i in 0 until 10) Physics.addEsample(0.92f, 1)
    for (i in 0 until 5) Physics.addEsample(0.70f, 1)      // شواذ بعيدة عن الوسيط
    assertEquals(0.92f, Physics.eFor(true), 0.011f)
  }
}
