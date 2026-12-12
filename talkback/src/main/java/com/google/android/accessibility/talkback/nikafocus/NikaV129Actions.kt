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

package com.google.android.accessibility.talkback.nikafocus

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.graphics.Region
import android.os.Build
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.NikaDiag
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.SharedPreferencesUtils
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController

/**
 * Nika: go to the last used app, a list of the recent apps with steps, the volume of the speech, the reset of the speech
 * settings and (for the button phone) the lock of the touch screen.
 */
object NikaV129Actions {
  const val LAST_APP = "nika_last_app"
  const val RESET_SPEECH = "nika_reset_speech"
  const val SPEECH_VOL_UP = "nika_speech_vol_up"
  const val SPEECH_VOL_DOWN = "nika_speech_vol_down"
  const val RECENT_NEXT = "nika_recent_next"
  const val RECENT_PREV = "nika_recent_prev"
  const val TOUCH_LOCK = "nika_touch_lock"
  const val PREF_TOUCH_SIGNAL = "nika_touchlock_signal"

  private val ALL =
    setOf(LAST_APP, RESET_SPEECH, SPEECH_VOL_UP, SPEECH_VOL_DOWN, RECENT_NEXT, RECENT_PREV, TOUCH_LOCK)

  private val handler = Handler(Looper.getMainLooper())

  @JvmStatic fun isAction(value: String?): Boolean = value != null && value in ALL

  @JvmStatic
  fun perform(service: TalkBackService, value: String): Boolean {
    try {
      when (value) {
        LAST_APP -> lastApp(service)
        RESET_SPEECH -> resetSpeech(service)
        SPEECH_VOL_UP -> speechVolume(service, true)
        SPEECH_VOL_DOWN -> speechVolume(service, false)
        RECENT_NEXT -> recentStep(service, true)
        RECENT_PREV -> recentStep(service, false)
        TOUCH_LOCK -> toggleTouchLock(service)
        else -> return false
      }
    } catch (e: RuntimeException) {
      // skip
    }
    return true
  }

  private fun say(service: TalkBackService, text: String) {
    service.speechController.speak(
      text,
      SpeechController.QUEUE_MODE_FLUSH_ALL,
      FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL,
      null,
      Performance.EVENT_ID_UNTRACKED,
    )
  }

  /** Two quick calls of "Recent apps" bring the previous app to the front. */
  private fun lastApp(service: TalkBackService) {
    service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
    handler.postDelayed({ service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS) }, 400L)
  }

  /** The speed, the pitch and the volume of the speech go back to the standard values. */
  private fun resetSpeech(service: TalkBackService) {
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val editor = prefs.edit()
    for (name in arrayOf("pref_speech_rate_key", "pref_speech_pitch_key", "pref_speech_volume_key", "pref_voice_profile_key")) {
      val id = service.resources.getIdentifier(name, "string", service.packageName)
      if (id != 0) editor.remove(service.getString(id))
    }
    editor.apply()
    say(service, service.getString(R.string.nika_speech_reset_done))
  }

  // ------------------------------------------------------------ volume of the speech

  /**
   * The volume of the speech goes up or down by one step of the accessibility volume: the same volume that changes when a finger is
   * held on the screen and the volume keys are pressed. The new value is said in per cent.
   */
  private fun speechVolume(service: TalkBackService, up: Boolean) {
    val am = service.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val stream = AudioManager.STREAM_ACCESSIBILITY
    am.adjustStreamVolume(stream, if (up) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, 0)
    val max = am.getStreamMaxVolume(stream)
    val now = am.getStreamVolume(stream)
    val percent = if (max > 0) Math.round(now * 100f / max) else 0
    say(service, service.getString(R.string.nika_speech_vol_now, percent))
  }

  /**
   * Called at the start of the service: a number written by an earlier version in the place of the text of the speech volume
   * is turned into a text, otherwise the screen reader stops at its start.
   */
  @JvmStatic
  fun healPrefs(context: Context) {
    try {
      val id = context.resources.getIdentifier("pref_speech_volume_key", "string", context.packageName)
      if (id == 0) return
      val key = context.getString(id)
      val prefs = SharedPreferencesUtils.getSharedPreferences(context)
      val v = prefs.all[key] ?: return
      if (v is String) return
      val number =
        when (v) {
          is Int -> v
          is Long -> v.toInt()
          is Float -> if (v <= 1.0f) Math.round(v * 100f) else Math.round(v)
          else -> 100
        }
      prefs.edit().remove(key).putString(key, number.toString()).commit()
    } catch (e: Throwable) {
      // skip
    }
  }

  // ------------------------------------------------------------ recent apps

  private val history = ArrayList<String>()
  private var browseIndex = 0
  private var browsing = false
  private var browseEnd: Runnable? = null
  private val launchable = HashMap<String, Boolean>()

  /** Version 91: when the keys go into a text field: "focus" (as soon as the focus is on it) or "activate" (after it is activated). */
  const val PREF_EDIT_MODE = "nika_sk_edit_mode"
  private var activeField: AccessibilityNodeInfo? = null

  /** Whether the keys may go into the text field in focus now. */
  @JvmStatic
  fun editActive(service: TalkBackService): Boolean {
    val mode =
      try {
        SharedPreferencesUtils.getSharedPreferences(service).getString(PREF_EDIT_MODE, "focus") ?: "focus"
      } catch (e: RuntimeException) {
        "focus"
      }
    if (mode != "activate") return true
    val f = activeField ?: return false
    return try {
      val cur = service.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
      cur != null && cur == f
    } catch (e: RuntimeException) {
      false
    }
  }

  private fun trackEdit(event: AccessibilityEvent) {
    when (event.eventType) {
      AccessibilityEvent.TYPE_VIEW_CLICKED -> {
        val s = event.source
        if (s != null && s.isEditable) {
          activeField = s
          NikaDiag.log("key", "the text field is activated: the keys go into it")
        }
      }
      AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED -> {
        val s = event.source
        if (activeField != null && (s == null || s != activeField)) activeField = null
      }
    }
  }

  /** Called for every accessibility event: remembers the order in which the apps were used. */
  @JvmStatic
  fun onEvent(service: TalkBackService, event: AccessibilityEvent?) {
    try {
      if (event != null) trackEdit(event)
      if (event == null || browsing || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
      val pkg = event.packageName?.toString() ?: return
      if (pkg == service.packageName || pkg == "com.android.systemui") return
      val ok =
        launchable.getOrPut(pkg) { service.packageManager.getLaunchIntentForPackage(pkg) != null }
      if (!ok) return
      if (history.isNotEmpty() && history[0] == pkg) return
      history.remove(pkg)
      history.add(0, pkg)
      while (history.size > 20) history.removeAt(history.size - 1)
    } catch (e: RuntimeException) {
      // skip
    }
  }

  /** The package of the app that is on the screen now (the first in the list), or an empty text. */
  @JvmStatic fun currentApp(): String = if (history.isNotEmpty()) history[0] else ""

  /** A step through the recent apps: forward goes to an older app, back to a newer one; the app is opened and named. */
  private fun recentStep(service: TalkBackService, forward: Boolean) {
    if (history.size < 2) {
      say(service, service.getString(R.string.nika_recent_none))
      return
    }
    if (!browsing) browseIndex = 0
    browsing = true
    browseIndex = (browseIndex + (if (forward) 1 else -1) + history.size) % history.size
    val pkg = history[browseIndex]
    browseEnd?.let { handler.removeCallbacks(it) }
    val end = Runnable {
      browsing = false
      if (browseIndex in history.indices) {
        val p = history.removeAt(browseIndex)
        history.add(0, p)
      }
    }
    browseEnd = end
    handler.postDelayed(end, 4000L)
    val pm = service.packageManager
    val label =
      try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
      } catch (e: Exception) {
        pkg
      }
    val intent = pm.getLaunchIntentForPackage(pkg)
    if (intent != null) {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      service.startActivity(intent)
    }
    say(service, service.getString(R.string.nika_recent_now, label, browseIndex + 1, history.size))
  }

  // ------------------------------------------------------------ lock of the touch screen

  private var lockView: View? = null
  private var lastSignalAt = 0L
  private var lockHadExploration = false
  private var lockKeep: Runnable? = null
  /** The lock is made by passing the touches to the lock window (Android 11 and newer): the focus keeps working. */
  private var lockPassthrough = false

  /** The setting "How the touch screen is locked": auto, new (Android 11 and newer), old (Android 8-10). */
  const val PREF_TOUCH_MODE = "nika_touchlock_mode"

  /** When a key was pressed last (uptime): the actions of the keys pass the old lock, the swipes on the screen do not. */
  @Volatile private var lastKeyAt = 0L
  private const val KEY_ACTION_MS = 1500L

  @JvmStatic
  fun keyPressed() {
    lastKeyAt = SystemClock.uptimeMillis()
  }

  private fun wantPassthrough(service: TalkBackService): Boolean {
    val mode =
      try {
        SharedPreferencesUtils.getSharedPreferences(service).getString(PREF_TOUCH_MODE, "auto") ?: "auto"
      } catch (e: RuntimeException) {
        "auto"
      }
    // "new" on an old Android cannot work, then the old way is taken.
    return mode != "old" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
  }

  /**
   * The old lock (Android 8-10, or chosen in the settings): the touch exploration stays on, so the swipes on the screen
   * reach the screen reader. They are dropped here; the same actions from the keys go on.
   */
  @JvmStatic
  fun blockGesture(service: TalkBackService, action: String?): Boolean {
    if (lockView == null || lockPassthrough) return false
    if (action == TOUCH_LOCK) return false
    if (SystemClock.uptimeMillis() - lastKeyAt <= KEY_ACTION_MS) return false
    NikaDiag.log("touchlock", "a gesture on the locked screen is dropped: " + action)
    touchSignal(service)
    return true
  }

  /**
   * Version 88: Android lets the focus move only while the touch exploration is on. So it is no longer turned off under
   * the lock: the whole screen is made a pass-through region, the touches go straight to the lock window (which eats
   * them), and the arrows move the focus as usual.
   */
  private fun setPassthrough(service: TalkBackService, on: Boolean): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
    return try {
      val region =
        if (on) {
          val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
          val b = wm.maximumWindowMetrics.bounds
          Region(0, 0, maxOf(b.width(), b.height()) + 200, maxOf(b.width(), b.height()) + 200)
        } else {
          Region()
        }
      val display = android.view.Display.DEFAULT_DISPLAY
      service.setTouchExplorationPassthroughRegion(display, region)
      service.setGestureDetectionPassthroughRegion(display, region)
      NikaDiag.log("touchlock", "the pass-through region is " + (if (on) "the whole screen" else "empty"))
      true
    } catch (e: RuntimeException) {
      NikaDiag.log("touchlock", "the pass-through region failed: " + e)
      false
    }
  }

  /** The touch exploration of the screen reader is off while the screen is locked, so that its gestures and the double touch do nothing. */
  private fun setExploration(service: TalkBackService, enabled: Boolean) {
    try {
      val info = service.serviceInfo ?: return
      val flag = AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE
      val now = (info.flags and flag) != 0
      val keysOk = (info.flags and AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0
      if (now == enabled && keysOk) return
      info.flags = if (enabled) info.flags or flag else info.flags and flag.inv()
      // the keys must keep working: the filter of the key events is asked for again
      info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS or AccessibilityServiceInfo.FLAG_ENABLE_ACCESSIBILITY_VOLUME
      service.serviceInfo = info
    } catch (e: RuntimeException) {
      // skip
    }
  }

  /**
   * Version 88/89: the touch exploration is never turned off by the lock any more (without it Android does not move the
   * focus at all), so the screen reader moves the focus itself and the own walk of version 87 is not used.
   */
  @JvmStatic fun isLocked(): Boolean = false

  /**
   * The next or the previous element while the touch screen is locked. The own search of the
   * screen reader does not work under the lock, so the elements of the window of the application
   * are walked here and the focus is put on the next one.
   */
  @JvmStatic
  fun lockedNavigate(service: TalkBackService, forward: Boolean) {
    try {
      val windows = service.windows ?: emptyList()
      var current: AccessibilityNodeInfo? = null
      for (w in windows) {
        val f = w.root?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        if (f != null) {
          current = f
          break
        }
      }
      var root: AccessibilityNodeInfo? = null
      if (current != null) {
        for (w in windows) {
          val r = w.root ?: continue
          if (r.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) != null) {
            root = r
            break
          }
        }
      }
      if (root == null) {
        for (w in windows) {
          if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION && w.isActive) {
            root = w.root
            break
          }
        }
      }
      if (root == null) {
        for (w in windows) {
          if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
            root = w.root
            break
          }
        }
      }
      if (root == null) root = service.rootInActiveWindow
      if (root == null) return
      val items = ArrayList<AccessibilityNodeInfo>()
      collectItems(root, items, 0)
      if (items.isEmpty()) return
      var index = -1
      if (current != null) {
        for (i in items.indices) {
          if (items[i] == current) {
            index = i
            break
          }
        }
      }
      val target =
        if (index < 0) {
          if (forward) 0 else items.size - 1
        } else if (forward) {
          (index + 1) % items.size
        } else {
          (index - 1 + items.size) % items.size
        }
      val ok = items[target].performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
      NikaDiag.log("touchlock", "own walk: " + (target + 1) + " of " + items.size + ", focus: " + ok)
    } catch (e: RuntimeException) {
      NikaDiag.log("touchlock", "own walk failed: " + e)
    }
  }

  private fun collectItems(node: AccessibilityNodeInfo?, out: MutableList<AccessibilityNodeInfo>, depth: Int) {
    if (node == null || depth > 40 || out.size > 400) return
    if (!node.isVisibleToUser) return
    val named = !node.text.isNullOrEmpty() || !node.contentDescription.isNullOrEmpty()
    if (node.isImportantForAccessibility && (node.isClickable || node.isFocusable || named)) {
      out.add(node)
      if (node.isClickable) return
    }
    for (i in 0 until node.childCount) collectItems(node.getChild(i), out, depth + 1)
  }

  /** While the screen is locked the arrows move the focus: it must exist, so it is put on the first element when there is none. */
  private fun ensureFocus(service: TalkBackService) {
    try {
      val root = service.rootInActiveWindow ?: return
      if (root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) != null) return
      val first = firstFocusable(root, 0) ?: return
      first.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
    } catch (e: RuntimeException) {
      // skip
    }
  }

  private fun firstFocusable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
    if (node == null || depth > 30) return null
    if (node.isVisibleToUser && node.isImportantForAccessibility &&
      (node.isClickable || node.isFocusable || !node.text.isNullOrEmpty() || !node.contentDescription.isNullOrEmpty())
    ) {
      return node
    }
    for (i in 0 until node.childCount) {
      val found = firstFocusable(node.getChild(i), depth + 1)
      if (found != null) return found
    }
    return null
  }

  private fun clearFocus(service: TalkBackService) {
    try {
      service.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        ?.performAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
    } catch (e: RuntimeException) {
      // skip
    }
  }

  // Version 107: the own touches of SmartKey (a tap when an app does not let its element be pressed, macros, swipes)
  // pass the lock window for a moment; the fingers stay locked.
  private var ownTouches = 0

  /** Before an own touch: the lock window lets the touches through. True if the screen is locked. */
  @JvmStatic
  fun ownGestureStart(service: AccessibilityService): Boolean {
    val v = lockView ?: return false
    return try {
      if (ownTouches == 0) {
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val lp = v.layoutParams as WindowManager.LayoutParams
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        wm.updateViewLayout(v, lp)
      }
      ownTouches++
      NikaDiag.log("touchlock", "an own touch of SmartKey passes the lock")
      true
    } catch (e: RuntimeException) {
      NikaDiag.log("touchlock", "the own touch cannot pass the lock: " + e)
      false
    }
  }

  /**
   * Version 108: every own touch of SmartKey goes through here (the kit puts this call in place of dispatchGesture).
   * While the screen is locked, the lock window lets the touch through for its time; otherwise it is the usual call.
   */
  @JvmStatic
  fun dispatchOwn(
    service: AccessibilityService,
    gesture: GestureDescription,
    callback: AccessibilityService.GestureResultCallback?,
    h: Handler?,
  ): Boolean {
    val wasOpen = ownTouches > 0
    if (!ownGestureStart(service)) return service.dispatchGesture(gesture, callback, h)
    var done = false
    val end = Runnable {
      if (!done) {
        done = true
        ownGestureEnd(service)
      }
    }
    val wrap =
      object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(g: GestureDescription?) {
          handler.postDelayed(end, 150L)
          callback?.onCompleted(g)
        }

        override fun onCancelled(g: GestureDescription?) {
          handler.postDelayed(end, 150L)
          callback?.onCancelled(g)
        }
      }
    var len = 0L
    for (i in 0 until gesture.strokeCount) {
      val st = gesture.getStroke(i)
      len = maxOf(len, st.startTime + st.duration)
    }
    // The window needs a moment to stop eating the touches (not needed if it is already open for another touch).
    val wait = if (wasOpen) 0L else 120L
    handler.postDelayed({
      if (!service.dispatchGesture(gesture, wrap, h)) {
        end.run()
        callback?.onCancelled(gesture)
      }
    }, wait)
    handler.postDelayed(end, wait + len + 2000L)
    return true
  }

  /** After an own touch: the lock window eats the touches again. */
  @JvmStatic
  fun ownGestureEnd(service: AccessibilityService) {
    if (ownTouches <= 0) return
    ownTouches--
    if (ownTouches > 0) return
    val v = lockView ?: return
    try {
      val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
      val lp = v.layoutParams as WindowManager.LayoutParams
      lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
      wm.updateViewLayout(v, lp)
      NikaDiag.log("touchlock", "the lock eats the touches again")
    } catch (e: RuntimeException) {
      NikaDiag.log("touchlock", "the lock cannot be restored: " + e)
    }
  }

  private fun toggleTouchLock(service: TalkBackService) {
    val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val old = lockView
    if (old != null) {
      try {
        wm.removeView(old)
      } catch (e: RuntimeException) {
        // already gone
      }
      lockView = null
      ownTouches = 0
      lockKeep?.let { handler.removeCallbacks(it) }
      lockKeep = null
      if (lockPassthrough) {
        setPassthrough(service, false)
        lockPassthrough = false
      }
      // A lock of version 87 or older may have turned the touch exploration off: it is turned on again.
      if (lockHadExploration) setExploration(service, true)
      NikaDiag.log("touchlock", "the touch screen is unlocked")
      say(service, service.getString(R.string.nika_touchlock_off))
      return
    }
    val view =
      object : View(service) {
        override fun onTouchEvent(event: MotionEvent): Boolean {
          if (event.actionMasked == MotionEvent.ACTION_DOWN) touchSignal(service)
          return true
        }

        override fun onHoverEvent(event: MotionEvent): Boolean {
          if (event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) touchSignal(service)
          return true
        }
      }
    view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      )
    wm.addView(view, params)
    lockView = view
    lockHadExploration =
      try {
        ((service.serviceInfo?.flags ?: 0) and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE) != 0
      } catch (e: RuntimeException) {
        false
      }
    lockPassthrough = wantPassthrough(service) && setPassthrough(service, true)
    NikaDiag.log(
      "touchlock",
      "the touch screen is locked, Android " + Build.VERSION.RELEASE + ", " +
        (if (lockPassthrough) "the way of Android 11 and newer (the screen is fully locked)"
        else "the way of Android 8-10 (the swipes are dropped, a double tap can still press the focused element)"),
    )
    handler.postDelayed({ if (lockView != null) ensureFocus(service) }, 400L)
    // The screen reader may turn the touch exploration on again: it is checked every two seconds while the screen is locked.
    val keep =
      object : Runnable {
        override fun run() {
          if (lockView == null) return
          ensureFocus(service)
          handler.postDelayed(this, 2000L)
        }
      }
    lockKeep = keep
    handler.postDelayed(keep, 2000L)
    say(service, service.getString(R.string.nika_touchlock_on))
  }

  /** The touch screen is locked and was touched: a short signal (the voice, the sound or both). */
  private fun touchSignal(service: TalkBackService) {
    val now = SystemClock.uptimeMillis()
    if (now - lastSignalAt < 1500L) return
    lastSignalAt = now
    val how =
      try {
        SharedPreferencesUtils.getSharedPreferences(service).getString(PREF_TOUCH_SIGNAL, "both") ?: "both"
      } catch (e: RuntimeException) {
        "both"
      }
    if (how == "sound" || how == "both") {
      try {
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 80)
        tone.startTone(ToneGenerator.TONE_PROP_NACK, 250)
        handler.postDelayed({ tone.release() }, 600L)
      } catch (e: RuntimeException) {
        // skip
      }
    }
    if (how == "voice" || how == "both") {
      say(service, service.getString(R.string.nika_touchlock_touched))
    }
  }
}
