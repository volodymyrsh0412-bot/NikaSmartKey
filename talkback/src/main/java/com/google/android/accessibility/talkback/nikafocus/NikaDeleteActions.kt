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

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.TalkBackService
import com.google.android.accessibility.utils.NikaDiag
import com.google.android.accessibility.utils.Performance
import com.google.android.accessibility.utils.output.FeedbackItem
import com.google.android.accessibility.utils.output.SpeechController

/**
 * Nika SmartKey (version 97): deleting in a text field for phones without the Delete key. Four actions for gestures, keys
 * (a press or a hold of any key) and macros: the character before the cursor, the character after it, the word before it,
 * the word after it. A selected text is deleted by any of them. Works with any keyboard: the field gets its new text.
 */
object NikaDeleteActions {
  const val BACK = "nika_del_back"
  const val FWD = "nika_del_fwd"
  const val WORD_BACK = "nika_del_word_back"
  const val WORD_FWD = "nika_del_word_fwd"

  @JvmStatic fun isAction(value: String?): Boolean = value == BACK || value == FWD || value == WORD_BACK || value == WORD_FWD

  private fun say(service: TalkBackService, text: String) {
    try {
      service.speechController.speak(
        text,
        SpeechController.QUEUE_MODE_FLUSH_ALL,
        FeedbackItem.FLAG_NO_HISTORY or FeedbackItem.FLAG_FORCE_FEEDBACK_ALL,
        null,
        Performance.EVENT_ID_UNTRACKED,
      )
    } catch (e: RuntimeException) {
      // skip
    }
  }

  @JvmStatic
  fun perform(service: TalkBackService, value: String): Boolean {
    try {
      run(service, value)
    } catch (e: RuntimeException) {
      NikaDiag.log("delete", value + " failed: " + e)
      say(service, service.getString(R.string.nika_del_fail))
    }
    return true
  }

  private fun run(service: TalkBackService, value: String) {
    val node = NikaSmartEdit.editField(service)
    if (node == null) {
      say(service, service.getString(R.string.nika_del_no_field))
      return
    }
    try {
      node.refresh()
    } catch (e: RuntimeException) {
      // skip
    }
    val text = NikaSmartEdit.realText(node)
    val len = text.length
    var s = node.textSelectionStart
    var e = node.textSelectionEnd
    if (s < 0 || e < 0) {
      s = len
      e = len
    }
    s = s.coerceIn(0, len)
    e = e.coerceIn(0, len)
    if (s > e) {
      val t = s
      s = e
      e = t
    }
    var from = s
    var to = e
    if (s == e) {
      when (value) {
        BACK -> if (s > 0) from = text.offsetByCodePoints(s, -1)
        FWD -> if (s < len) to = text.offsetByCodePoints(s, 1)
        WORD_BACK -> {
          var i = s
          while (i > 0 && text[i - 1].isWhitespace()) i--
          while (i > 0 && !text[i - 1].isWhitespace()) i--
          from = i
        }
        WORD_FWD -> {
          var i = s
          while (i < len && text[i].isWhitespace()) i++
          while (i < len && !text[i].isWhitespace()) i++
          to = i
        }
      }
    }
    if (from >= to) {
      say(service, service.getString(if (value == FWD || value == WORD_FWD) R.string.nika_del_nothing_after else R.string.nika_del_nothing_before))
      return
    }
    val removed = text.substring(from, to)
    val newText = text.substring(0, from) + text.substring(to)
    val args = Bundle()
    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
    if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
      NikaDiag.log("delete", value + ": the field did not take the text")
      say(service, service.getString(R.string.nika_del_fail))
      return
    }
    val sel = Bundle()
    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, from)
    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, from)
    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
    NikaDiag.log("delete", value + ": " + (to - from) + " characters at " + from)
    val spoken =
      when {
        removed == " " -> service.getString(R.string.nika_del_space)
        removed == "\n" -> service.getString(R.string.nika_del_newline)
        removed.isBlank() -> service.getString(R.string.nika_del_space)
        removed.length > 60 -> removed.substring(0, 60) + "…"
        else -> removed
      }
    say(service, service.getString(R.string.nika_del_said, spoken))
  }
}
