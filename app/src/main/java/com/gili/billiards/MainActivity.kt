package com.gili.billiards
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*

class MainActivity : Activity() {
  private val gamePkg = "com.miniclip.eightballpool"
  private lateinit var info: TextView
  private lateinit var main: Button
  private lateinit var game: Button

  private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

  private fun styled(b: Button, bg: Int, fg: Int) = b.apply {
    setTextColor(fg); textSize = 17f; isAllCaps = false
    background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(bg) }
    layoutParams = LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(12) }
  }

  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    val logo = ImageView(this).apply {
      setImageResource(R.drawable.logo)
      layoutParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply { bottomMargin = dp(16) }
    }
    info = TextView(this).apply {
      textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
      setPadding(0, dp(4), 0, dp(12))
    }
    main = styled(Button(this), 0xFFF2B632.toInt(), 0xFF0B3D2A.toInt())
    game = styled(Button(this).apply { text = "فتح لعبة 8 Ball Pool" }, 0x33FFFFFF, Color.WHITE)
    game.setOnClickListener {
      val i = packageManager.getLaunchIntentForPackage(gamePkg)
      if (i != null) startActivity(i)
    }
    val col = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
      setPadding(dp(28), dp(28), dp(28), dp(28))
      addView(logo); addView(info); addView(main); addView(game)
    }
    setContentView(ScrollView(this).apply {
      setBackgroundColor(0xFF0B3D2A.toInt()); fitsSystemWindows = true; isFillViewport = true
      addView(col, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
    })
  }

  override fun onResume() {
    super.onResume()
    game.visibility = if (packageManager.getLaunchIntentForPackage(gamePkg) != null) View.VISIBLE else View.GONE
    when {
      AssistService.running -> {
        info.text = "المساعد يعمل ✅\nافتح اللعبة وستجد الزر العائم فوقها"
        main.text = "إيقاف المساعد"
        main.setOnClickListener { stopService(Intent(this, AssistService::class.java)); onResume() }
      }
      !Settings.canDrawOverlays(this) -> {
        info.text = "الخطوة 1: فعّل إذن «الظهور فوق التطبيقات الأخرى» ثم ارجع هنا"
        main.text = "منح إذن الظهور فوق التطبيقات"
        main.setOnClickListener {
          startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
      }
      else -> {
        info.text = "اضغط ابدأ ووافق على مشاركة الشاشة (اختر «الشاشة بالكامل»)، وستُفتح اللعبة تلقائياً"
        main.text = "ابدأ المساعد وافتح اللعبة"
        main.setOnClickListener {
          startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 7)
        }
      }
    }
  }

  @Suppress("OVERRIDE_DEPRECATION")
  override fun onActivityResult(r: Int, c: Int, d: Intent?) {
    if (r != 7) return
    if (c == RESULT_OK && d != null) {
      startForegroundService(Intent(this, AssistService::class.java).putExtra("c", c).putExtra("d", d))
      // نفتح اللعبة مباشرة بعد الموافقة (أندرويد يطلب موافقة مشاركة الشاشة في كل تشغيل)
      val g = packageManager.getLaunchIntentForPackage(gamePkg)
      if (g != null) { Toast.makeText(this, "ظهر الزر العائم — جارٍ فتح اللعبة", Toast.LENGTH_SHORT).show(); startActivity(g) }
      else { Toast.makeText(this, "ظهر الزر العائم — افتح اللعبة", Toast.LENGTH_LONG).show(); moveTaskToBack(true) }
    } else Toast.makeText(this, "لازم توافق على مشاركة الشاشة ليعمل المساعد", Toast.LENGTH_LONG).show()
  }
}
