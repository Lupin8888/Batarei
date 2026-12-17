package com.example.gauges

import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.os.Bundle
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Minimal visible host that attaches a real [AppWidgetHostView] for instrumentation evidence.
 * Not a launcher / One UI homescreen.
 */
class WidgetHostTestActivity : Activity() {
    lateinit var container: FrameLayout
        private set
    lateinit var host: AppWidgetHost
        private set
    var hostView: AppWidgetHostView? = null
        private set
    var boundAppWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        container = FrameLayout(this).also {
            it.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            it.setBackgroundColor(0xFF202020.toInt())
            setContentView(it)
        }
        host = AppWidgetHost(this, HOST_ID)
    }

    override fun onStart() {
        super.onStart()
        try {
            host.startListening()
        } catch (_: Exception) {
        }
    }

    override fun onStop() {
        // stopListening is attempted from the instrumented tearDown on a timed daemon
        // thread — never from here. On API 29 emulator binders it can block forever
        // (no exception) and stall connectedDebugAndroidTest after a real host PASS.
        super.onStop()
    }

    fun attachBoundWidget(appWidgetId: Int, info: AppWidgetProviderInfo, widthPx: Int, heightPx: Int) {
        try {
            hostView?.let { container.removeView(it) }
        } catch (_: Exception) {
        }
        boundAppWidgetId = appWidgetId
        val view = host.createView(this, appWidgetId, info)
        view.setAppWidget(appWidgetId, info)
        val lp = FrameLayout.LayoutParams(widthPx, heightPx)
        container.addView(view, lp)
        hostView = view
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(widthPx, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(heightPx, android.view.View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, widthPx, heightPx)
    }

    fun clearBoundWidget() {
        // View detach only — never deleteAppWidgetId here (API 29 emulator binder hang).
        try {
            hostView?.let { container.removeView(it) }
        } catch (_: Exception) {
        }
        hostView = null
        boundAppWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    }

    companion object {
        const val HOST_ID = 0xBA77
    }
}
