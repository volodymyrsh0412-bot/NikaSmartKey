/*
 * Copyright 2026 Nika contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy of
 * the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 * WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 * License for the specific language governing permissions and limitations under
 * the License.
 */

package com.google.android.accessibility.talkback.macros

import android.content.Context
import com.google.android.accessibility.utils.NikaDiag
import com.google.android.accessibility.utils.SharedPreferencesUtils
import org.json.JSONObject

/**
 * Nika SmartKey (version 98): the standard settings (the keys, the gestures, the speech, the sounds) come ready from the
 * start. They are written once, at the first start after a new installation, before the screen reader reads its
 * settings. An update of an installed SmartKey keeps the settings of the person. Personal things (voice commands,
 * macros, history) are not in the file.
 */
object NikaSkDefaults {
  private const val ASSET = "nika_sk_defaults.json"
  private const val DONE = "nika_sk_defaults_v1"

  @JvmStatic
  fun apply(context: Context) {
    try {
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      if (prefs.getBoolean(DONE, false)) return
      val fresh =
        try {
          val pi = context.packageManager.getPackageInfo(context.packageName, 0)
          pi.firstInstallTime == pi.lastUpdateTime
        } catch (e: Exception) {
          false
        }
      if (!fresh) {
        prefs.edit().putBoolean(DONE, true).apply()
        NikaDiag.log("defaults", "an update: the settings of the person are kept")
        return
      }
      val text = context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { it.readText() }
      val main = JSONObject(text).getJSONObject("main")
      val ed = prefs.edit()
      var n = 0
      val it = main.keys()
      while (it.hasNext()) {
        val k = it.next()
        val o = main.optJSONObject(k) ?: continue
        try {
          when (o.optString("t")) {
            "bool" -> ed.putBoolean(k, o.getBoolean("v"))
            "int" -> ed.putInt(k, o.getInt("v"))
            "long" -> ed.putLong(k, o.getLong("v"))
            "float" -> ed.putFloat(k, o.getDouble("v").toFloat())
            "string" -> ed.putString(k, o.getString("v"))
            "set" -> {
              val a = o.getJSONArray("v")
              val set = HashSet<String>()
              for (i in 0 until a.length()) set.add(a.getString(i))
              ed.putStringSet(k, set)
            }
            else -> continue
          }
          n++
        } catch (e: Exception) {
          // one bad value does not stop the others
        }
      }
      ed.putBoolean(DONE, true)
      ed.commit()
      NikaDiag.log("defaults", "the standard settings are written: " + n)
    } catch (e: Throwable) {
      NikaDiag.log("defaults", "failed: " + e)
    }
  }
}
