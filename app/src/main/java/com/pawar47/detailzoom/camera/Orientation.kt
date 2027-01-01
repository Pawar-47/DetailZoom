package com.pawar47.detailzoom.camera

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Surface

/**
 * Pure orientation maths shared by the preview, tap/tracking coordinates and the saved outputs.
 *
 * Camera2 sensor rasters are delivered in sensor orientation. For a back-facing camera the
 * clockwise rotation needed to make the raster upright in the current UI orientation is
 * (sensorOrientation - displayRotation + 360) % 360. A TextureView already receives the camera
 * buffer with its natural-orientation transform applied, so the preview must not apply the sensor
 * rotation a second time (that made the preview upside down on 90/270-degree sensors).
 */
object Orientation {
    fun displayRotationDegrees(context: Context): Int {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return 0
        val rotation = try {
            dm.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        } catch (e: Exception) {
            Surface.ROTATION_0
        }
        return when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    fun normalizeDegrees(degrees: Int): Int = ((degrees % 360) + 360) % 360

    fun outputRotationDegrees(sensorOrientation: Int, displayRotationDeg: Int): Int =
        normalizeDegrees(sensorOrientation - displayRotationDeg)

    /** Maps an upright (on-screen) normalized point to sensor-raster normalized coordinates. */
    fun uprightToSensorX(nx: Double, ny: Double, rotationDeg: Int): Double = when (normalizeDegrees(rotationDeg)) {
        90 -> ny
        180 -> 1.0 - nx
        270 -> 1.0 - ny
        else -> nx
    }

    fun uprightToSensorY(nx: Double, ny: Double, rotationDeg: Int): Double = when (normalizeDegrees(rotationDeg)) {
        90 -> 1.0 - nx
        180 -> 1.0 - ny
        270 -> nx
        else -> ny
    }

    /**
     * Maps a normalized rect (x0,y0,x1,y1) in sensor-raster axes to upright axes,
     * returned as [left, top, width, height].
     */
    fun sensorRectToUpright(x0: Double, y0: Double, x1: Double, y1: Double, rotationDeg: Int): FloatArray {
        val w = x1 - x0
        val h = y1 - y0
        return when (normalizeDegrees(rotationDeg)) {
            90 -> floatArrayOf((1.0 - y1).toFloat(), x0.toFloat(), h.toFloat(), w.toFloat())
            180 -> floatArrayOf((1.0 - x1).toFloat(), (1.0 - y1).toFloat(), w.toFloat(), h.toFloat())
            270 -> floatArrayOf(y0.toFloat(), (1.0 - x1).toFloat(), h.toFloat(), w.toFloat())
            else -> floatArrayOf(x0.toFloat(), y0.toFloat(), w.toFloat(), h.toFloat())
        }
    }
}
