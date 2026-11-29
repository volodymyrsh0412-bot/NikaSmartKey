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
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import com.google.android.accessibility.talkback.R
import com.google.android.accessibility.talkback.nikafocus.NikaReadNotifs
import com.google.android.accessibility.talkback.notificationlist.NotificationList
import com.google.android.accessibility.utils.SharedPreferencesUtils

/** Nika: settings of the action "read the notifications". */
class ReadNotifsFragment : TalkbackBaseFragment(R.xml.read_notifs_preferences) {
  override fun getTitle(): CharSequence = getText(R.string.nika_nr_title)

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    super.onCreatePreferences(savedInstanceState, rootKey)
    rebuild()
  }

  override fun onResume() {
    super.onResume()
    rebuild()
  }

  private fun rebuild() {
    val ctx = context ?: return
    val group: PreferenceGroup = preferenceScreen ?: return
    group.removeAll()
    val access = Preference(ctx)
    access.title = getString(R.string.nika_nr_access)
    access.summary =
      getString(if (NotificationList.isAccessGranted(ctx)) R.string.nika_nr_access_on else R.string.nika_nr_access_off)
    access.isPersistent = false
    access.setOnPreferenceClickListener {
      NikaReadNotifs.openAccessScreen(ctx)
      true
    }
    group.addPreference(access)
    switch(group, NikaReadNotifs.PREF_APP, true, R.string.nika_nr_app)
    switch(group, NikaReadNotifs.PREF_TIME, false, R.string.nika_nr_time)
    switch(group, NikaReadNotifs.PREF_TEXT, true, R.string.nika_nr_text)
    switch(group, NikaReadNotifs.PREF_LINKS, false, R.string.nika_nr_links)
    switch(group, NikaReadNotifs.PREF_ONGOING, false, R.string.nika_nr_ongoing)
    val skip = NikaReadNotifs.excluded(ctx)
    val apps = Preference(ctx)
    apps.title = getString(R.string.nika_nr_apps)
    apps.summary = getString(R.string.nika_nr_apps_count, skip.size)
    apps.isPersistent = false
    apps.setOnPreferenceClickListener {
      chooseApps()
      true
    }
    group.addPreference(apps)
  }

  private fun switch(group: PreferenceGroup, key: String, default: Boolean, title: Int) {
    val p = SwitchPreferenceCompat(group.context)
    p.key = key
    p.setTitle(title)
    p.setDefaultValue(default)
    p.isIconSpaceReserved = false
    group.addPreference(p)
    p.isChecked = SharedPreferencesUtils.getSharedPreferences(group.context).getBoolean(key, default)
  }

  /** The apps that have notifications now, to be switched off or on. */
  private fun chooseApps() {
    val act = activity ?: return
    val ctx = context ?: return
    val skip = NikaReadNotifs.excluded(ctx)
    val seen = LinkedHashMap<String, String>()
    for (item in NotificationList.items(ctx)) {
      for (e in item.entries) seen[e.notification.packageName] = e.appName.toString()
    }
    for (p in skip) if (!seen.containsKey(p)) seen[p] = p
    if (seen.isEmpty()) {
      android.widget.Toast.makeText(ctx, R.string.nika_nr_none, android.widget.Toast.LENGTH_SHORT).show()
      return
    }
    val pkgs = seen.keys.toList()
    val names = pkgs.map { seen[it] ?: it }.toTypedArray()
    val checked = BooleanArray(pkgs.size) { skip.contains(pkgs[it]) }
    AlertDialog.Builder(act)
      .setTitle(R.string.nika_nr_apps)
      .setMultiChoiceItems(names, checked) { _, which, on -> checked[which] = on }
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val result = HashSet<String>()
        for (i in pkgs.indices) if (checked[i]) result.add(pkgs[i])
        NikaReadNotifs.saveExcluded(ctx, result)
        rebuild()
      }
      .setNegativeButton(android.R.string.cancel, null)
      .show()
  }
}
