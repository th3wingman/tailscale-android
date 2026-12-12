// Copyright (c) Tailscale Inc & AUTHORS
// SPDX-License-Identifier: BSD-3-Clause

package com.tailscale.ipn.ui.util

import android.content.Context
import android.content.SharedPreferences
import com.tailscale.ipn.UninitializedApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Device-local display preferences. These only affect this app's UI and are not
// synced to tailscaled or the control plane.
object UiSettings {
  private const val PREFS_NAME = "ui_settings"
  private const val KEY_SHOW_SERVICES = "showServices"
  private const val KEY_FONT_SCALE = "fontScale"
  private const val KEY_SSH_USER_PREFIX = "sshUser:"
  private const val KEY_SSH_USER_LAST = "sshUserLast"

  const val DEFAULT_FONT_SCALE = 1.0f
  const val MIN_FONT_SCALE = 0.8f
  const val MAX_FONT_SCALE = 1.6f
  // Slider stops between MIN and MAX in 10% increments (0.8, 0.9, ... 1.6).
  const val FONT_SCALE_STEPS = 7

  private val prefs: SharedPreferences by lazy {
    UninitializedApp.get().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
  }

  private val _showServices by lazy { MutableStateFlow(prefs.getBoolean(KEY_SHOW_SERVICES, false)) }
  val showServices: StateFlow<Boolean>
    get() = _showServices

  private val _fontScale by lazy {
    MutableStateFlow(clampFontScale(prefs.getFloat(KEY_FONT_SCALE, DEFAULT_FONT_SCALE)))
  }
  // Multiplier applied on top of the system font scale.
  val fontScale: StateFlow<Float>
    get() = _fontScale

  fun setShowServices(show: Boolean) {
    _showServices.value = show
    prefs.edit().putBoolean(KEY_SHOW_SERVICES, show).apply()
  }

  fun setFontScale(scale: Float) {
    val clamped = clampFontScale(scale)
    _fontScale.value = clamped
    prefs.edit().putFloat(KEY_FONT_SCALE, clamped).apply()
  }

  // User name last used to SSH to host, falling back to the last one used for any host.
  fun sshUser(host: String): String =
      prefs.getString(KEY_SSH_USER_PREFIX + host, null) ?: prefs.getString(KEY_SSH_USER_LAST, "")!!

  fun setSshUser(host: String, user: String) {
    prefs
        .edit()
        .putString(KEY_SSH_USER_PREFIX + host, user)
        .putString(KEY_SSH_USER_LAST, user)
        .apply()
  }

  fun clampFontScale(scale: Float): Float =
      if (scale.isNaN()) DEFAULT_FONT_SCALE else scale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)
}
