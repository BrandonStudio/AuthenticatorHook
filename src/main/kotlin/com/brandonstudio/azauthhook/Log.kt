package com.brandonstudio.azauthhook

import android.util.Log as AndroidLog
import de.robv.android.xposed.XposedBridge

const val TAG = "AzAuthHook"

fun log(msg: String) {
    // Also write to logcat so `adb logcat -s AzAuthHook` works without opening LSPosed Manager.
    try {
        AndroidLog.i(TAG, msg)
    } catch (_: Throwable) {
    }
    try {
        XposedBridge.log(msg)
    } catch (_: Throwable) {
        // XposedBridge may not be initialized at certain stages
    }
}
