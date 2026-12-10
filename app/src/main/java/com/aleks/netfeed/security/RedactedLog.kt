package com.aleks.netfeed.security

import android.util.Log
import com.aleks.netfeed.BuildConfig

object RedactedLog {
    // Включение логов только для Debug-сборок ради безопасности в Release
    @Volatile
    var enableLogging: Boolean = BuildConfig.DEBUG

    fun d(tag: String, message: String) {
        if (enableLogging) Log.d(tag, message)
    }

    fun i(tag: String, message: String) {
        if (enableLogging) Log.i(tag, message)
    }

    fun w(tag: String, message: String) {
        if (enableLogging) Log.w(tag, message)
    }

    fun e(tag: String, message: String, error: Throwable? = null) {
        if (!enableLogging) return
        val detail = error?.let { " [${it.javaClass.simpleName}: ${it.message ?: "Без детализации"}]" }.orEmpty()
        Log.e(tag, "$message$detail", error)
    }

    fun exceptionClass(error: Throwable): String =
        error.javaClass.simpleName.ifBlank { "Exception" }
}
