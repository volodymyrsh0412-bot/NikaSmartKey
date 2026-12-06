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

package com.google.android.accessibility.talkback.preference.base

import android.app.AlertDialog
import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import com.google.android.accessibility.talkback.R

/**
 * Nika SmartKey: how the touch screen is locked. "auto" takes the way of Android 11 and newer when the phone has it;
 * "new" is the full lock (Android 11 and newer only); "old" is the way of Android 8-10 (the swipes are dropped, a double
 * tap can still press the focused element).
 */
class NikaTouchModePreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
  private val values = arrayOf("auto", "new", "old")

  init {
    isPersistent = true
  }

  private fun current(): Int = values.indexOf(getPersistedString("auto")).let { if (it < 0) 0 else it }

  private fun names(): Array<CharSequence> =
    arrayOf(
      context.getString(R.string.nika_touchlock_mode_auto),
      context.getString(R.string.nika_touchlock_mode_new),
      context.getString(R.string.nika_touchlock_mode_old),
    )

  override fun getSummary(): CharSequence = names()[current()]

  override fun onClick() {
    AlertDialog.Builder(context)
      .setTitle(R.string.nika_touchlock_mode_title)
      .setSingleChoiceItems(names(), current()) { dialog, which ->
        persistString(values[which])
        notifyChanged()
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
