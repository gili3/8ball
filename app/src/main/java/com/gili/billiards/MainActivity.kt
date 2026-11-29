package com.gili.billiards
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*

class MainActivity : Activity() {
  override fun onCreate(b: Bundle?) {
    super.onCreate(b)
    requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
    val t = TextView(this).apply { text = "اضغط ابدأ ثم افتح لعبة البلياردو"; textSize = 18f; gravity = Gravity.CENTER }
    val btn = Button(this).apply { text = "ابدأ المساعد"; setOnClickListener { start() } }
    setContentView(LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(48, 48, 48, 48); addView(t); addView(btn)
    })
  }
  private fun start() {
    if (!Settings.canDrawOverlays(this)) {
      startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))); return
    }
    startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 7)
  }
  @Suppress("OVERRIDE_DEPRECATION")
  override fun onActivityResult(r: Int, c: Int, d: Intent?) {
    if (r == 7 && c == RESULT_OK && d != null) {
      startForegroundService(Intent(this, AssistService::class.java).putExtra("c", c).putExtra("d", d))
      moveTaskToBack(true)
    }
  }
}
