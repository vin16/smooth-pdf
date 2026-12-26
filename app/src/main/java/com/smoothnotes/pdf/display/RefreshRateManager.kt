package com.smoothnotes.pdf.display

import android.app.Activity
import android.os.Build
import android.view.Choreographer
import android.view.Surface
import android.view.WindowManager

/**
 * Forces Android tablets with Adaptive / LTPO displays to stay locked at their
 * highest supported refresh rate (e.g., 120Hz or 144Hz) instead of throttling
 * back down to 60Hz during static PDF reading or stylus writing.
 */
object RefreshRateManager {

    data class DisplayRefreshInfo(
        val activeHz: Float,
        val maxSupportedHz: Float,
        val requestedModeId: Int
    )

    /**
     * Finds the highest refresh-rate Display.Mode matching the current physical
     * resolution and locks it on the Activity window.
     */
    fun lockHighestRefreshRate(activity: Activity): DisplayRefreshInfo {
        val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            activity.display
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay
        } ?: return DisplayRefreshInfo(60f, 60f, 0)

        val currentMode = display.mode
        val supportedModes = display.supportedModes

        // Pick highest Hz mode at the current native resolution so display doesn't rescale
        val bestMode = supportedModes
            .filter {
                it.physicalWidth == currentMode.physicalWidth &&
                    it.physicalHeight == currentMode.physicalHeight
            }
            .maxByOrNull { it.refreshRate }
            ?: supportedModes.maxByOrNull { it.refreshRate }
            ?: currentMode

        val params: WindowManager.LayoutParams = activity.window.attributes
        params.preferredDisplayModeId = bestMode.modeId
        params.preferredRefreshRate = bestMode.refreshRate
        activity.window.attributes = params

        return DisplayRefreshInfo(
            activeHz = display.refreshRate,
            maxSupportedHz = bestMode.refreshRate,
            requestedModeId = bestMode.modeId
        )
    }

    /**
     * Explicitly tells SurfaceFlinger to drive the drawing SurfaceView at targetHz
     * (Android 11+ / API 30+).
     */
    fun applySurfaceFrameRate(surface: Surface?, targetHz: Float) {
        if (surface == null || !surface.isValid) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            surface.setFrameRate(
                targetHz,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS
            )
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            surface.setFrameRate(
                targetHz,
                Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE
            )
        }
    }
}

/**
 * Lightweight Choreographer frame monitor so the user can see live rendered FPS
 * vs claimed display Hz right inside the toolbar.
 */
class LiveFpsMonitor(
    private val onFpsUpdated: (Int) -> Unit
) : Choreographer.FrameCallback {

    private var frameCount = 0
    private var lastSampleNanos = 0L
    private var running = false

    fun start() {
        if (running) return
        running = true
        frameCount = 0
        lastSampleNanos = System.nanoTime()
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        frameCount++
        val elapsedNanos = frameTimeNanos - lastSampleNanos
        if (elapsedNanos >= 500_000_000L) { // Update every 0.5s
            val fps = ((frameCount * 1_000_000_000L) / elapsedNanos).toInt()
            onFpsUpdated(fps)
            frameCount = 0
            lastSampleNanos = frameTimeNanos
        }
        Choreographer.getInstance().postFrameCallback(this)
    }
}
