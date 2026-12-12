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

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.talkback.gesture.GestureShortcutMapping
import com.google.android.accessibility.utils.Performance

/**
 * Version 104 of SmartKey: the swipes with two fingers (as an app gets them when Nika passes a two-finger swipe),
 * "All apps" of Nika Launcher, and the macro steps "Do a gesture" and "Two-finger swipe".
 */
object NikaSkGestures {
  const val RIGHT = "nika_swipe2_right"
  const val LEFT = "nika_swipe2_left"
  const val UP = "nika_swipe2_up"
  const val DOWN = "nika_swipe2_down"
  const val ALL_APPS = "nika_sk_all_apps"

  /** Macro step: n = the id of a gesture; it does what is assigned to the gesture now. */
  const val STEP_GESTURE = "gesture"
  /** Macro step: a = one of RIGHT, LEFT, UP, DOWN. */
  const val STEP_SWIPE = "swipe2"

  private const val LAUNCHER = "ua.nika.launcher"

  @JvmField
  val SWIPES: List<NikaMacroActions.Fixed> =
    listOf(
      NikaMacroActions.Fixed(RIGHT, R.string.nika_sk104_sw_right),
      NikaMacroActions.Fixed(LEFT, R.string.nika_sk104_sw_left),
      NikaMacroActions.Fixed(UP, R.string.nika_sk104_sw_up),
      NikaMacroActions.Fixed(DOWN, R.string.nika_sk104_sw_down),
    )

  @JvmField
  val ACTIONS: List<NikaMacroActions.Fixed> =
    SWIPES + listOf(NikaMacroActions.Fixed(ALL_APPS, R.string.nika_sk104_all_apps))

  @JvmStatic fun isAction(value: String?): Boolean = value != null && ACTIONS.any { it.value == value }

  @JvmStatic
  fun label(context: Context, value: String?): String? =
    ACTIONS.firstOrNull { it.value == value }?.let { context.getString(it.labelRes) }

  /** The actions of the vertical navigation: they are shown in their own category, not in "Macros". */
  @JvmStatic
  fun isNav(value: String?): Boolean =
    value == com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_DOWN ||
      value == com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_UP ||
      value == com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_TOGGLE

  // Version 105: the categories of the actions of the list FIXED that are not macros.
  const val KIND_NONE = 0
  const val KIND_NAV = 1
  const val KIND_EDIT = 2
  const val KIND_VOICE = 3

  @JvmStatic
  fun kind(value: String?): Int =
    when (value) {
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_DOWN,
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_UP,
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.VERT_TOGGLE -> KIND_NAV
      com.google.android.accessibility.talkback.nikafocus.NikaSmartEdit.ACTION,
      com.google.android.accessibility.talkback.nikafocus.NikaSmartEdit.CLIP_PASTE,
      com.google.android.accessibility.talkback.nikafocus.NikaDeleteActions.BACK,
      com.google.android.accessibility.talkback.nikafocus.NikaDeleteActions.FWD,
      com.google.android.accessibility.talkback.nikafocus.NikaDeleteActions.WORD_BACK,
      com.google.android.accessibility.talkback.nikafocus.NikaDeleteActions.WORD_FWD -> KIND_EDIT
      com.google.android.accessibility.talkback.nikafocus.NikaSmartVoice.ACTION,
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.GRID,
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.OCR,
      com.google.android.accessibility.talkback.nikafocus.NikaScreenTargets.SET_VALUE -> KIND_VOICE
      else -> KIND_NONE
    }

  @JvmStatic fun isMoved(value: String?): Boolean = kind(value) != KIND_NONE

  @JvmStatic
  fun perform(service: TalkBackService, value: String): Boolean {
    return when (value) {
      ALL_APPS -> allApps(service)
      RIGHT, LEFT, UP, DOWN -> swipe(service, value)
      else -> false
    }
  }

  /**
   * A swipe of one finger across the middle of the screen. With Nika on, a swipe of two fingers reaches the app as
   * exactly this, so the app does the same: a list scrolls, Nika Launcher turns its screen.
   */
  @JvmStatic
  fun swipe(service: AccessibilityService, dir: String): Boolean {
    val m = service.resources.displayMetrics
    val w = m.widthPixels.toFloat()
    val h = m.heightPixels.toFloat()
    val path = Path()
    when (dir) {
      RIGHT -> { path.moveTo(w * 0.2f, h * 0.5f); path.lineTo(w * 0.8f, h * 0.5f) }
      LEFT -> { path.moveTo(w * 0.8f, h * 0.5f); path.lineTo(w * 0.2f, h * 0.5f) }
      UP -> { path.moveTo(w * 0.5f, h * 0.75f); path.lineTo(w * 0.5f, h * 0.25f) }
      DOWN -> { path.moveTo(w * 0.5f, h * 0.25f); path.lineTo(w * 0.5f, h * 0.75f) }
      else -> return false
    }
    val stroke = GestureDescription.StrokeDescription(path, 0L, 180L)
    return try {
      com.google.android.accessibility.talkback.nikafocus.NikaV129Actions.dispatchOwn(service, GestureDescription.Builder().addStroke(stroke).build(), null, null)
    } catch (e: RuntimeException) {
      false
    }
  }

  /** The home app chosen on the phone. */
  @JvmStatic
  fun homePackage(context: Context): String? =
    try {
      context.packageManager
        .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo
        ?.packageName
    } catch (e: RuntimeException) {
      null
    }

  /** "All apps": of Nika Launcher when it is the home app, otherwise the action of the system. */
  @JvmStatic
  fun allApps(service: AccessibilityService): Boolean {
    if (openLauncherApps(service)) return true
    return service.performGlobalAction(14) || service.performGlobalAction(100)
  }

  /** Opens "All apps" of Nika Launcher if it is the home app. */
  @JvmStatic
  fun openLauncherApps(context: Context): Boolean {
    if (homePackage(context) != LAUNCHER) return false
    return try {
      context.startActivity(
        Intent(Intent.ACTION_MAIN)
          .setComponent(ComponentName(LAUNCHER, "$LAUNCHER.AllAppsShortcut"))
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      )
      true
    } catch (e: RuntimeException) {
      false
    }
  }

  /** Does what is assigned to the gesture now, as if it was made on the screen. */
  private val recent = ArrayDeque<Long>()

  @JvmStatic
  fun doGesture(service: TalkBackService, gestureId: Int) {
    // A macro that does the gesture of itself would run without end: not more than 20 gestures in 10 seconds.
    val now = android.os.SystemClock.uptimeMillis()
    while (recent.isNotEmpty() && now - recent.first() > 10_000L) recent.removeFirst()
    if (recent.size >= 20) return
    recent.addLast(now)
    service.nikaGestureController()?.onGesture(gestureId, Performance.EVENT_ID_UNTRACKED)
  }

  /** The gestures of the screen reader: (id, "gesture: what it does now"). */
  @JvmStatic
  fun gestureChoices(context: Context): List<Pair<Int, String>> {
    val out = ArrayList<Pair<Int, String>>()
    var mapping: GestureShortcutMapping? = null
    try {
      mapping = GestureShortcutMapping(context)
      for ((id, action) in mapping.gestureActions.toSortedMap()) {
        val name = GestureShortcutMapping.getGestureString(context, id) ?: continue
        if (name.isEmpty()) continue
        val what = try { GestureShortcutMapping.getActionString(context, action) } catch (e: RuntimeException) { null }
        out.add(id to (if (what.isNullOrEmpty()) name else "$name: $what"))
      }
    } catch (e: RuntimeException) {
      // an empty list
    } finally {
      try { mapping?.onUnbind() } catch (e: RuntimeException) { }
    }
    return out
  }

  @JvmStatic
  fun gestureName(context: Context, gestureId: Int): String =
    try {
      GestureShortcutMapping.getGestureString(context, gestureId) ?: gestureId.toString()
    } catch (e: RuntimeException) {
      gestureId.toString()
    }
}
