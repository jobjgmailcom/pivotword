package io.github.lbruegg.pivotword

import android.content.Context
import android.content.SharedPreferences

private const val KEY_APPS = "apps"

fun readerPrefs(context: Context): SharedPreferences =
    context.getSharedPreferences("reader", Context.MODE_PRIVATE)

/** Paketnamen der Apps, in denen die Blase erscheinen und Text gelesen werden darf. */
var SharedPreferences.readableApps: Set<String>
    get() = getStringSet(KEY_APPS, null).orEmpty().toSet()
    set(value) = edit().putStringSet(KEY_APPS, value).apply()
