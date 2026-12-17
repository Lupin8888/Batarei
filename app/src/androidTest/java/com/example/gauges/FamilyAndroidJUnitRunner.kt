package com.example.gauges

import android.os.Bundle
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner

/**
 * Connected suite must not stall in [waitForActivitiesToComplete] after a real
 * [AppWidgetHost.startListening] host-view gate: widget binder traffic keeps the
 * main looper non-idle on API 29 emulator, so the default MonitoringInstrumentation
 * finish path never returns (CI sees Tests 3/4 + exit 124 despite evidence PASS).
 */
class FamilyAndroidJUnitRunner : AndroidJUnitRunner() {
    override fun waitForActivitiesToComplete() {
        Log.i(TAG, "skip waitForActivitiesToComplete (AppWidgetHost may keep looper busy)")
    }

    override fun finish(resultCode: Int, results: Bundle?) {
        Log.i(TAG, "finish resultCode=$resultCode")
        super.finish(resultCode, results)
    }

    companion object {
        private const val TAG = "FamilyAndroidJUnitRunner"
    }
}
