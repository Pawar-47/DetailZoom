package com.pawar47.detailzoom.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.max
import kotlin.math.sqrt

data class GyroState(
    val available: Boolean = false,
    val rmsRadPerSec: Float = 0f,
    val stable: Boolean = false,
    val samples: Int = 0,
    val thresholdRadPerSec: Float = 0.06f,
)

/**
 * Measures actual angular hand motion from the gyroscope. Used only for the stability indicator and
 * optional steady-capture wait; never claimed to replace optical stabilisation and never used to
 * align photographs (images are aligned from the frames themselves).
 */
class GyroStabilityMonitor(context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val gyro: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val handler = Handler(Looper.getMainLooper())
    private val samples = ArrayDeque<Pair<Long, Float>>()
    private var threshold = 0.06f
    private var lastPublish = 0L
    private var registered = false

    private val _state = MutableStateFlow(GyroState(available = gyro != null, thresholdRadPerSec = threshold))
    val state: StateFlow<GyroState> = _state

    fun start() {
        if (registered) return
        val s = gyro
        if (s == null || sensorManager == null) {
            _state.value = GyroState(available = false, thresholdRadPerSec = threshold)
            return
        }
        samples.clear()
        sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME, handler)
        registered = true
        _state.value = GyroState(available = true, thresholdRadPerSec = threshold)
    }

    fun stop() {
        if (!registered) return
        sensorManager?.unregisterListener(this)
        registered = false
        samples.clear()
        _state.value = GyroState(available = gyro != null, thresholdRadPerSec = threshold)
    }

    fun setLensEquivalentZoom(equivZoom: Double) {
        threshold = (0.06f / max(1.0, equivZoom)).toFloat().coerceAtLeast(0.012f)
        val cur = _state.value
        _state.value = cur.copy(thresholdRadPerSec = threshold, stable = cur.available && cur.samples > 3 && cur.rmsRadPerSec < threshold)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.values.size < 3) return
        val gx = event.values[0]
        val gy = event.values[1]
        val gz = event.values[2]
        val mag = sqrt(gx * gx + gy * gy + gz * gz)
        val now = SystemClock.elapsedRealtimeNanos()
        samples.addLast(now to mag)
        val cutoff = now - 400_000_000L
        while (samples.isNotEmpty() && samples.first().first < cutoff) samples.removeFirst()
        if (now - lastPublish < 100_000_000L && samples.size > 4) return
        lastPublish = now
        var sumSq = 0.0
        for (s in samples) sumSq += s.second.toDouble() * s.second.toDouble()
        val rms = if (samples.isEmpty()) 0f else sqrt(sumSq / samples.size).toFloat()
        val stable = samples.size >= 5 && rms < threshold
        _state.value = GyroState(
            available = true,
            rmsRadPerSec = rms,
            stable = stable,
            samples = samples.size,
            thresholdRadPerSec = threshold,
        )
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
