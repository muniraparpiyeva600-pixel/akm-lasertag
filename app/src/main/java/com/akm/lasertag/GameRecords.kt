package com.akm.lasertag

import android.content.Context

class GameRecords(context: Context) {
    private val prefs = context.getSharedPreferences("records", Context.MODE_PRIVATE)
    fun best(key: String) = prefs.getInt(key, 0)
    fun submit(key: String, value: Int) { if (value > best(key)) prefs.edit().putInt(key, value).apply() }
}
