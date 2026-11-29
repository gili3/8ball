package com.gili.billiards
import android.content.Context
import kotlin.math.abs

// إعدادات محفوظة بين التشغيلات
class Prefs(c: Context) {
  private val sp = c.getSharedPreferences("p", Context.MODE_PRIVATE)
  // مكان الزر العائم (-1 = لم يُحفظ بعد)
  var bx: Int
    get() = sp.getInt("bx", -1)
    set(v) { sp.edit().putInt("bx", v).apply() }
  var by: Int
    get() = sp.getInt("by", -1)
    set(v) { sp.edit().putInt("by", v).apply() }
  // مجموعتك (يدوي): 0 الكل، 1 مصمتة، 2 مخططة، 3 السوداء فقط
  var group: Int
    get() = sp.getInt("group", 0).coerceIn(0, 3)
    set(v) { sp.edit().putInt("group", v).apply() }
  var calibStr: String?
    get() = sp.getString("calib", null)
    set(v) { sp.edit().putString("calib", v).apply() }
  // المعايرة صالحة فقط إن طابقت أبعاد الشاشة الحالية
  fun calib(w: Int, h: Int): Calib? {
    val c = Calib.decode(calibStr) ?: return null
    return if (abs(c.w - w) <= 2 && abs(c.h - h) <= 2) c else null
  }
}
