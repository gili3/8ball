package com.gili.billiards
import android.graphics.Color
import android.graphics.Rect
import kotlin.math.*

class Shot(val cx: Float, val cy: Float, val gx: Float, val gy: Float, val tx: Float, val ty: Float,
           val px: Float, val py: Float, val r: Float, val cut: Float, val power: Int, val bx: Float, val by: Float)
class Analysis(val shots: List<Shot>, val msg: String)
private class B(val cx: Float, val cy: Float, val br: Float)
private class Blob(val cells: IntArray, val cx: Float, val cy: Float, val d: Float, val round: Boolean)

object Analyzer {
  const val S = 4
  private fun key(c: Int) = ((Color.red(c) shr 5) shl 6) or ((Color.green(c) shr 5) shl 3) or (Color.blue(c) shr 5)
  private fun mn(c: Int) = minOf(Color.red(c), Color.green(c), Color.blue(c))
  private fun seg(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay; val l = dx * dx + dy * dy
    val t = if (l == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
    return hypot(x - (ax + t * dx), y - (ay + t * dy))
  }

  // pix = شبكة بكسلات مصغّرة (كل S بكسل)، حجمها gw × gh
  fun analyze(pix: IntArray, gw: Int, gh: Int, ex: Rect? = null): Analysis {
    // 1) لون الطاولة = أكثر لون تكراراً
    val hist = HashMap<Int, Int>()
    for (c in pix) { val k = key(c); hist[k] = (hist[k] ?: 0) + 1 }
    val fk = hist.maxByOrNull { it.value }?.key ?: return Analysis(emptyList(), "لا أرى صورة الشاشة")
    var sr = 0L; var sg = 0L; var sb = 0L; var n = 0L
    for (c in pix) if (key(c) == fk) { sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); n++ }
    if (n == 0L) return Analysis(emptyList(), "لا أرى صورة الشاشة")
    val mr = (sr / n).toInt(); val mg = (sg / n).toInt(); val mb = (sb / n).toInt()
    val felt = BooleanArray(pix.size) { abs(Color.red(pix[it]) - mr) + abs(Color.green(pix[it]) - mg) + abs(Color.blue(pix[it]) - mb) < 70 }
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
    fun near(x: Float, y: Float) = pk.any { hypot(x - it.first, y - it.second) < 0.03f * (x1 - x0) }
    // 3) بقع غير الطاولة داخل الحدود
    val seen = BooleanArray(pix.size); val st = IntArray(pix.size); val buf = IntArray(pix.size)
    val blobs = ArrayList<Blob>()
    for (sy in y0..y1) for (sx in x0..x1) {
      val si = sy * gw + sx
      if (felt[si] || seen[si]) continue
      var sp = 0; st[sp++] = si; seen[si] = true
      var cnt = 0; var sxx = 0L; var syy = 0L
      var mnx = sx; var mxx = sx; var mny = sy; var mxy = sy
      while (sp > 0) {
        val i = st[--sp]; val x = i % gw; val y = i / gw
        buf[cnt++] = i; sxx += x; syy += y
        if (x < mnx) mnx = x
        if (x > mxx) mxx = x
        if (y < mny) mny = y
        if (y > mxy) mxy = y
        for (k in 0..3) {
          val nx = x + (if (k == 0) 1 else if (k == 1) -1 else 0)
          val ny = y + (if (k == 2) 1 else if (k == 3) -1 else 0)
          if (nx < x0 || nx > x1 || ny < y0 || ny > y1) continue
          val ni = ny * gw + nx
          if (!felt[ni] && !seen[ni]) { seen[ni] = true; st[sp++] = ni }
        }
      }
      if (cnt < 6) continue
      val bw = mxx - mnx + 1; val bh = mxy - mny + 1
      val round = max(bw, bh) <= 1.3f * min(bw, bh) && cnt >= 0.6f * bw * bh
      blobs.add(Blob(buf.copyOf(cnt), sxx.toFloat() / cnt, syy.toFloat() / cnt, (bw + bh) / 2f, round))
    }
    // 4) حجم الكرة = وسيط البقع المستديرة
    val ds = blobs.filter { it.round && !near(it.cx, it.cy) }.map { it.d }.sorted()
    if (ds.isEmpty()) return Analysis(emptyList(), "لم أجد كرات على الطاولة")
    val d = ds[ds.size / 2]
    val area = Math.PI.toFloat() * (d / 2) * (d / 2)
    val found = ArrayList<B>()
    val m = BooleanArray(pix.size)
    val hr = ceil(d / 2).toInt()
    val rr = d * 0.45f; val ri = ceil(rr).toInt()
    val offs = ArrayList<Int>()
    for (dy in -ri..ri) for (dx in -ri..ri) if (dx * dx + dy * dy <= rr * rr) offs.add(dy * gw + dx)
    for (b in blobs) {
      val a = b.cells.size
      if (a < 0.5f * area) continue
      if (b.round && abs(b.d - d) < 0.4f * d) {
        if (!near(b.cx, b.cy)) found.add(B(b.cx, b.cy, b.cells.map { mn(pix[it]) }.average().toFloat()))
      } else if (a > 1.5f * area && a < 40 * area) {
        // كرات ملتصقة: نفصلها بأقراص بحجم الكرة
        for (c in b.cells) m[c] = true
        repeat(25) {
          var bs = -1; var bi = -1
          for (c in b.cells) if (m[c]) {
            val cx = c % gw; val cy = c / gw
            if (cx < ri || cy < ri || cx >= gw - ri || cy >= gh - ri) continue
            var sc = 0
            for (o in offs) if (m[c + o]) sc++
            if (sc > bs) { bs = sc; bi = c }
          }
          if (bi < 0 || bs < 0.7f * offs.size) return@repeat
          val bx = bi % gw; val by = bi / gw
          var ax = 0L; var ay = 0L; var k = 0; var br = 0L
          for (dy in -hr..hr) for (dx in -hr..hr) {
            val x = bx + dx; val y = by + dy
            if (x < 0 || y < 0 || x >= gw || y >= gh || dx * dx + dy * dy > (d / 2) * (d / 2)) continue
            val idx = y * gw + x
            if (m[idx]) { ax += x; ay += y; br += mn(pix[idx]); k++; m[idx] = false }
          }
          if (k > 0 && !near(ax.toFloat() / k, ay.toFloat() / k)) found.add(B(ax.toFloat() / k, ay.toFloat() / k, br.toFloat() / k))
        }
        for (c in b.cells) m[c] = false
      }
    }
    if (found.size < 2) return Analysis(emptyList(), "لم أجد كرات كافية")
    val cue = found.maxByOrNull { it.br }!!
    if (cue.br < 170) return Analysis(emptyList(), "لم أجد الكرة البيضاء")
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
    return Analysis(res, if (res.isEmpty()) "لا توجد ضربة واضحة" else "")
  }
}
