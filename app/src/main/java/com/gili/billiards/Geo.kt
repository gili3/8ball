package com.gili.billiards
import kotlin.math.*

// نتيجة تتبّع شعاع: pts = نقاط المسار (x,y متتابعة)، hit = أول كرة اصطدم بها (إن وُجدت) وموضع مركز الكرة المتحركة وقتها،
// bnc = ثلاثيات (x, y, زاوية السقوط بالدرجات عن عمود الجدار)، pocket = دخل الشعاع منطقة جيب
class RayRes(val pts: ArrayList<Float>, val hit: Ball?, val gx: Float, val gy: Float, val bnc: ArrayList<Float>, val pocket: Boolean)

object Geo {
  const val POCKET_REACH = 4.5f   // أقصى امتداد (×نصف القطر) بعد حد مراكز الكرات عند فحص دخول الجيب
  fun seg(x: Float, y: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax; val dy = by - ay; val l = dx * dx + dy * dy
    val t = if (l == 0f) 0f else (((x - ax) * dx + (y - ay) * dy) / l).coerceIn(0f, 1f)
    return hypot(x - (ax + t * dx), y - (ay + t * dy))
  }

  fun arr(l: List<Float>): FloatArray = FloatArray(l.size) { l[it] }

  // يتتبّع مركز كرة تنطلق من (sx,sy) باتجاه (dx0,dy0) داخل المستطيل [lx,hx]×[ly,hy] (حدود مراكز الكرات).
  // ينعكس عن الجدران حتى maxB مرات، ويتوقف عند أول كرة (غير skip) أو جيب.
  fun trace(sx: Float, sy: Float, dx0: Float, dy0: Float, lx: Float, hx: Float, ly: Float, hy: Float, r: Float,
            balls: List<Ball>, skip: Ball?, pk: List<Pair<Float, Float>>, maxB: Int): RayRes {
    val pts = ArrayList<Float>(); val bnc = ArrayList<Float>()
    val dl = hypot(dx0, dy0)
    if (hx <= lx || hy <= ly) return RayRes(pts, null, Float.NaN, Float.NaN, bnc, false)
    if (dl < 1e-6f) return RayRes(pts, null, Float.NaN, Float.NaN, bnc, false)
    var x = sx.coerceIn(lx, hx); var y = sy.coerceIn(ly, hy)
    var ux = dx0 / dl; var uy = dy0 / dl
    pts.add(x); pts.add(y)
    var nb = 0
    while (true) {
      // أقرب كرة على الشعاع (تماس مركزين على بعد 2r)
      var tb = Float.MAX_VALUE; var hb: Ball? = null
      for (o in balls) {
        if (o === skip) continue
        val ox = o.x - x; val oy = o.y - y
        val pr = ox * ux + oy * uy
        if (pr <= 0f) continue
        val perp2 = ox * ox + oy * oy - pr * pr
        val rr = 4f * r * r
        if (perp2 >= rr) continue
        val t = pr - sqrt(rr - perp2)
        if (t > 0.001f && t < tb) { tb = t; hb = o }
      }
      // أقرب جدار
      var twx = Float.MAX_VALUE; var twy = Float.MAX_VALUE
      if (ux > 1e-6f) twx = (hx - x) / ux else if (ux < -1e-6f) twx = (lx - x) / ux
      if (uy > 1e-6f) twy = (hy - y) / uy else if (uy < -1e-6f) twy = (ly - y) / uy
      if (twx < 0f) twx = 0f
      if (twy < 0f) twy = 0f
      val tw = min(twx, twy)
      if (tw > 1e7f) return RayRes(pts, null, Float.NaN, Float.NaN, bnc, false)
      val ballFirst = hb != null && tb <= tw
      val tEnd = if (ballFirst) tb else tw
      // الجيوب: مركز الجيب خلف حد مركز الكرة بنحو 2.6r (الأوسط) وحتى ~3.5r (زاوية بميل قطري)، لذا نمدّ المقطع POCKET_REACH×r
      // بعد الجدار ليبلغ عمق الجيب. السقف يمنع احتساب ارتداد بعيد عن فم الجيب كدخول (التسامح الجانبي 1.25r كما كان).
      val ext = if (ballFirst) 0f else POCKET_REACH * r
      val ex = x + ux * (tEnd + ext); val ey = y + uy * (tEnd + ext)
      var pi = -1; var pd = 1.25f * r
      for ((k, p) in pk.withIndex()) {
        val dd = seg(p.first, p.second, x, y, ex, ey)
        if (dd < pd) { pd = dd; pi = k }
      }
      if (pi >= 0) {
        pts.add(pk[pi].first); pts.add(pk[pi].second)
        return RayRes(pts, null, Float.NaN, Float.NaN, bnc, true)
      }
      if (ballFirst) {
        val gx = x + ux * tb; val gy = y + uy * tb
        pts.add(gx); pts.add(gy)
        return RayRes(pts, hb, gx, gy, bnc, false)
      }
      x = (x + ux * tw).coerceIn(lx, hx); y = (y + uy * tw).coerceIn(ly, hy)   // يمنع انجراف الفاصلة العائمة خارج الحدود
      pts.add(x); pts.add(y)
      if (nb >= maxB) return RayRes(pts, null, Float.NaN, Float.NaN, bnc, false)
      val hitX = twx <= twy; val hitY = twy <= twx
      val deg = if (hitX) atan2(abs(uy), abs(ux)) else atan2(abs(ux), abs(uy))
      bnc.add(x); bnc.add(y); bnc.add(Math.toDegrees(deg.toDouble()).toFloat())
      // معامل الارتداد لكل محور على حدة (المقيس من اللعبة): جدار عمودي يحكم x، وأفقي يحكم y
      if (hitX) ux = -ux * Physics.eFor(true)
      if (hitY) uy = -uy * Physics.eFor(false)
      val nl2 = hypot(ux, uy); ux /= nl2; uy /= nl2
      nb++
    }
  }
}
