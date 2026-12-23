package com.dummy.home

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.view.Surface
import android.view.WindowManager

// Live position (GPS and network) and the direction the tablet faces (compass), pushed to the page.
class Geo(private val ctx: Context, private val js: (String) -> Unit) : LocationListener, SensorEventListener {
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var on = false
    private var compass = false
    private var last: Location? = null
    private var head = -999f
    private var sent = 0L

    private fun allowed(): Boolean {
        val g = android.content.pm.PackageManager.PERMISSION_GRANTED
        return ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == g || ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == g
    }

    fun start() {
        if (on || !allowed()) return
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try { if (lm.allProviders.contains(p)) { lm.requestLocationUpdates(p, 4000L, 4f, this, Looper.getMainLooper()); on = true } } catch (e: Exception) { }
        }
    }

    fun resume() {
        start()
        if (compass) return
        val s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        compass = sm.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
    }

    fun pause() { if (compass) { sm.unregisterListener(this); compass = false } }

    fun stop() { pause(); if (on) { try { lm.removeUpdates(this) } catch (e: Exception) { }; on = false } }

    override fun onLocationChanged(l: Location) {
        val b = last
        // a rough network fix never replaces a fresh, sharper GPS one
        if (b != null && l.accuracy > b.accuracy * 2 && l.time - b.time < 20000) return
        last = l
        js("window.dummyLoc&&dummyLoc(" + l.latitude + "," + l.longitude + "," + l.accuracy.toInt() + "," + (if (l.hasBearing()) l.bearing.toInt() else -1) + "," + (if (l.hasSpeed()) l.speed else 0f) + ")")
    }

    @Deprecated("needed on old Android") override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) { }
    override fun onProviderEnabled(provider: String) { }
    override fun onProviderDisabled(provider: String) { }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { }

    override fun onSensorChanged(e: SensorEvent) {
        val now = System.currentTimeMillis()
        if (now - sent < 100) return
        val r = FloatArray(9); val o = FloatArray(3); val m = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, e.values)
        @Suppress("DEPRECATION")
        val rot = (ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
        val (x, y) = when (rot) {
            Surface.ROTATION_90 -> Pair(SensorManager.AXIS_Y, SensorManager.AXIS_MINUS_X)
            Surface.ROTATION_180 -> Pair(SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Y)
            Surface.ROTATION_270 -> Pair(SensorManager.AXIS_MINUS_Y, SensorManager.AXIS_X)
            else -> Pair(SensorManager.AXIS_X, SensorManager.AXIS_Y)
        }
        SensorManager.remapCoordinateSystem(r, x, y, m)
        SensorManager.getOrientation(m, o)
        var deg = Math.toDegrees(o[0].toDouble()).toFloat()
        last?.let { l -> deg += GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), now).declination }
        deg = (deg + 360f) % 360f
        if (Math.abs((deg - head + 540f) % 360f - 180f) < 2f) return
        head = deg; sent = now
        js("window.dummyHeading&&dummyHeading(" + deg.toInt() + ")")
    }
}
