package com.gili.billiards
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.*

class Shot(val cx: Float, val cy: Float, val gx: Float, val gy: Float, val tx: Float, val ty: Float,
           val px: Float, val py: Float, val r: Float, val cut: Float, val power: Int, val bx: Float, val by: Float)
// pts = مواقع كل الكرات (x,y بالبكسل) لمعرفة هل استقرت الكرات
class Analysis(val shots: List<Shot>, val msg: String, val pts: FloatArray = FloatArray(0), val r: Float = 0f)
private class B(val cx: Float, val cy: Float, val sc: Float)

object Analyzer {
  const val S = 4
  private fun seg(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay; val l = dx * dx + dy * dy
    val t = if (l == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
    return hypot(x - (ax + t * dx), y - (ay + t * dy))
  }

  // مكوّنات متصلة (4 اتجاهات) من الخلايا الصحيحة في mask
  private fun comps(m: BooleanArray, gw: Int, gh: Int, x0: Int, y0: Int, x1: Int, y1: Int): List<IntArray> {
    val seen = BooleanArray(m.size); val st = IntArray(m.size); val buf = IntArray(m.size)
    val out = ArrayList<IntArray>()
    for (sy in y0..y1) for (sx in x0..x1) {
      val si = sy * gw + sx
      if (!m[si] || seen[si]) continue
      var sp = 0; st[sp++] = si; seen[si] = true; var cnt = 0
      while (sp > 0) {
        val i = st[--sp]; val x = i % gw; val y = i / gw
        buf[cnt++] = i
        if (x + 1 <= x1) { val ni = i + 1; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (x - 1 >= x0) { val ni = i - 1; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (y + 1 <= y1) { val ni = i + gw; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
        if (y - 1 >= y0) { val ni = i - gw; if (m[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni } }
      }
      out.add(buf.copyOf(cnt))
    }
    return out
  }

  // pix = شبكة بكسلات مصغّرة (كل S بكسل)، حجمها gw × gh
  fun analyze(pix: IntArray, gw: Int, gh: Int, ex: Rect? = null): Analysis {
    val n = gw * gh
    // 1) لون الطاولة: اللون السائد في وسط الشاشة (لأن الخلفية قد تكون الأكثر انتشاراً)
    val hv = FloatArray(3)
    val H = FloatArray(n); val Sa = FloatArray(n); val V = FloatArray(n)
    for (i in 0 until n) { Color.colorToHSV(pix[i], hv); H[i] = hv[0]; Sa[i] = hv[1]; V[i] = hv[2] }
    val cy0 = (gh * 0.3f).toInt(); val cy1 = (gh * 0.7f).toInt(); val cx0 = (gw * 0.3f).toInt(); val cx1 = (gw * 0.7f).toInt()
    val hist = IntArray(36); var tot = 0
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val i = y * gw + x
      if (Sa[i] > 0.3f && V[i] > 0.3f) { hist[(H[i] / 10f).toInt().coerceIn(0, 35)]++; tot++ }
    }
    if (tot < 50) return Analysis(emptyList(), "لا أرى طاولة — افتح اللعبة")
    var pkb = 0
    for (b in 1 until 36) if (hist[b] > hist[pkb]) pkb = b
    val center = pkb * 10f + 5f
    var so = 0.0; var ss = 0.0; var vs = 0.0; var nn = 0
    for (y in cy0 until cy1) for (x in cx0 until cx1) {
      val i = y * gw + x
      if (Sa[i] > 0.3f && V[i] > 0.3f) {
        var o = H[i] - center
        while (o > 180f) o -= 360f
        while (o < -180f) o += 360f
        if (abs(o) < 20f) { so += o; ss += Sa[i]; vs += V[i]; nn++ }
      }
    }
    if (nn == 0) return Analysis(emptyList(), "لا أرى طاولة — افتح اللعبة")
    val ref = center + (so / nn).toFloat(); val sref = (ss / nn).toFloat(); val vref = (vs / nn).toFloat()
    // نموذج محلي للون الطاولة: يتحمّل التدرج في الإضاءة، ويفرّق كرات بلون قريب من القماش (أزرق على أزرق)
    val gw1 = gw + 1
    val iC = DoubleArray(gw1 * (gh + 1)); val iH = DoubleArray(gw1 * (gh + 1))
    val iS = DoubleArray(gw1 * (gh + 1)); val iV = DoubleArray(gw1 * (gh + 1))
    val ho = FloatArray(n); val loose = BooleanArray(n)
    for (y in 0 until gh) for (x in 0 until gw) {
      val i = y * gw + x
      var o = H[i] - ref
      while (o > 180f) o -= 360f
      while (o < -180f) o += 360f
      ho[i] = o
      val l = abs(o) < 20f && Sa[i] > 0.35f * sref && V[i] > 0.5f * vref
      loose[i] = l
      val a = (y + 1) * gw1 + x + 1; val b = y * gw1 + x + 1; val cc2 = (y + 1) * gw1 + x; val d0 = y * gw1 + x
      iC[a] = (if (l) 1.0 else 0.0) + iC[b] + iC[cc2] - iC[d0]
      iH[a] = (if (l) o.toDouble() else 0.0) + iH[b] + iH[cc2] - iH[d0]
      iS[a] = (if (l) Sa[i].toDouble() else 0.0) + iS[b] + iS[cc2] - iS[d0]
      iV[a] = (if (l) V[i].toDouble() else 0.0) + iV[b] + iV[cc2] - iV[d0]
    }
    fun box(I: DoubleArray, xa: Int, ya: Int, xb: Int, yb: Int) = I[yb * gw1 + xb] - I[ya * gw1 + xb] - I[yb * gw1 + xa] + I[ya * gw1 + xa]
    val wr = 10
    val felt = BooleanArray(n)
    for (y in 0 until gh) for (x in 0 until gw) {
      val i = y * gw + x
      if (!loose[i]) continue
      val xa = max(0, x - wr); val xb = min(gw, x + wr + 1); val ya = max(0, y - wr); val yb = min(gh, y + wr + 1)
      val cnt = box(iC, xa, ya, xb, yb)
      if (cnt < 0.15 * (xb - xa) * (yb - ya)) continue
      val hm = (box(iH, xa, ya, xb, yb) / cnt).toFloat()
      val sm = (box(iS, xa, ya, xb, yb) / cnt).toFloat()
      val vm = (box(iV, xa, ya, xb, yb) / cnt).toFloat()
      felt[i] = abs(ho[i] - hm) < 7f && abs(Sa[i] - sm) < 0.25f && abs(V[i] - vm) < 0.2f
    }
    // تجاهل مكان الزر العائم حتى لا يُحسب ككرة
    if (ex != null) for (y in max(0, ex.top) until min(gh, ex.bottom)) for (x in max(0, ex.left) until min(gw, ex.right)) felt[y * gw + x] = true
    // 2) حدود الطاولة
    val rc = IntArray(gh); val cc = IntArray(gw)
    for (y in 0 until gh) for (x in 0 until gw) if (felt[y * gw + x]) { rc[y]++; cc[x]++ }
    val rm = rc.max(); val cm = cc.max()
    val y0 = rc.indexOfFirst { it > rm * 0.5 }; val y1 = rc.indexOfLast { it > rm * 0.5 }
    val x0 = cc.indexOfFirst { it > cm * 0.5 }; val x1 = cc.indexOfLast { it > cm * 0.5 }
    if (x0 < 0 || y0 < 0 || x1 - x0 < 20 || y1 - y0 < 10) return Analysis(emptyList(), "لم أجد الطاولة — افتح اللعبة")
    val xm = (x0 + x1) / 2f
    val pk = listOf(
      x0.toFloat() to y0.toFloat(), x1.toFloat() to y0.toFloat(), x0.toFloat() to y1.toFloat(),
      x1.toFloat() to y1.toFloat(), xm to y0.toFloat(), xm to y1.toFloat())
    val tw = (x1 - x0).toFloat()
    fun near(x: Float, y: Float) = pk.any { hypot(x - it.first, y - it.second) < 0.035f * tw }
    // 3) كل ما ليس لون الطاولة داخل الحدود
    val mask = BooleanArray(n)
    for (y in y0..y1) for (x in x0..x1) mask[y * gw + x] = !felt[y * gw + x]
    // 4) حجم الكرة = وسيط البقع المستديرة، وإلا نسبة من عرض الطاولة
    val ds = ArrayList<Float>()
    for (c in comps(mask, gw, gh, x0, y0, x1, y1)) {
      if (c.size < 6) continue
      var mnx = Int.MAX_VALUE; var mxx = -1; var mny = Int.MAX_VALUE; var mxy = -1; var sx = 0L; var sy = 0L
      for (i in c) { val x = i % gw; val y = i / gw; sx += x; sy += y
        if (x < mnx) mnx = x; if (x > mxx) mxx = x; if (y < mny) mny = y; if (y > mxy) mxy = y }
      val bw = mxx - mnx + 1; val bh = mxy - mny + 1
      val round = max(bw, bh) <= 1.3f * min(bw, bh) && c.size >= 0.6f * bw * bh
      if (round && !near(sx.toFloat() / c.size, sy.toFloat() / c.size)) ds.add((bw + bh) / 2f)
    }
    ds.sort()
    val d = (if (ds.isEmpty()) 0.03f * tw else ds[ds.size / 2]).coerceIn(0.02f * tw, 0.045f * tw)
    // 5) تآكل (erosion) يزيل الخطوط الرفيعة (عصا التصويب وخط اللعبة) ويترك الكرات
    val re = max(1, (d * 0.33f).roundToInt())
    val offs = ArrayList<Int>()
    for (dy in -re..re) for (dx in -re..re) if (dx * dx + dy * dy <= re * re) offs.add(dy * gw + dx)
    val er = BooleanArray(n)
    for (y in y0 + re..y1 - re) for (x in x0 + re..x1 - re) {
      val i = y * gw + x
      if (!mask[i]) continue
      var ok = true
      for (o in offs) if (!mask[i + o]) { ok = false; break }
      er[i] = ok
    }
    val exp = (Math.PI * max(0.5f, d / 2 - re) * max(0.5f, d / 2 - re)).toFloat()
    val rr = max(2, (d / 2).toInt())
    val found = ArrayList<B>()
    for (c in comps(er, gw, gh, x0, y0, x1, y1)) {
      if (c.size < max(2f, 0.3f * exp) || c.size > 4 * exp + 10) continue
      var sx = 0L; var sy = 0L
      var mnx = Int.MAX_VALUE; var mxx = -1; var mny = Int.MAX_VALUE; var mxy = -1
      for (i in c) { val x = i % gw; val y = i / gw; sx += x; sy += y
        if (x < mnx) mnx = x; if (x > mxx) mxx = x; if (y < mny) mny = y; if (y > mxy) mxy = y }
      val bx = sx.toFloat() / c.size; val by = sy.toFloat() / c.size
      if (near(bx, by)) continue
      val ew = mxx - mnx + 1; val eh = mxy - mny + 1
      if (max(ew, eh) > 2.2f * min(ew, eh) || c.size < 0.4f * ew * eh) continue   // ليست دائرية
      val cX = bx.roundToInt(); val cY = by.roundToInt()
      // الكرة قرص مصمت ومعزول: داخلها غير طاولة وحولها طاولة (يستبعد الحروف والنصوص)
      val r2 = max(2, (d / 2 * 0.85f).toInt()); var inN = 0; var inT = 0
      for (dy in -r2..r2) for (dx in -r2..r2) if (dx * dx + dy * dy <= r2 * r2) {
        if (mask[(cY + dy).coerceIn(0, gh - 1) * gw + (cX + dx).coerceIn(0, gw - 1)]) inN++; inT++ }
      if (inN < 0.85f * inT) continue
      val ri = d / 2 + 1; val ro = d / 2 + 3; val q = ro.toInt() + 1; var ringN = 0; var ringT = 0
      for (dy in -q..q) for (dx in -q..q) { val dd = (dx * dx + dy * dy).toFloat()
        if (dd >= ri * ri && dd <= ro * ro) {
          if (mask[(cY + dy).coerceIn(0, gh - 1) * gw + (cX + dx).coerceIn(0, gw - 1)]) ringN++; ringT++ } }
      if (ringN > 0.5f * ringT) continue
      // بياض الكرة: الكرة البيضاء بيضاء بالكامل بلا ألوان
      val bX = cX; val bY = cY
      var white = 0; var col = 0; var tt = 0
      for (dy in -rr..rr) for (dx in -rr..rr) {
        if (dx * dx + dy * dy > rr * rr) continue
        val x = (bX + dx).coerceIn(0, gw - 1); val y = (bY + dy).coerceIn(0, gh - 1)
        val c0 = pix[y * gw + x]
        val mx = max(Color.red(c0), max(Color.green(c0), Color.blue(c0)))
        val mn = min(Color.red(c0), min(Color.green(c0), Color.blue(c0)))
        if (mn > 170 && mx - mn < 45) white++
        if (mx - mn > 70) col++
        tt++
      }
      found.add(B(bx, by, (white - 1.5f * col) / max(1, tt)))
    }
    if (found.size < 2) return Analysis(emptyList(), "لم أجد كرات كافية")
    val cue = found.maxByOrNull { it.sc }!!
    if (cue.sc < 0.25f) return Analysis(emptyList(), "لم أجد الكرة البيضاء")
    val pts = FloatArray(found.size * 2)
    for ((k, b) in found.withIndex()) { pts[2 * k] = b.cx * S + S / 2f; pts[2 * k + 1] = b.cy * S + S / 2f }
    // 6) البحث عن الضربات (مباشرة + ارتداد من جدار)
    val r = d * S / 2f; val W = ((x1 - x0) * S).toFloat()
    val lx = x0 * S + r; val hx = x1 * S - r; val ly = y0 * S + r; val hy = y1 * S - r
    val cx = cue.cx * S + S / 2f; val cy = cue.cy * S + S / 2f
    // 5) البحث عن الضربات (مباشرة + ارتداد من جدار)
    val out = ArrayList<Pair<Float, Shot>>()
    for (t in found) {
      if (t === cue) continue
      val tx = t.cx * S + S / 2f; val ty = t.cy * S + S / 2f
      for (p in pk) {
        val ppx = p.first * S; val ppy = p.second * S
        for (wl in 0..4) { // 0 مباشر، 1..4 ارتداد
          var ax = ppx; var ay = ppy
          if (wl == 1) ax = 2 * lx - ppx
          if (wl == 2) ax = 2 * hx - ppx
          if (wl == 3) ay = 2 * ly - ppy
          if (wl == 4) ay = 2 * hy - ppy
          val dl = hypot(ax - tx, ay - ty); if (dl < 1f) continue
          val ux = (ax - tx) / dl; val uy = (ay - ty) / dl
          var bx = Float.NaN; var by = Float.NaN
          if (wl > 0) {
            val k = when (wl) { 1 -> (lx - tx) / (ax - tx); 2 -> (hx - tx) / (ax - tx); 3 -> (ly - ty) / (ay - ty); else -> (hy - ty) / (ay - ty) }
            if (k.isNaN() || k <= 0.02f || k >= 0.98f) continue
            bx = tx + (ax - tx) * k; by = ty + (ay - ty) * k
          }
          val gx = tx - ux * 2 * r; val gy = ty - uy * 2 * r
          if (gx < lx || gx > hx || gy < ly || gy > hy) continue
          val vl = hypot(gx - cx, gy - cy); if (vl < 1f) continue
          val cos = ((gx - cx) * ux + (gy - cy) * uy) / vl
          if (cos < 0.35f) continue
          var ok = true
          for (o in found) {
            if (o === cue || o === t) continue
            val ox = o.cx * S + S / 2f; val oy = o.cy * S + S / 2f
            val hit = seg(ox, oy, cx, cy, gx, gy) < 1.9f * r ||
              (if (wl == 0) seg(ox, oy, tx, ty, ppx, ppy) < 1.9f * r
               else seg(ox, oy, tx, ty, bx, by) < 1.9f * r || seg(ox, oy, bx, by, ppx, ppy) < 1.9f * r)
            if (hit) { ok = false; break }
          }
          if (!ok) continue
          val sc = cos * 2 - (vl + dl) / W - (if (wl > 0) 0.6f else 0f)
          val pw = (30 + 70 * (vl + dl) / (1.5f * W) + (if (wl > 0) 10 else 0)).toInt().coerceIn(20, 100)
          out.add(sc to Shot(cx, cy, gx, gy, tx, ty, ppx, ppy, r,
            Math.toDegrees(acos(cos.toDouble().coerceIn(-1.0, 1.0))).toFloat(), pw, bx, by))
        }
      }
    }
    val res = out.sortedByDescending { it.first }.take(5).map { it.second }
    return Analysis(res, if (res.isEmpty()) "لا توجد ضربة واضحة" else "", pts, r)
  }
}
