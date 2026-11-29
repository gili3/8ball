package com.gili.billiards
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.DisplayMetrics
import android.view.*
import android.widget.Toast
import android.view.WindowManager.LayoutParams.*

class AssistService : Service() {
  companion object { @Volatile var running = false }

  private lateinit var wm: WindowManager
  private lateinit var view: OverlayView
  private lateinit var bubble: Bubble
  private lateinit var nm: NotificationManager
  private lateinit var nb: Notification.Builder
  private var proj: MediaProjection? = null
  private var vd: VirtualDisplay? = null
  private var reader: ImageReader? = null
  private val h = Handler(Looper.getMainLooper())
  private var w = 0; private var sh = 0
  private var last: IntArray? = null; private var lgw = 0; private var lgh = 0
  private var busy = false; private var gen = 0
  private var paused = false
  private var lastAnalysis = 0L
  private var prevPts: FloatArray? = null
  private var shownPts: FloatArray? = null
  private var msg = "جارٍ التحليل..."
  private val prefs by lazy { Prefs(this) }
  private var misses = 0      // عدد التحليلات المتتالية التي فُقدت فيها كرة من الكرات المقفولة
  private var lockR = 0f      // نصف قطر الكرة وقت قفل الضربات
  // نسختان من الإطار بالدقة الكاملة (واحدة يقرؤها التحليل والأخرى يكتبها المؤقت)
  private val raws = arrayOfNulls<ByteArray>(2)
  private var rawCur = -1; private var rawInUse = -1
  private var rawRs = 0; private var rawPs = 4; private var rawW = 0; private var rawH = 0
  private var calibrating = false
  private var calibView: CalibView? = null
  private var lastGroup = -1
  private val overrides = ArrayList<Ov>()   // تصحيحات يدوية لأنواع الكرات (تُمسح عند أي ضربة حقيقية)
  private var fixing = false
  private var fixView: FixView? = null
  private var lastRes: Analysis? = null
  private var showTable = true               // نُظهر الطاولة المكتشفة لثوانٍ بعد كل معايرة
  private var note = ""                     // ملاحظة تُضاف للحالة (كرات غير مصنّفة)
  override fun onBind(i: Intent?): IBinder? = null

  private fun pi(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, AssistService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

  @Suppress("DEPRECATION")
  private fun token(i: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("d", Intent::class.java) else i.getParcelableExtra<Intent>("d")

  override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
    if (i == null || i.action == "stop") { stopSelf(); return START_NOT_STICKY }
    if (i.action == "next") { if (running) next(); return START_NOT_STICKY }
    if (i.action == "toggle") { if (running) togglePause(); return START_NOT_STICKY }
    if (proj != null) return START_NOT_STICKY
    nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("a", "المساعد", NotificationManager.IMPORTANCE_LOW))
    @Suppress("DEPRECATION")
    nb = Notification.Builder(this, "a").setSmallIcon(R.drawable.ic_stat).setContentTitle("مساعد بلياردو")
      .setContentText(msg).setOnlyAlertOnce(true)
      .addAction(android.R.drawable.ic_media_next, "الضربة التالية", pi("next"))
      .addAction(android.R.drawable.ic_delete, "إيقاف", pi("stop"))
    if (Build.VERSION.SDK_INT >= 29) startForeground(1, nb.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    else startForeground(1, nb.build())
    val t = token(i)
    if (t == null) { stopSelf(); return START_NOT_STICKY }
    try {
      proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("c", 0), t)
      proj!!.registerCallback(object : MediaProjection.Callback() {
        override fun onStop() { h.post { stopSelf() } }
      }, h)
      wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
      view = OverlayView(this)
      applySettings()
      val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
        FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
      lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      wm.addView(view, lp)
      bubble = Bubble(this, wm, { size() }, { togglePause() }, { next() }, { stopSelf() }, { }, prefs, { applySettings(); view.invalidate(); val (t, c) = describe(); status(t, c) }, { toggleCalib() }, { startFix() })
      bubble.show()
      setupDisplay()
      running = true
      status(msg, Bubble.AMBER)
      h.postDelayed(::tick, 800)
    } catch (e: Throwable) {
      stopSelf()
    }
    return START_NOT_STICKY
  }

  @Suppress("DEPRECATION")
  private fun size(): Pair<Int, Int> {
    if (Build.VERSION.SDK_INT >= 30) { val b = wm.maximumWindowMetrics.bounds; return b.width() to b.height() }
    val dm = DisplayMetrics(); wm.defaultDisplay.getRealMetrics(dm); return dm.widthPixels to dm.heightPixels
  }

  // يتكيف مع تدوير الشاشة (اللعبة غالباً أفقية)
  private fun setupDisplay() {
    val (nw, nh) = size(); w = nw; sh = nh
    val dpi = resources.displayMetrics.densityDpi
    val old = reader
    val nr = ImageReader.newInstance(w, sh, PixelFormat.RGBA_8888, 2)
    reader = nr
    if (vd == null) vd = proj!!.createVirtualDisplay("v", w, sh, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, nr.surface, null, null)
    else { vd!!.resize(w, sh, dpi); vd!!.surface = nr.surface }
    old?.close()
    last = null; rawCur = -1; gen++; prevPts = null; shownPts = null
    view.shots = emptyList(); view.aimRes = null; view.invalidate()
    overrides.clear(); lastRes = null; showTable = true
  }

  private fun status(t: String, color: Int) {
    msg = t
    if (::bubble.isInitialized) bubble.setStatus(t, color)
    if (::nm.isInitialized) nm.notify(1, nb.setContentText(t).build())
  }

  private fun applySettings() {
    if (prefs.group != lastGroup) {   // تغيير المجموعة يلغي الضربات الحالية ويعيد التحليل
      if (lastGroup != -1) { clearShots(); prevPts = null; lastAnalysis = 0L; view.aimText = "" }
      lastGroup = prefs.group
    }
  }

  private fun describe(): Pair<String, Int> {
    val s = view.shots
    if (s.isEmpty()) return msg to Bubble.AMBER
    val k = view.idx % s.size; val x = s[k]
    val head = "ضربة ${k + 1}/${s.size}"
    return ("$head | قطع ${x.cut.toInt()}° | قوة ${x.power}%" + (if (x.bx.isNaN()) "" else " | ارتداد") + (if (x.scratch) " | ⚠ البيضاء" else "") + note) to Bubble.GREEN
  }

  private fun next() {
    if (view.shots.isEmpty()) return
    view.idx++; view.invalidate()
    val (t, c) = describe(); status(t, c)
  }

  private fun clearShots() { view.shots = emptyList(); view.idx = 0; view.aimText = ""; view.aimRes = null; view.invalidate(); shownPts = null; misses = 0; note = "" }

  private fun togglePause() {
    paused = !paused
    bubble.setPaused(paused)
    if (paused) {
      clearShots(); prevPts = null; last = null; rawCur = -1
      status("متوقف مؤقتاً", Bubble.GRAY)
    } else {
      lastAnalysis = 0L; prevPts = null; shownPts = null
      status("جارٍ التحليل...", Bubble.AMBER)
    }
  }

  // نفس الكرات تقريباً في نفس الأماكن؟ (يعني الكرات مستقرة)
  private fun same(a: FloatArray, b: FloatArray, tol: Float): Boolean {
    if (a.size != b.size) return false
    for (i in 0 until a.size / 2) {
      var ok = false
      for (j in 0 until b.size / 2) if (Math.hypot((a[2 * i] - b[2 * j]).toDouble(), (a[2 * i + 1] - b[2 * j + 1]).toDouble()) <= tol) { ok = true; break }
      if (!ok) return false
    }
    return true
  }

  // كم كرة من base لم تعد موجودة في now؟ الكرات الجديدة في now
  // (الكرة الشبحية، رأس العصا، خط التصويب) لا تُحسب، فتحريك العصا لا يمسح الضربات
  private fun missing(base: FloatArray, now: FloatArray, tol: Float): Int {
    var m = 0
    for (i in 0 until base.size / 2) {
      var ok = false
      for (j in 0 until now.size / 2) if (Math.hypot((base[2 * i] - now[2 * j]).toDouble(), (base[2 * i + 1] - now[2 * j + 1]).toDouble()) <= tol) { ok = true; break }
      if (!ok) m++
    }
    return m
  }

  // اللعبة ترسم باستمرار (مؤقت اللاعب مثلاً) فلا ننتظر «سكون الشاشة»:
  // نحلل آخر إطار كل ~0.7 ثانية، ونعرض الضربات فقط حين تستقر الكرات في مكانها
  private fun tick() {
    try {
      val (nw, nh) = size()
      if (nw != w || nh != sh) setupDisplay()
      val now = SystemClock.uptimeMillis()
      val img = reader?.acquireLatestImage()
      if (img != null) {
        try {
          if (!paused && !calibrating && !fixing) {
            val p = img.planes[0]; val buf = p.buffer; val rs = p.rowStride; val ps = p.pixelStride
            val S = Analyzer.S; val gw = w / S; val gh = sh / S
            val arr = IntArray(gw * gh)
            for (y in 0 until gh) {
              val ro = y * S * rs
              for (x in 0 until gw) {
                val o = ro + x * S * ps
                arr[y * gw + x] = Color.rgb(buf.get(o).toInt() and 255, buf.get(o + 1).toInt() and 255, buf.get(o + 2).toInt() and 255)
              }
            }
            // نسخة بالدقة الكاملة لتحسين المراكز وتصنيف الكرات وقراءة خط التصويب
            val need = rs * sh
            val t = if (rawInUse == 0) 1 else 0
            var a = raws[t]
            if (a == null || a.size != need) { a = ByteArray(need); raws[t] = a }
            buf.position(0); buf.get(a, 0, minOf(buf.remaining(), need))
            rawCur = t; rawRs = rs; rawPs = ps; rawW = w; rawH = sh
            last = arr; lgw = gw; lgh = gh
          }
        } finally { img.close() }
      }
      if (!paused && !calibrating && !fixing && !busy && last != null && rawCur >= 0 && now - lastAnalysis > (if (shownPts != null) 400 else 700)) {
        lastAnalysis = now; busy = true
        val a = last!!; val g = gen; val gw = lgw; val gh = lgh
        val r0 = bubble.screenRect(); val S = Analyzer.S
        val ex = Rect(r0.left / S - 1, r0.top / S - 1, r0.right / S + 2, r0.bottom / S + 2)
        val fi = rawCur; rawInUse = fi
        val fr = Full(raws[fi]!!, rawRs, rawPs, rawW, rawH, fi)
        val cal = prefs.calib(w, sh); val grp = prefs.group; val ovs = ArrayList(overrides)
        val hint = view.shots.firstOrNull()?.let { it.cx to it.cy }
        Thread {
          val r: Analysis = try { Analyzer.analyze(a, gw, gh, ex, cal, grp, fr, hint, ovs) } catch (e: Throwable) { Analysis(emptyList(), "تعذّر التحليل") }
          h.post { rawInUse = -1; onResult(r, g) }
        }.start()
      }
    } catch (e: Throwable) { busy = false }
    h.postDelayed(::tick, 300)
  }

  private fun onResult(r: Analysis, g: Int) {
    busy = false
    if (paused || g != gen || !running || calibrating || fixing) return
    if (r.balls.isNotEmpty()) lastRes = r
    val cu = r.calUsed
    if (showTable && cu != null) {
      showTable = false
      view.table = cu; view.tableUntil = SystemClock.uptimeMillis() + 3500; view.invalidate()
      h.postDelayed({ view.invalidate() }, 3600)
    }
    updateAim(r)
    // الضربات معروضة: نُبقيها مقفولة حتى تتحرك الكرات التي قُفلت عليها فعلاً.
    // أثناء التصويب تتغير الصورة (عصا، خط، كرة شبحية) لكن الكرات الأصلية لا تتحرك.
    val base = shownPts
    if (base != null && view.shots.isNotEmpty()) {
      val failed = r.pts.isEmpty()
      val gone = if (failed) 0 else missing(base, r.pts, (if (r.r > 0f) r.r else lockR) * 0.8f)
      if (!failed && gone == 0) { misses = 0; return }
      misses++
      // ضربة حقيقية: 3 كرات اختفت دفعة واحدة، أو كرة مفقودة في تحليلين متتاليين، أو فشل التحليل 4 مرات متتالية
      if ((!failed && (gone >= 3 || misses >= 2)) || misses >= 4) { clearShots(); overrides.clear(); prevPts = null; status("جارٍ التحليل...", Bubble.AMBER) }
      return
    }
    if (r.pts.isEmpty()) { clearShots(); prevPts = null; status(r.msg, Bubble.AMBER); return }
    val tol = r.r * 0.4f
    val stable = prevPts?.let { same(it, r.pts, tol) } ?: false
    prevPts = r.pts
    if (!stable) {
      if (view.shots.isNotEmpty()) clearShots()
      status("جارٍ التحليل...", Bubble.AMBER)
    } else if (shownPts?.let { same(it, r.pts, tol) } != true) {
      view.shots = r.shots; view.idx = 0; shownPts = r.pts; lockR = r.r; misses = 0; view.invalidate()
      note = if (r.unknown > 0) " | ⚠ ${r.unknown} كرة غير مصنّفة (🛠)" else ""
      if (r.shots.isEmpty()) status(r.msg, Bubble.AMBER) else { val (t, c) = describe(); status(t, c) }
    }
  }

  // ===== تصحيح التصويب: الفرق بين زاوية خط اللعبة والضربة المقترحة =====
  private fun updateAim(r: Analysis) {
    val s = view.shots
    view.aimRes = r.aimRes
    var txt = ""; var col = Bubble.GREEN
    if (s.isNotEmpty() && !r.aim.isNaN()) {
      val x = s[view.idx % s.size]
      val want = Math.atan2((x.gy - x.cy).toDouble(), (x.gx - x.cx).toDouble())
      var dd = Math.toDegrees(r.aim.toDouble() - want)
      while (dd > 180) dd -= 360
      while (dd < -180) dd += 360
      val a = Math.abs(dd)
      if (a < 0.35) txt = "✅ التصويب ممتاز"
      else if (a <= 25) {
        // الشاشة y للأسفل: فرق موجب = خطك مع عقارب الساعة عن المطلوب، فأدره عكسها
        txt = String.format(java.util.Locale.US, "%s %.1f°", if (dd > 0) "أدر عكس عقارب الساعة" else "أدر مع عقارب الساعة", a)
        col = if (a < 1.5) Bubble.GREEN else Bubble.AMBER
      }
    }
    view.aimText = txt; view.aimCol = col; view.invalidate()
  }

  // ===== المعايرة =====
  // تلقائية افتراضياً؛ 🎯 يبدأ معايرة يدوية، وضغطه ثانية (والمعايرة اليدوية فعّالة) يعيد التلقائية
  private fun toggleCalib() {
    if (prefs.calibStr != null) {
      prefs.calibStr = null
      Toast.makeText(this, "عادت المعايرة التلقائية", Toast.LENGTH_SHORT).show()
      showTable = true; clearShots(); prevPts = null; lastAnalysis = 0L
      bubble.update()
    } else startCalibration()
  }

  private fun startCalibration() {
    if (calibView != null || fixView != null || !::wm.isInitialized) return
    bubble.collapsePanel()
    clearShots(); prevPts = null; view.aimText = ""
    calibrating = true
    val cv = CalibView(this, { p -> finishCalibration(p) }, { endCalibration() })
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(cv, lp); calibView = cv
  }

  private fun endCalibration() {
    calibView?.let { runCatching { wm.removeView(it) } }
    calibView = null; calibrating = false
    lastAnalysis = 0L; prevPts = null; shownPts = null
    status("جارٍ التحليل...", Bubble.AMBER)
  }

  private fun finishCalibration(p: FloatArray) {
    // 0..11 إحداثيات الجيوب الستة، ثم y العليا، y السفلى، x اليسرى، x اليمنى
    val t = p[13]; val b = p[15]; val l = p[16]; val r = p[18]
    if (t >= b || l >= r) { Toast.makeText(this, "لمسات الحواف غير منطقية، أعد المعايرة", Toast.LENGTH_LONG).show(); endCalibration(); return }
    prefs.calibStr = Calib(w, sh, p.copyOfRange(0, 12), l, t, r, b).encode()
    Toast.makeText(this, "تمت المعايرة اليدوية ✅ (اضغط 🎯 للعودة للتلقائية)", Toast.LENGTH_LONG).show()
    showTable = true
    endCalibration()
    bubble.update()
    bubble.setStatus(msg, Bubble.AMBER)
    applySettings(); view.invalidate()
  }

  // ===== التصحيح اليدوي لأنواع الكرات =====
  private fun startFix() {
    if (fixView != null || calibView != null || !::wm.isInitialized) return
    val rs = lastRes
    if (rs == null || rs.balls.isEmpty()) { Toast.makeText(this, "لا توجد كرات محلَّلة بعد — انتظر ثانية", Toast.LENGTH_SHORT).show(); return }
    bubble.collapsePanel()
    fixing = true
    val fv = FixView(this, rs.balls, rs.r, { o -> finishFix(o, rs.r) }, { endFix() })
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(fv, lp); fixView = fv
  }

  private fun endFix() {
    fixView?.let { runCatching { wm.removeView(it) } }
    fixView = null; fixing = false
    lastAnalysis = 0L
  }

  private fun finishFix(n: List<Ov>, r: Float) {
    for (o in n) overrides.removeAll { Math.hypot((it.x - o.x).toDouble(), (it.y - o.y).toDouble()) < 0.9 * r }
    overrides.addAll(n)
    endFix()
    clearShots(); prevPts = null; shownPts = null; lastRes = null
    status("جارٍ التحليل...", Bubble.AMBER)
  }

  override fun onDestroy() {
    running = false
    h.removeCallbacksAndMessages(null)
    calibView?.let { runCatching { wm.removeView(it) } }
    fixView?.let { runCatching { wm.removeView(it) } }
    if (::bubble.isInitialized) bubble.hide()
    if (::view.isInitialized) runCatching { wm.removeView(view) }
    vd?.release(); reader?.close(); proj?.stop()
    super.onDestroy()
  }
}
