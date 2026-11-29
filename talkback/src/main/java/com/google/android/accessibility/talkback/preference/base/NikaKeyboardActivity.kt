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

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import com.google.android.accessibility.talkback.R

/**
 * Nika SmartKey: tells whether the keyboard of Nika is in the app and whether the phone knows it,
 * and opens the settings of the keyboards or the list of keyboards to choose from.
 */
class NikaKeyboardActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
    var known = false
    var enabled = false
    var problem = ""
    try {
      for (info in manager.inputMethodList) {
        if (info.packageName == packageName) known = true
      }
      for (info in manager.enabledInputMethodList) {
        if (info.packageName == packageName) enabled = true
      }
    } catch (e: RuntimeException) {
      problem = e.toString()
    }
    var declared = false
    try {
      val services = packageManager.getPackageInfo(packageName, PackageManager.GET_SERVICES).services
      if (services != null) {
        for (service in services) {
          if (service.name.endsWith("NikaT9Ime")) declared = true
        }
      }
    } catch (e: Exception) {
      problem = e.toString()
    }
    val yes = getString(R.string.nika_kb_yes)
    val no = getString(R.string.nika_kb_no)
    val text = StringBuilder()
    text.append(getString(R.string.nika_kb_declared)).append(": ").append(if (declared) yes else no).append('\n')
    text.append(getString(R.string.nika_kb_known)).append(": ").append(if (known) yes else no).append('\n')
    text.append(getString(R.string.nika_kb_on)).append(": ").append(if (enabled) yes else no).append('\n')
    if (problem.isNotEmpty()) text.append(problem).append('\n')
    text.append(getString(R.string.nika_kb_hint))
    AlertDialog.Builder(this)
      .setTitle(R.string.nika_kb_title)
      .setMessage(text.toString())
      .setPositiveButton(R.string.nika_kb_open) { _, _ ->
        try {
          startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        } catch (e: Exception) {
          // the phone has no such screen
        }
      }
      .setNeutralButton(R.string.nika_kb_pick) { _, _ ->
        try {
          manager.showInputMethodPicker()
        } catch (e: Exception) {
          // skip
        }
      }
      .setNegativeButton(android.R.string.cancel, null)
      .setOnDismissListener { finish() }
      .show()
  }
}
