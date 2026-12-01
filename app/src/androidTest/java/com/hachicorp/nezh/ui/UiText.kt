package com.hachicorp.nezh.ui

import androidx.annotation.StringRes
import androidx.test.platform.app.InstrumentationRegistry

/**
 * A UI text as the app shows it on this device (its language), so tests that find nodes by their
 * text work in English and in Spanish alike. The texts of each language are checked in
 * LocalizationTest.
 */
internal fun uiText(@StringRes id: Int, vararg args: Any): String =
    InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)
