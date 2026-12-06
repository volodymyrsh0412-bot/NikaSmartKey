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

/** Nika: how the locked touch screen says that it does not work: the voice, the sound or both. */
class NikaTouchSignalPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
  private val values = arrayOf("voice", "sound", "both")

  init {
    isPersistent = true
  }

  private fun current(): Int = values.indexOf(getPersistedString("both")).let { if (it < 0) 2 else it }

  private fun names(): Array<CharSequence> =
    arrayOf(
      context.getString(R.string.nika_touchlock_voice),
      context.getString(R.string.nika_touchlock_sound),
      context.getString(R.string.nika_touchlock_both),
    )

  override fun getSummary(): CharSequence = names()[current()]

  override fun onClick() {
    AlertDialog.Builder(context)
      .setTitle(R.string.nika_touchlock_signal_title)
      .setSingleChoiceItems(names(), current()) { dialog, which ->
        persistString(values[which])
        notifyChanged()
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
