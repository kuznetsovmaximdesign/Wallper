package com.wallper.live.core

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build

/** Which panel of a book-style foldable a surface is on. Regular phones are [Regular]. */
enum class PanelKind { Regular, Cover, Inner }

object Foldables {

    /**
     * Book-style foldables (Galaxy Z Fold, Honor Magic V, Pixel Fold, OnePlus Open…) have a
     * hinge sensor. Some makers ship the sensor without declaring the system feature, so
     * either one counts.
     */
    fun isFoldable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)) return true
        val sensors = context.getSystemService(SensorManager::class.java) ?: return false
        return runCatching { sensors.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null }.getOrDefault(false)
    }

    /**
     * The inner panel is nearly square (Fold ≈ 9:10, Honor Magic V ≈ 11:12), the cover panel
     * tall and narrow (≈ 9:20), so the aspect ratio tells them apart in any orientation.
     */
    fun classify(width: Int, height: Int, foldable: Boolean): PanelKind {
        if (!foldable || width <= 0 || height <= 0) return PanelKind.Regular
        val ratio = minOf(width, height).toFloat() / maxOf(width, height)
        return if (ratio >= INNER_MIN_RATIO) PanelKind.Inner else PanelKind.Cover
    }

    /**
     * Which side of the crease swings when a book-style foldable opens, in GL space across
     * the crease (-1: left or bottom, 1: right or top), for a display [rotation]
     * (Surface.ROTATION_*).
     *
     * Galaxy Z Fold, Honor Magic V, Pixel Fold and OnePlus Open all open like a book: the
     * leaf carrying the cover screen swings out to the left while the half with the
     * cameras stays in the hand. Rotated, that leaf follows the natural left edge: to the
     * bottom at 90°, the right at 180° and the top at 270°.
     */
    fun movingSide(rotation: Int): Float = when (rotation) {
        ROTATION_180, ROTATION_270 -> 1f
        else -> -1f
    }

    private const val ROTATION_180 = 2 // Surface.ROTATION_180
    private const val ROTATION_270 = 3 // Surface.ROTATION_270
    private const val INNER_MIN_RATIO = 0.7f
}
