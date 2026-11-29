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
      bubble = Bubble(this, wm, { size() }, { togglePause() }, { next() }, { stopSelf() }, { }, prefs, { applySettings(); view.invalidate(); val (t, c) = describe(); status(t, c) })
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
    last = null; gen++; prevPts = null; shownPts = null
    view.shots = emptyList(); view.invalidate()
  }

  private fun status(t: String, color: Int) {
    msg = t
    if (::bubble.isInitialized) bubble.setStatus(t, color)
    if (::nm.isInitialized) nm.notify(1, nb.setContentText(t).build())
  }

  private fun applySettings() {
    view.single = prefs.single; view.thick = prefs.thick
    if (prefs.single) view.idx = 0
  }

  private fun describe(): Pair<String, Int> {
    val s = view.shots
    if (s.isEmpty()) return msg to Bubble.AMBER
    val k = if (prefs.single) 0 else view.idx % s.size; val x = s[k]
    val head = if (prefs.single) "أفضل ضربة" else "ضربة ${k + 1}/${s.size}"
    return ("$head | قطع ${x.cut.toInt()}° | قوة ${x.power}%" + (if (x.bx.isNaN()) "" else " | ارتداد")) to Bubble.GREEN
  }

  // اهتزاز قصير عند ظهور ضربة، فلا تحتاج أن تراقب الزر
  @Suppress("DEPRECATION")
  private fun buzz() {
    if (!prefs.haptic) return
    runCatching {
      val v = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java).defaultVibrator
              else getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
      if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE)) else v.vibrate(70)
    }
  }

  private fun next() {
    if (view.shots.isEmpty() || prefs.single) return
    view.idx++; view.invalidate()
    val (t, c) = describe(); status(t, c)
  }

  private fun clearShots() { view.shots = emptyList(); view.idx = 0; view.invalidate(); shownPts = null; misses = 0 }

  private fun togglePause() {
    paused = !paused
    bubble.setPaused(paused)
    if (paused) {
      clearShots(); prevPts = null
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
          last = arr; lgw = gw; lgh = gh
        } finally { img.close() }
      }
      if (!paused && !busy && last != null && now - lastAnalysis > (if (shownPts != null) 400 else 700)) {
        lastAnalysis = now; busy = true
        val a = last!!; val g = gen; val gw = lgw; val gh = lgh
        val r0 = bubble.screenRect(); val S = Analyzer.S
        val ex = Rect(r0.left / S - 1, r0.top / S - 1, r0.right / S + 2, r0.bottom / S + 2)
        Thread {
          val r: Analysis = try { Analyzer.analyze(a, gw, gh, ex) } catch (e: Throwable) { Analysis(emptyList(), "تعذّر التحليل") }
          h.post { onResult(r, g) }
        }.start()
      }
    } catch (e: Throwable) { busy = false }
    h.postDelayed(::tick, 300)
  }

  private fun onResult(r: Analysis, g: Int) {
    busy = false
    if (paused || g != gen || !running) return
    // الضربات معروضة: نُبقيها مقفولة حتى تتحرك الكرات التي قُفلت عليها فعلاً.
    // أثناء التصويب تتغير الصورة (عصا، خط، كرة شبحية) لكن الكرات الأصلية لا تتحرك.
    val base = shownPts
    if (base != null && view.shots.isNotEmpty()) {
      val failed = r.pts.isEmpty()
      val gone = if (failed) 0 else missing(base, r.pts, (if (r.r > 0f) r.r else lockR) * 0.8f)
      if (!failed && gone == 0) { misses = 0; return }
      misses++
      // ضربة حقيقية: 3 كرات اختفت دفعة واحدة، أو كرة مفقودة في تحليلين متتاليين، أو فشل التحليل 4 مرات متتالية
      if ((!failed && (gone >= 3 || misses >= 2)) || misses >= 4) { clearShots(); prevPts = null; status("جارٍ التحليل...", Bubble.AMBER) }
      return
    }
    if (r.pts.isEmpty()) { clearShots(); prevPts = null; status(r.msg, Bubble.AMBER); return }
    val tol = r.r * 0.6f
    val stable = prevPts?.let { same(it, r.pts, tol) } ?: false
    prevPts = r.pts
    if (!stable) {
      if (view.shots.isNotEmpty()) clearShots()
      status("جارٍ التحليل...", Bubble.AMBER)
    } else if (shownPts?.let { same(it, r.pts, tol) } != true) {
      view.shots = r.shots; view.idx = 0; shownPts = r.pts; lockR = r.r; misses = 0; view.invalidate()
      if (r.shots.isEmpty()) status(r.msg, Bubble.AMBER) else { buzz(); val (t, c) = describe(); status(t, c) }
    }
  }

  override fun onDestroy() {
    running = false
    h.removeCallbacksAndMessages(null)
    if (::bubble.isInitialized) bubble.hide()
    if (::view.isInitialized) runCatching { wm.removeView(view) }
    vd?.release(); reader?.close(); proj?.stop()
    super.onDestroy()
  }
}
