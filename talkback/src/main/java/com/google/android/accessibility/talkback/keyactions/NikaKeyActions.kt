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

package com.google.android.accessibility.talkback.keyactions

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.preference.PreferenceManager
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.SharedPreferencesUtils

/**
 * Nika: runs a gesture action when a key is pressed, held, pressed twice or pressed three times.
 * The keys and their actions are set in the key settings. A key with no action works as usual.
 * With the diagnostics switch on, a message tells what happened with every key that reaches this
 * code.
 */
class NikaKeyActions(private val service: TalkBackService) {
  companion object {
    private const val TAG = "NikaKeys"

    /** True while the settings wait for the user to press a key to assign, so keys pass through. */
    @JvmField @Volatile var capturing = false

    const val UNASSIGNED = "UNASSIGNED"
    const val PREF_ENABLED = "nika_keys_enabled"
    const val PREF_ARROWS = "nika_keys_arrows"
    const val PREF_SKIP_EDIT = "nika_keys_skip_edit"
    const val PREF_HOLD_MS = "nika_keys_hold_ms"
    const val PREF_MULTI_MS = "nika_keys_multi_ms"
    const val PREF_DEBOUNCE_MS = "nika_keys_debounce_ms"
    const val PREF_DEBUG = "nika_keys_debug"
    val TYPES = arrayOf("tap1", "hold", "tap2", "tap3")

    fun customCodeKey(n: Int) = "nika_key_c${n}_code"

    fun actionKey(slot: String, type: String) = "nika_key_${slot}_$type"
  }

  private class State {
    var down = false
    var held = false
    var taps = 0
    var holdTask: Runnable? = null
    var tapTask: Runnable? = null
    var lastDownAt = 0L
    var ignoreUp = false
  }

  private val handler = Handler(Looper.getMainLooper())
  private val states = HashMap<Int, State>()

  @Volatile private var lastVolumeKey = 0L
  private var ignoreVolumeUntil = 0L

  // A sequence of presses seen by the change of the volume: the stream and the volume before the first press.
  private var viaVolume = false
  private var viaType = AudioManager.STREAM_MUSIC
  private var viaBase = 0

  /**
   * On some phones the volume keys do not reach a screen reader on the lock screen. The volume itself
   * still changes, so the change is taken as the key: the volume is put back and the action is done.
   * A key at the end of the scale (loudest or quietest) makes no change and is not seen this way.
   */
  private val volumeReceiver =
    object : android.content.BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: android.content.Intent?) {
        try {
          if (intent == null) return
          val type = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
          val now = android.os.SystemClock.uptimeMillis()
          val value = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
          val prev = intent.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1)
          if (type < 0 || value < 0 || prev < 0 || value == prev) return
          if (now < ignoreVolumeUntil || now - lastVolumeKey < 1500 || !isLocked()) return
          val prefs = SharedPreferencesUtils.getSharedPreferences(service)
          val code = if (value > prev) KeyEvent.KEYCODE_VOLUME_UP else KeyEvent.KEYCODE_VOLUME_DOWN
          val slot = slotFor(prefs, code) ?: return
          val actions = actionsFor(prefs, slot, true)
          if (actions.all { it == UNASSIGNED }) return
          if (!viaVolume) {
            viaVolume = true
            viaType = type
            viaBase = prev
          }
          com.google.android.accessibility.utils.NikaDiag.log(
            "key",
            "lock screen: " + KeyEvent.keyCodeToString(code) + " seen by the change of the volume"
          )
          handle(KeyEvent(KeyEvent.ACTION_DOWN, code), false, prefs, StringBuilder())
          handler.postDelayed({ handle(KeyEvent(KeyEvent.ACTION_UP, code), false, prefs, StringBuilder()) }, 60)
        } catch (e: Throwable) {
          // the keys of the lock screen are an extra, never a reason to fail
        }
      }
    }

  init {
    try {
      val filter = android.content.IntentFilter("android.media.VOLUME_CHANGED_ACTION")
      if (android.os.Build.VERSION.SDK_INT >= 33) {
        service.registerReceiver(volumeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
      } else {
        service.registerReceiver(volumeReceiver, filter)
      }
    } catch (e: Throwable) {
      // skip
    }
  }

  /** The settings of the screens may be stored in the device or in the user storage. */
  private fun userPrefs(): SharedPreferences? =
    try {
      PreferenceManager.getDefaultSharedPreferences(service)
    } catch (e: RuntimeException) {
      null
    }

  private fun readAction(prefs: SharedPreferences, slot: String, type: String): String {
    val key = actionKey(slot, type)
    val first = prefs.getString(key, null)
    if (first != null && first != UNASSIGNED) return first
    val second = userPrefs()?.getString(key, null)
    return if (second != null && second != UNASSIGNED) second else first ?: UNASSIGNED
  }

  private fun slotFor(prefs: SharedPreferences, code: Int): String? {
    for (n in 1..4) {
      if (prefs.getInt(customCodeKey(n), 0) == code) {
        return "c$n"
      }
    }
    return when (code) {
      KeyEvent.KEYCODE_VOLUME_UP -> "vol_up"
      KeyEvent.KEYCODE_VOLUME_DOWN -> "vol_down"
      in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> "d${code - KeyEvent.KEYCODE_0}"
      in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "d${code - KeyEvent.KEYCODE_NUMPAD_0}"
      KeyEvent.KEYCODE_STAR,
      KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> "star"
      KeyEvent.KEYCODE_POUND -> "pound"
      KeyEvent.KEYCODE_DPAD_UP -> "up"
      KeyEvent.KEYCODE_DPAD_DOWN -> "down"
      KeyEvent.KEYCODE_DPAD_LEFT -> "left"
      KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
      else -> null
    }
  }

  private fun isLocked(): Boolean =
    try {
      (service.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    } catch (e: RuntimeException) {
      false
    }

  /** The actions of a key. On the lock screen the volume keys use their own actions, if any. */
  private fun actionsFor(prefs: SharedPreferences, slot: String, isVolume: Boolean): Array<String> {
    val normal = Array(4) { readAction(prefs, slot, TYPES[it]) }
    if (!isVolume || !isLocked()) return normal
    val locked = Array(4) { readAction(prefs, slot + "_lock", TYPES[it]) }
    return if (locked.any { it != UNASSIGNED }) locked else normal
  }

  private val helpPressed = HashSet<Int>()
  private var licenseWarnAt = 0L

  /** After the trial without the activation key the keys are standard: Nika does nothing with them and says why once a minute. */
  private fun licenseBlocked(event: KeyEvent, prefs: SharedPreferences): Boolean {
    if (com.google.android.accessibility.talkback.preference.base.NikaLicense.allowed(service)) return false
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
      val now = android.os.SystemClock.uptimeMillis()
      if (now - licenseWarnAt > 60000L && slotFor(prefs, event.keyCode) != null) {
        licenseWarnAt = now
        com.google.android.accessibility.talkback.macros.NikaHelpMode.say(
          service,
          com.google.android.accessibility.talkback.preference.base.NikaLicense.t(service, "blocked"),
        )
      }
    }
    return true
  }
  private val helpPressedAt = HashMap<Int, Long>()

  /** A key whose release was never seen must not stay pressed for ever: it made every later key a part of a combination. */
  private fun helpPrune(now: Long) {
    val it = helpPressed.iterator()
    while (it.hasNext()) {
      val c = it.next()
      if (now - (helpPressedAt[c] ?: 0L) > 4000L) {
        it.remove()
        helpPressedAt.remove(c)
      }
    }
  }
  private var helpSwallow = false

  private fun helpCancelPending() {
    for (s in states.values) {
      s.holdTask?.let { handler.removeCallbacks(it) }
      s.tapTask?.let { handler.removeCallbacks(it) }
      s.holdTask = null
      s.tapTask = null
      s.down = false
      s.held = false
      s.taps = 0
    }
  }

  /** What is assigned to a key, as a sentence. */
  private fun helpText(code: Int, prefs: SharedPreferences): String {
    val name = com.google.android.accessibility.talkback.macros.NikaHelpMode.keyName(service, code)
    val slot = slotFor(prefs, code)
    val isVolume = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
    val actions = if (slot == null) null else actionsFor(prefs, slot, isVolume)
    if (actions == null || actions.all { it == UNASSIGNED }) {
      return service.getString(com.google.android.accessibility.talkback.R.string.nika_help_unassigned, name)
    }
    val ids =
      intArrayOf(
        com.google.android.accessibility.talkback.R.string.nika_help_tap1,
        com.google.android.accessibility.talkback.R.string.nika_help_hold,
        com.google.android.accessibility.talkback.R.string.nika_help_tap2,
        com.google.android.accessibility.talkback.R.string.nika_help_tap3,
      )
    val parts = StringBuilder(name).append(". ")
    for (i in 0..3) {
      if (actions[i] != UNASSIGNED) {
        parts
          .append(
            service.getString(
              ids[i],
              com.google.android.accessibility.talkback.macros.NikaHelpMode.actionLabel(service, actions[i]),
            )
          )
          .append(". ")
      }
    }
    return parts.toString().trim()
  }

  private val comboDownAt = HashMap<Int, Long>()
  private val comboSwallow = HashSet<Int>()
  // nika-combo-2: the pairs of the keys have the press, the hold, the double and the triple press
  private val comboSlots =
    listOf(
      "up_down", "left_right", "up_left", "up_right", "down_left", "down_right",
      "up_d1", "up_d2", "down_d1", "down_d2", "left_d1", "left_d2", "right_d1", "right_d2",
      "d1_d2", "d2_d3", "d1_d3", "d4_d5", "d5_d6", "d4_d6", "d7_d8", "d8_d9", "d7_d9",
    )

  private class ComboState {
    var slot: String? = null
    val keys = HashSet<Int>()
    var taps = 0
    var held = false
    var down = false
    var holdTask: Runnable? = null
    var tapTask: Runnable? = null
  }

  private val comboStates = HashMap<String, ComboState>()
  private var comboActive: ComboState? = null

  private fun helpOn(): Boolean = com.google.android.accessibility.talkback.macros.NikaHelpMode.on

  private fun comboName(code: Int): String? =
    when (code) {
      KeyEvent.KEYCODE_DPAD_UP -> "up"
      KeyEvent.KEYCODE_DPAD_DOWN -> "down"
      KeyEvent.KEYCODE_DPAD_LEFT -> "left"
      KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
      in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> "d" + (code - KeyEvent.KEYCODE_0)
      in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> "d" + (code - KeyEvent.KEYCODE_NUMPAD_0)
      else -> null
    }

  private fun comboSlotOf(a: Int, b: Int): String? {
    val x = comboName(a) ?: return null
    val y = comboName(b) ?: return null
    if (x == y) return null
    return when {
      comboSlots.contains(x + "_" + y) -> x + "_" + y
      comboSlots.contains(y + "_" + x) -> y + "_" + x
      else -> null
    }
  }

  private fun comboActionOf(prefs: SharedPreferences, slot: String, type: String): String {
    val key = actionKey("k_" + slot, type)
    val first = prefs.getString(key, null)
    if (first != null && first != UNASSIGNED) return first
    val second =
      try {
        PreferenceManager.getDefaultSharedPreferences(service).getString(key, null)
      } catch (e: RuntimeException) {
        null
      }
    return if (second != null && second != UNASSIGNED) second else UNASSIGNED
  }

  /** The press, the hold, the double and the triple press of a pair. */
  private fun comboActions(prefs: SharedPreferences, slot: String): Array<String> =
    arrayOf(
      comboActionOf(prefs, slot, "tap1"),
      comboActionOf(prefs, slot, "hold"),
      comboActionOf(prefs, slot, "tap2"),
      comboActionOf(prefs, slot, "tap3"),
    )

  /** The first action that the pair has (used by the help mode). */
  private fun comboAction(prefs: SharedPreferences, slot: String): String =
    comboActions(prefs, slot).firstOrNull { it != UNASSIGNED } ?: UNASSIGNED

  /** The first pair of the keys that has an action. */
  private fun comboInSet(prefs: SharedPreferences, keys: Collection<Int>): String? {
    val list = keys.toList()
    for (i in list.indices) {
      for (j in i + 1 until list.size) {
        val slot = comboSlotOf(list[i], list[j]) ?: continue
        if (comboAction(prefs, slot) != UNASSIGNED) return slot
      }
    }
    return null
  }

  /** Two keys pressed together (the second comes while the first is still down) run the action of the pair. */
  private fun comboPreHandle(event: KeyEvent, prefs: SharedPreferences, inEditField: Boolean): Boolean {
    try {
      if (capturing) return false
      val code = event.keyCode
      if (event.action == KeyEvent.ACTION_UP) {
        comboDownAt.remove(code)
        val st = comboActive
        if (st != null && st.down && st.keys.contains(code)) comboRelease(st, prefs)
        return comboSwallow.remove(code) && !helpOn()
      }
      if (event.action != KeyEvent.ACTION_DOWN) return false
      if (event.repeatCount > 0) return comboSwallow.contains(code) && !helpOn()
      val now = android.os.SystemClock.uptimeMillis()
      val others = comboDownAt.filter { it.key != code && now - it.value < 1500L }.keys.toList()
      comboDownAt[code] = now
      if (helpOn()) return false
      if (!prefs.getBoolean(PREF_ENABLED, true)) return false
      if ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || (inEditField && prefs.getBoolean(PREF_SKIP_EDIT, true))))))))))))))))))))))))))))))))))) && com.google.android.accessibility.talkback.nikafocus.NikaV129Actions.editActive(service)) && nikaTypingKey(code))))))))))))))))))) return false
      for (other in others) {
        val slot = comboSlotOf(other, code) ?: continue
        val a = comboActions(prefs, slot)
        if (a.all { it == UNASSIGNED }) continue
        helpCancelPending()
        comboSwallow.add(other)
        comboSwallow.add(code)
        // the first key of the pair must not run its own action
        states[other]?.let { s ->
          s.holdTask?.let { handler.removeCallbacks(it) }
          s.holdTask = null
          s.down = false
          s.taps = 0
        }
        val onlyPress = a[0] != UNASSIGNED && a[1] == UNASSIGNED && a[2] == UNASSIGNED && a[3] == UNASSIGNED
        if (onlyPress) {
          perform(a[0])
          return true
        }
        val st = comboStates.getOrPut(slot) { ComboState() }
        st.slot = slot
        st.keys.clear()
        st.keys.add(other)
        st.keys.add(code)
        st.tapTask?.let { handler.removeCallbacks(it) }
        st.tapTask = null
        st.holdTask?.let { handler.removeCallbacks(it) }
        st.holdTask = null
        st.held = false
        st.down = true
        comboActive = st
        if (a[1] != UNASSIGNED) {
          val holdMs = prefs.getString(PREF_HOLD_MS, "500")?.toLongOrNull() ?: 500L
          val task = Runnable {
            if (st.down) {
              st.held = true
              st.taps = 0
              perform(a[1])
            }
          }
          st.holdTask = task
          handler.postDelayed(task, holdMs)
        }
        return true
      }
      return false
    } catch (e: Throwable) {
      return false
    }
  }

  /** One of the keys of the pair is let go: it is a press (counted) unless the hold has already run. */
  private fun comboRelease(st: ComboState, prefs: SharedPreferences) {
    st.holdTask?.let { handler.removeCallbacks(it) }
    st.holdTask = null
    st.down = false
    if (st.held) {
      st.held = false
      return
    }
    val slot = st.slot ?: return
    val a = comboActions(prefs, slot)
    st.taps++
    val maxTaps =
      when {
        a[3] != UNASSIGNED -> 3
        a[2] != UNASSIGNED -> 2
        else -> 1
      }
    if (st.taps >= maxTaps) {
      comboFire(st, a)
    } else {
      val multiMs = prefs.getString(PREF_MULTI_MS, "350")?.toLongOrNull() ?: 350L
      val task = Runnable { comboFire(st, a) }
      st.tapTask = task
      handler.postDelayed(task, multiMs)
    }
  }

  private fun comboFire(st: ComboState, a: Array<String>) {
    val count = st.taps.coerceIn(1, 3)
    st.taps = 0
    st.tapTask = null
    val action =
      when (count) {
        1 -> a[0]
        2 -> a[2]
        else -> a[3]
      }
    if (action != UNASSIGNED) perform(action)
  }
  /** Help mode: while it is on a key is only described; the key with the help action ends it. */
  private fun helpPreHandle(event: KeyEvent, prefs: SharedPreferences): Boolean {
    try {
      if (capturing) return false
      val help = com.google.android.accessibility.talkback.macros.NikaHelpMode
      val code = event.keyCode
      val isVolume = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
      if (event.action == KeyEvent.ACTION_UP) {
        helpPressed.remove(code)
        if (helpPressed.isEmpty()) {
          val swallow = helpSwallow
          helpSwallow = false
          return help.on || swallow
        }
        return help.on || helpSwallow
      }
      if (event.action != KeyEvent.ACTION_DOWN) return help.on
      if (event.repeatCount > 0) return help.on || helpSwallow
      helpPrune(android.os.SystemClock.uptimeMillis())
      helpPressed.add(code)
      helpPressedAt[code] = android.os.SystemClock.uptimeMillis()
      if (!help.on) return false
      val slotNow = slotFor(prefs, code)
      if (
        slotNow != null &&
          actionsFor(prefs, slotNow, isVolume).any {
            it == com.google.android.accessibility.talkback.macros.NikaMacroActions.HELP
          }
      ) {
        // The key that switches the help mode on also switches it off.
        helpCancelPending()
        helpSwallow = true
        help.toggle(service)
        return true
      }
      val comboSlotHelp = comboInSet(prefs, helpPressed)
      if (comboSlotHelp != null) {
        helpCancelPending()
        helpSwallow = true
        val comboAct = comboAction(prefs, comboSlotHelp)
        if (comboAct == com.google.android.accessibility.talkback.macros.NikaMacroActions.HELP) {
          help.toggle(service)
          return true
        }
        help.touch(service)
        val comboNames = helpPressed.map { help.keyName(service, it) }
        val comboAnd = " " + service.getString(com.google.android.accessibility.talkback.R.string.nika_help_and) + " "
        help.say(
          service,
          service.getString(com.google.android.accessibility.talkback.R.string.nika_help_combo, comboNames.joinToString(comboAnd)) +
            " " +
            service.getString(com.google.android.accessibility.talkback.R.string.nika_help_tap1, help.actionLabel(service, comboAct)),
        )
        return true
      }
      help.touch(service)
      val text = StringBuilder()
      if (helpPressed.size > 1) {
        val names = helpPressed.map { help.keyName(service, it) }
        text.append(
          service.getString(
            com.google.android.accessibility.talkback.R.string.nika_help_combo,
            names.joinToString(" " + service.getString(com.google.android.accessibility.talkback.R.string.nika_help_and) + " "),
          )
        ).append(" ")
      }
      text.append(helpText(code, prefs))
      help.say(service, text.toString())
      return true
    } catch (e: Throwable) {
      return false
    }
  }
  // Version 90: the keys whose press went to the app; their repeats and release go there too.
  private val nikaPassedDown = HashSet<Int>()
  // Version 91: the keys that type in a text field; the other keys keep their actions there.
  private fun nikaTypingKey(code: Int): Boolean =
    code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_POUND ||
      code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER ||
      code in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_PERIOD ||
      code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_FORWARD_DEL ||
      code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_SPACE || code == KeyEvent.KEYCODE_TAB
  /** Returns true if the key event was used. */
  fun onKeyEvent(event: KeyEvent, inEditField: Boolean): Boolean {
    val prefs = SharedPreferencesUtils.getSharedPreferences(service)
    val note = StringBuilder()
    if (comboPreHandle(event, prefs, inEditField)) return true
    if (licenseBlocked(event, prefs)) return false
    if (helpPreHandle(event, prefs)) return true
    if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
      lastVolumeKey = android.os.SystemClock.uptimeMillis()
    }
    if (event.action == KeyEvent.ACTION_DOWN) com.google.android.accessibility.talkback.nikafocus.NikaV129Actions.keyPressed()
    // nika-keypass: a new press starts clean; the repeats and the release of a press that went to the app go there too.
    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
      nikaPassedDown.remove(event.keyCode)
    } else if (event.keyCode in nikaPassedDown) {
      if (event.action == KeyEvent.ACTION_UP) nikaPassedDown.remove(event.keyCode)
      return false
    }
    val used = handle(event, inEditField, prefs, note)
    if (event.action == KeyEvent.ACTION_DOWN && !used) nikaPassedDown.add(event.keyCode)
    // nika-keylog
    if (
      event.action == KeyEvent.ACTION_DOWN &&
        event.repeatCount == 0 &&
        event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
        event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
        (used || note.contains("text field"))
    ) {
      com.google.android.accessibility.utils.NikaDiag.log(
        "key",
        KeyEvent.keyCodeToString(event.keyCode) + ", text field: " + inEditField + ", keyboard typing: " + com.google.android.accessibility.talkback.macros.NikaT9Ime.typing + ", " + (if (used) "used" else "passed on") + " (" + note + ")",
      )
    }
    if (
      event.action == KeyEvent.ACTION_DOWN &&
        event.repeatCount == 0 &&
        (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
    ) {
      com.google.android.accessibility.utils.NikaDiag.log(
        "key",
        KeyEvent.keyCodeToString(event.keyCode) + ", locked: " + isLocked() + ", " + (if (used) "used" else "passed on") + " (" + note + ")",
      )
    }
    if (
      event.action == KeyEvent.ACTION_DOWN &&
        event.repeatCount == 0 &&
        (prefs.getBoolean(PREF_DEBUG, false) || userPrefs()?.getBoolean(PREF_DEBUG, false) == true)
    ) {
      val text =
        KeyEvent.keyCodeToString(event.keyCode).removePrefix("KEYCODE_") +
          ": " +
          (if (used) "used" else "passed on") +
          " (" +
          note +
          ")"
      Log.d(TAG, text)
      Toast.makeText(service, text, Toast.LENGTH_SHORT).show()
    }
    return used
  }

  private fun handle(
    event: KeyEvent,
    inEditField: Boolean,
    prefs: SharedPreferences,
    note: StringBuilder,
  ): Boolean {
    if (capturing) {
      note.append("waiting for a key to assign")
      return false
    }
    val code = event.keyCode
    // The volume keys do not depend on the common switch: their actions are set on their own screen.
    val isVolume = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
    if (!isVolume && !prefs.getBoolean(PREF_ENABLED, true)) {
      note.append("key actions are off")
      return false
    }
    val slot = slotFor(prefs, code)
    if (slot == null) {
      note.append("no settings for this key")
      return false
    }
    note.append(slot)
    val isArrow = code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
    if (isArrow && !prefs.getBoolean(PREF_ARROWS, false)) {
      note.append(", arrows are off")
      return false
    }
    if (!isVolume) {
      if ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || ((com.google.android.accessibility.talkback.macros.NikaT9Ime.typing || (inEditField && prefs.getBoolean(PREF_SKIP_EDIT, true))))))))))))))))))))))))))))))))))) && com.google.android.accessibility.talkback.nikafocus.NikaV129Actions.editActive(service)) && nikaTypingKey(code))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))))) {
        note.append(", text field")
        return false
      }
      if (event.isShiftPressed) {
        note.append(", Shift")
        return false
      }
      if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
        note.append(", modifier key")
        return false
      }
    }
    val actions = actionsFor(prefs, slot, isVolume)
    nikaPassApply(actions, code, isVolume, prefs, note)?.let { return it }
    val hasTap1 = actions[0] != UNASSIGNED
    val hasHold = actions[1] != UNASSIGNED
    val hasTap2 = actions[2] != UNASSIGNED
    val hasTap3 = actions[3] != UNASSIGNED
    note.append(": ").append(actions.joinToString(" / "))
    if (!hasTap1 && !hasHold && !hasTap2 && !hasTap3) {
      return false
    }
    val holdMs = prefs.getString(PREF_HOLD_MS, "500")?.toLongOrNull() ?: 500L
    val multiMs = prefs.getString(PREF_MULTI_MS, "350")?.toLongOrNull() ?: 350L
    val state = states.getOrPut(code) { State() }

    if (event.action == KeyEvent.ACTION_DOWN) {
      if (event.repeatCount > 0) {
        return true
      }
      val debounce = prefs.getString(PREF_DEBOUNCE_MS, "100")?.toLongOrNull() ?: 100L
      val nowDown = android.os.SystemClock.uptimeMillis()
      if (debounce > 0 && nowDown - state.lastDownAt < debounce) {
        state.ignoreUp = true
        return true
      }
      state.lastDownAt = nowDown
      state.ignoreUp = false
      state.down = true
      state.held = false
      state.tapTask?.let { handler.removeCallbacks(it) }
      state.tapTask = null
      state.holdTask?.let { handler.removeCallbacks(it) }
      state.holdTask = null
      if (hasHold) {
        val task = Runnable {
          if (state.down) {
            state.held = true
            state.taps = 0
            perform(actions[1])
          }
        }
        state.holdTask = task
        handler.postDelayed(task, holdMs)
      }
      return true
    }
    if (event.action == KeyEvent.ACTION_UP) {
      state.holdTask?.let { handler.removeCallbacks(it) }
      state.holdTask = null
      if (state.ignoreUp) {
        state.ignoreUp = false
        return true
      }
      if (!state.down) {
        return true
      }
      state.down = false
      if (state.held) {
        state.held = false
        return true
      }
      state.taps++
      val maxTaps =
        when {
          hasTap3 -> 3
          hasTap2 -> 2
          else -> 1
        }
      if (state.taps >= maxTaps) {
        fire(state, actions, code)
      } else {
        val task = Runnable { fire(state, actions, code) }
        state.tapTask = task
        handler.postDelayed(task, multiMs)
      }
      return true
    }
    return false
  }

  private fun fire(state: State, actions: Array<String>, code: Int) {
    val via = viaVolume
    viaVolume = false
    val count = state.taps.coerceIn(1, 3)
    state.taps = 0
    state.tapTask = null
    val action =
      when (count) {
        1 -> actions[0]
        2 -> actions[2]
        else -> actions[3]
      }
    if (action != UNASSIGNED) {
      perform(action)
      if (via) {
        // The presses already changed the volume: put it back.
        ignoreVolumeUntil = android.os.SystemClock.uptimeMillis() + 600
        try {
          service.getSystemService(AudioManager::class.java)?.setStreamVolume(viaType, viaBase, 0)
        } catch (e: RuntimeException) {
          // skip
        }
      }
    } else if (count == 1 && !via) {
      fallback(code)
    }
  }

  // nika-keypass-app (SmartKey 103): the keys for the apps of the list (Nika Playstream).
  private fun nikaKeyName(code: Int): String = when (code) {
    KeyEvent.KEYCODE_STAR -> "*"
    KeyEvent.KEYCODE_POUND -> "#"
    else -> (code - KeyEvent.KEYCODE_0).toString()
  }
  private fun nikaPassApp(prefs: SharedPreferences, code: Int): String? {
    if (code !in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_POUND) return null
    val apps = (prefs.getString("nika_keypass_apps", "ua.nika.playstream") ?: "")
      .split(",", ";", " ").map { it.trim() }.filter { it.isNotEmpty() }
    if (apps.isEmpty()) return null
    val pkg = try { service.rootInActiveWindow?.packageName?.toString() } catch (e: Throwable) { null } ?: return null
    if (pkg !in apps) return null
    val keep = prefs.getString("nika_keypass_keep", "") ?: ""
    if (keep.split(",", ";", " ").map { it.trim() }.contains(nikaKeyName(code))) return null
    return pkg
  }
  /** null - as usual; false - the whole key goes to the app; the actions may get the forwarding instead of the single press. */
  private fun nikaPassApply(actions: Array<String>, code: Int, isVolume: Boolean, prefs: SharedPreferences, note: StringBuilder): Boolean? {
    if (isVolume) return null
    val pkg = nikaPassApp(prefs, code) ?: return null
    val hold = actions[1] != UNASSIGNED
    val multi = actions[2] != UNASSIGNED || actions[3] != UNASSIGNED
    if (!hold && !multi) {
      note.append(", the key goes to ").append(pkg)
      return false
    }
    actions[0] = "nika_fwd_tap:" + code + ":" + pkg
    if (!hold) actions[1] = "nika_fwd_hold:" + code + ":" + pkg
    note.append(", the single press goes to ").append(pkg)
    return null
  }
  private fun nikaForward(action: String) {
    try {
      val p = action.split(":")
      val i = android.content.Intent(p[2] + ".KEY").setPackage(p[2])
        .putExtra("key", p[1].toInt()).putExtra("hold", p[0] == "nika_fwd_hold")
      service.sendBroadcast(i)
      com.google.android.accessibility.utils.NikaDiag.log("key", "sent to " + p[2] + ": " + action)
    } catch (e: Throwable) {
      com.google.android.accessibility.utils.NikaDiag.log("key", "forward failed: " + e)
    }
  }

  private fun perform(action: String) {
    if (action.startsWith("nika_fwd_")) { nikaForward(action); return }
    service.performNikaKeyAction(action)
  }

  /** A short press of a volume key with no action of its own still changes the volume. */
  private fun fallback(code: Int) {
    val direction =
      when (code) {
        KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
        KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
        else -> return
      }
    service
      .getSystemService(AudioManager::class.java)
      ?.adjustSuggestedStreamVolume(
        direction,
        AudioManager.USE_DEFAULT_STREAM_TYPE,
        if (com.google.android.accessibility.utils.SharedPreferencesUtils.getSharedPreferences(service)
            .getBoolean("nika_vol_hide_panel", false)
        ) 0 else AudioManager.FLAG_SHOW_UI,
      )
  }
}
