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

package com.google.android.accessibility.utils

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * Nika SmartKey (version 99): the guard of the speech engine. On a weak phone Android may close the process of the
 * speech engine to free the memory (for example, on the heavy page of the sign-in to Google). Then the screen reader
 * goes on giving the text, but nobody speaks it, and it stays silent until a restart. The guard sees that a text was
 * given and no speech has started for 3.5 seconds, and connects to the engine again. It acts only after it has seen at
 * least one speech on this phone (so it never acts on a phone where it cannot see the speech), and not more often than
 * once in 20 seconds. Once a minute the diary also gets how much memory the phone has free and how much Nika takes.
 */
object NikaTtsWatch {
  private const val WAIT_MS = 3500L
  private const val GAP_MS = 20000L
  private const val MEM_MS = 60000L

  private val main = Handler(Looper.getMainLooper())
  private var app: Context? = null
  private var controller: Any? = null
  @Volatile private var lastPlay = 0L
  @Volatile private var pending = 0L
  @Volatile private var seenPlay = false
  private var lastFix = 0L
  private var fixes = 0
  private val check = Runnable { check() }
  private val mem = Runnable { memory() }

  @JvmStatic
  fun onSpeak(context: Context, speechController: Any, text: CharSequence?) {
    try {
      if (app == null) start(context)
      controller = speechController
      if (!seenPlay || text.isNullOrBlank() || NikaSilence.isOn()) return
      val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
      if (am != null && (am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION)) return
      val now = SystemClock.uptimeMillis()
      if (pending == 0L || pending < lastPlay) {
        pending = now
        main.removeCallbacks(check)
        main.postDelayed(check, WAIT_MS)
      }
    } catch (e: Throwable) {
      // the guard never stops the speech
    }
  }

  private fun start(context: Context) {
    val c = context.applicationContext ?: context
    app = c
    try {
      val am = c.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
      am.registerAudioPlaybackCallback(
        object : AudioManager.AudioPlaybackCallback() {
          override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
            for (cfg in configs) {
              if (isSpeech(cfg.audioAttributes)) {
                lastPlay = SystemClock.uptimeMillis()
                if (!seenPlay) NikaDiag.log("tts", "the guard of the speech engine sees the speech")
                seenPlay = true
                break
              }
            }
          }
        },
        main,
      )
    } catch (e: Throwable) {
      NikaDiag.log("tts", "the guard cannot watch the sound: " + e)
    }
    main.postDelayed(mem, 5000L)
  }

  private fun isSpeech(a: AudioAttributes?): Boolean {
    if (a == null) return false
    // Only the speech: the sounds of Nika (earcons) also go to the accessibility stream, but they are not speech.
    return a.contentType == AudioAttributes.CONTENT_TYPE_SPEECH
  }

  private fun check() {
    val p = pending
    if (p == 0L || lastPlay >= p) return
    val now = SystemClock.uptimeMillis()
    if (now - lastFix < GAP_MS) return
    lastFix = now
    pending = 0L
    fixes++
    NikaDiag.log("tts", "silence: a text was given " + (now - p) + " ms ago and no speech started; connecting to the engine again (" + fixes + ")")
    memory()
    reconnect()
  }

  /** Connects to the speech engine again through FailoverTextToSpeech (kept by name in proguard-rules.pro). */
  private fun reconnect() {
    val c = app ?: return
    val sc = controller ?: return
    try {
      var fo: Any? = null
      var k: Class<*>? = sc.javaClass
      while (k != null && fo == null) {
        for (f in k.declaredFields) {
          if (f.type.simpleName == "FailoverTextToSpeech") {
            f.isAccessible = true
            fo = f.get(sc)
            break
          }
        }
        k = k.superclass
      }
      if (fo == null) {
        NikaDiag.log("tts", "the engine wrapper is not found")
        return
      }
      val engines = HashSet<String>()
      try {
        for (r in c.packageManager.queryIntentServices(Intent("android.intent.action.TTS_SERVICE"), 0)) {
          engines.add(r.serviceInfo.packageName)
        }
      } catch (e: Throwable) {
        // skip
      }
      var engine: String? = null
      for (f in fo.javaClass.declaredFields) {
        if (f.type != String::class.java) continue
        f.isAccessible = true
        val v = f.get(fo) as? String ?: continue
        if (engines.contains(v)) {
          engine = v
          if (f.name.contains("ngine")) break
        }
      }
      if (engine == null) engine = Settings.Secure.getString(c.contentResolver, "tts_default_synth")
      if (engine.isNullOrEmpty()) {
        NikaDiag.log("tts", "the engine is not known")
        return
      }
      val ms = fo.javaClass.declaredMethods
      val two =
        ms.firstOrNull {
          it.name == "setTtsEngine" && it.parameterTypes.size == 2 && it.parameterTypes[0] == String::class.java &&
            it.parameterTypes[1] == java.lang.Boolean.TYPE
        }
      if (two != null) {
        two.isAccessible = true
        two.invoke(fo, engine, true)
        NikaDiag.log("tts", "connected again to " + engine)
        return
      }
      val one = ms.firstOrNull { it.name.contains("TtsEngine", true) && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java }
      if (one != null) {
        one.isAccessible = true
        one.invoke(fo, engine)
        NikaDiag.log("tts", "connected again to " + engine + " (" + one.name + ")")
        return
      }
      NikaDiag.log("tts", "no way to connect again: " + ms.joinToString { it.name })
    } catch (e: Throwable) {
      NikaDiag.log("tts", "connecting again failed: " + e)
    }
  }

  private fun memory() {
    main.removeCallbacks(mem)
    val c = app ?: return
    try {
      val am = c.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
      if (am != null) {
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val pss = Debug.getPss() / 1024
        NikaDiag.log(
          "memory",
          "free " + mi.availMem / 1048576 + " of " + mi.totalMem / 1048576 + " MB" + (if (mi.lowMemory) ", LOW" else "") +
            "; Nika takes " + pss + " MB; light mode " + (if (NikaLight.isOn(c)) "on" else "off"),
        )
      }
    } catch (e: Throwable) {
      // skip
    }
    main.postDelayed(mem, MEM_MS)
  }
}

/** Nika SmartKey (version 99): the light mode for weak phones (by itself when the phone has up to 3 GB of memory). */
object NikaLight {
  const val PREF = "nika_light"
  private var auto: Boolean? = null

  @JvmStatic
  fun isOn(context: Context): Boolean {
    val v =
      try {
        SharedPreferencesUtils.getSharedPreferences(context).getString(PREF, "auto") ?: "auto"
      } catch (e: Throwable) {
        "auto"
      }
    if (v == "on") return true
    if (v == "off") return false
    var a = auto
    if (a == null) {
      a =
        try {
          val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
          val mi = ActivityManager.MemoryInfo()
          am.getMemoryInfo(mi)
          mi.totalMem in 1..(3300L * 1048576)
        } catch (e: Throwable) {
          false
        }
      auto = a
    }
    return a
  }

  /** What the light mode turns off in the settings: the speech of the keyboard keys prepared in advance. */
  @JvmStatic
  fun apply(context: Context) {
    try {
      if (!isOn(context)) return
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      if (prefs.getBoolean("pref_cache_keyboard_keys", false)) {
        prefs.edit().putBoolean("pref_cache_keyboard_keys", false).apply()
        NikaDiag.log("memory", "light mode: the keys are not prepared in advance")
      }
    } catch (e: Throwable) {
      // skip
    }
  }
}
