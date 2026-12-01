package com.gili.billiards
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class ShotModelTest {
  @After fun reset() { ShotModel.clear() }

  @Test fun probIsHalfWithoutModel() {
    assertFalse(ShotModel.loaded)
    assertEquals(0.5, ShotModel.prob(DoubleArray(ShotModel.N)), 1e-12)
  }

  @Test fun probFollowsWeights() {
    val z = DoubleArray(ShotModel.N)
    ShotModel.set(z, DoubleArray(ShotModel.N) { 1.0 }, doubleArrayOf(-2.0, 0.0, 0.0, 0.0, 0.0, 0.0), 0.0, 10)
    assertTrue(ShotModel.loaded)
    val easy = ShotModel.prob(doubleArrayOf(0.0, 0.3, 0.3, 0.0, 0.0, 0.0))
    val hard = ShotModel.prob(doubleArrayOf(1.0, 0.3, 0.3, 0.0, 0.0, 0.3))
    assertEquals(0.5, easy, 1e-9)
    assertTrue(hard < easy)
  }

  @Test fun featuresMatchDefinition() {
    val w = 2400; val h = 1080
    val cal = TableCalibrator.build(w, h, TableCalibrator.prior(w, h))
    val tm = TableMap(cal, 24.8f)
    val s = Shot(cal.l + 300f, cal.t + 300f, cal.l + 600f, cal.t + 300f, cal.l + 700f, cal.t + 300f,
      cal.l + 1000f, cal.t + 300f, 24.8f, 30f, 50, Float.NaN, Float.NaN)
    s.pocketIdx = 1
    val f = ShotModel.features(tm, s)
    assertEquals(ShotModel.N, f.size)
    assertEquals(Math.toRadians(30.0), f[0], 1e-6)
    assertEquals(300f / tm.unit / 100.0, f[1], 1e-4)
    assertEquals(300f / tm.unit / 100.0, f[2], 1e-4)
    assertEquals(0.0, f[3], 0.0)
    assertEquals(1.0, f[4], 0.0)
  }
}
