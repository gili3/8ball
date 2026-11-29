package com.gili.billiards
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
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
  private lateinit var wm: WindowManager
  private lateinit var view: OverlayView
  private lateinit var nm: NotificationManager
  private lateinit var nb: Notification.Builder
  private var proj: MediaProjection? = null
  private var vd: VirtualDisplay? = null
  private var reader: ImageReader? = null
  private val h = Handler(Looper.getMainLooper())
  private var w = 0; private var sh = 0
  private var last: IntArray? = null; private var lgw = 0; private var lgh = 0
  private var lastFrame = 0L; private var drawn = 0L
  private var done = true; private var busy = false; private var gen = 0
  override fun onBind(i: Intent?): IBinder? = null

  private fun pi(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, AssistService::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE)

  @Suppress("DEPRECATION")
  private fun token(i: Intent): Intent? =
    if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra("d", Intent::class.java) else i.getParcelableExtra<Intent>("d")

  override fun onStartCommand(i: Intent?, f: Int, s: Int): Int {
    if (i == null || i.action == "stop") { stopSelf(); return START_NOT_STICKY }
    if (i.action == "next") { if (::view.isInitialized) { view.idx++; view.invalidate(); note() }; return START_NOT_STICKY }
    if (proj != null) return START_NOT_STICKY
    nm = getSystemService(NotificationManager::class.java)
    nm.createNotificationChannel(NotificationChannel("a", "المساعد", NotificationManager.IMPORTANCE_LOW))
    @Suppress("DEPRECATION")
    nb = Notification.Builder(this, "a").setSmallIcon(android.R.drawable.ic_menu_compass).setContentTitle("مساعد البلياردو")
      .setContentText("جارٍ التحليل...").setOnlyAlertOnce(true)
      .addAction(android.R.drawable.ic_media_next, "الضربة التالية", pi("next"))
      .addAction(android.R.drawable.ic_delete, "إيقاف", pi("stop"))
    startForeground(1, nb.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    val t = token(i)
    if (t == null) { stopSelf(); return START_NOT_STICKY }
    proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(i.getIntExtra("c", 0), t)
    proj!!.registerCallback(object : MediaProjection.Callback() {
      override fun onStop() { h.post { stopSelf() } }
    }, h)
    wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    view = OverlayView(this)
    setupDisplay()
    val lp = WindowManager.LayoutParams(-1, -1, TYPE_APPLICATION_OVERLAY,
      FLAG_NOT_TOUCHABLE or FLAG_NOT_FOCUSABLE or FLAG_LAYOUT_IN_SCREEN or FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
    lp.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    wm.addView(view, lp)
    h.postDelayed(::tick, 800)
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
    reader?.close()
    reader = ImageReader.newInstance(w, sh, PixelFormat.RGBA_8888, 2)
    if (vd == null) vd = proj!!.createVirtualDisplay("v", w, sh, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, null)
    else { vd!!.resize(w, sh, dpi); vd!!.surface = reader!!.surface }
    last = null; done = true; gen++
    view.shots = emptyList(); view.invalidate()
  }

  private fun note() {
    val s = view.shots
    val t = if (s.isEmpty()) "جارٍ التحليل..." else {
      val k = view.idx % s.size; val x = s[k]
      "ضربة ${k + 1}/${s.size} | قطع ${x.cut.toInt()}° | قوة ${x.power}%" + (if (x.bx.isNaN()) "" else " | ارتداد")
    }
    nm.notify(1, nb.setContentText(t).build())
  }

  // الرسم يختفي فقط عند تغير شاشة اللعبة، ويظهر بعد ما تهدأ الكرات
  private fun tick() {
    try {
      val (nw, nh) = size()
      if (nw != w || nh != sh) setupDisplay()
      val now = SystemClock.uptimeMillis()
      val img = reader?.acquireLatestImage()
      if (img != null) {
        try {
          if (now - drawn > 900) { // تجاهل الإطارات الناتجة عن رسمنا نحن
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
            last = arr; lgw = gw; lgh = gh; lastFrame = now; done = false; gen++
            if (view.shots.isNotEmpty()) { view.shots = emptyList(); view.invalidate(); note() }
          }
        } finally { img.close() }
      } else if (!done && !busy && last != null && now - lastFrame > 500) {
        done = true; busy = true
        val a = last!!; val g = gen; val gw = lgw; val gh = lgh
        Thread {
          val r: List<Shot> = try { Analyzer.analyze(a, gw, gh) } catch (e: Throwable) { emptyList() }
          h.post {
            busy = false
            if (g == gen) { view.shots = r; view.idx = 0; view.invalidate(); drawn = SystemClock.uptimeMillis(); note() }
            else done = false
          }
        }.start()
      }
    } catch (e: Throwable) { busy = false }
    h.postDelayed(::tick, 300)
  }

  override fun onDestroy() {
    h.removeCallbacksAndMessages(null)
    if (::view.isInitialized) runCatching { wm.removeView(view) }
    vd?.release(); reader?.close(); proj?.stop()
    super.onDestroy()
  }
}
