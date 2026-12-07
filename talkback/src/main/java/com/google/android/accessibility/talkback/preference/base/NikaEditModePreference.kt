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
 * Nika SmartKey (version 91): when the keys start to go into a text field: "focus" (as soon as the focus is on the field)
 * or "activate" (only after the field is activated with the center key; before that the keys move and act as usual).
 */
class NikaEditModePreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
  private val values = arrayOf("focus", "activate")

  init {
    isPersistent = true
  }

  private fun current(): Int = values.indexOf(getPersistedString("focus")).let { if (it < 0) 0 else it }

  private fun names(): Array<CharSequence> =
    arrayOf(
      context.getString(R.string.nika_editmode_focus),
      context.getString(R.string.nika_editmode_activate),
    )

  override fun getSummary(): CharSequence = names()[current()]

  override fun onClick() {
    AlertDialog.Builder(context)
      .setTitle(R.string.nika_editmode_title)
      .setSingleChoiceItems(names(), current()) { dialog, which ->
        persistString(values[which])
        notifyChanged()
        dialog.dismiss()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
