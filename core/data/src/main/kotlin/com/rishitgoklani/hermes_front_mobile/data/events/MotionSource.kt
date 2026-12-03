package com.rishitgoklani.hermes_front_mobile.data.events

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.view.Display
import android.view.Surface
import com.rishitgoklani.hermes_front_mobile.domain.sense.AccelSample
import com.rishitgoklani.hermes_front_mobile.domain.sense.GyroSample
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionKind
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionLog
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionPipeline
import com.rishitgoklani.hermes_front_mobile.domain.sense.MotionSensors
import com.rishitgoklani.hermes_front_mobile.domain.sense.Sway
import com.rishitgoklani.hermes_front_mobile.domain.sense.SwayTracker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Feeds the accelerometer (and the gyroscope, where the phone has one) into [MotionPipeline] and [SwayTracker].
 * Fast while the screen is on so the avatar can follow the phone; about 5 Hz with the screen off.
 */
class MotionSource(
    private val context: Context,
    val log: MotionLog = MotionLog(),
    private val pipeline: MotionPipeline = MotionPipeline(),
    private val tracker: SwayTracker = SwayTracker(),
    private val onMotion: (MotionKind) -> Unit,
) : SensorEventListener {
    private val _sway = MutableStateFlow(Sway.Still)
    val sway: StateFlow<Sway> = _sway
    private var started = false
    private var screenOn = true

    private val sensors get() = context.getSystemService(SensorManager::class.java)
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { listen(i.action == Intent.ACTION_SCREEN_ON) }
    }

    fun start() {
        if (started) return
        val accelerometer = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        log.sensors = MotionSensors(accelerometer = accelerometer.type == Sensor.TYPE_ACCELEROMETER, gyroscope = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null)
        started = true
        context.registerReceiver(screenReceiver, IntentFilter().apply { addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF) })
        listen(context.getSystemService(PowerManager::class.java).isInteractive)
    }

    fun stop() {
        if (!started) return
        started = false
        context.unregisterReceiver(screenReceiver)
        sensors.unregisterListener(this)
        _sway.value = Sway.Still
    }

    private fun listen(on: Boolean) {
        screenOn = on
        sensors.unregisterListener(this)
        if (!on) _sway.value = Sway.Still
        val rate = if (on) SensorManager.SENSOR_DELAY_GAME else SensorManager.SENSOR_DELAY_NORMAL
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, rate) }
        // The gyroscope costs more power and only matters while somebody can see the bot.
        if (on) sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(this, it, rate) }
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = System.currentTimeMillis()
        val kind = if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            pipeline.gyro(GyroSample(e.values[0], e.values[1], e.values[2], now))
        } else {
            val sample = AccelSample(e.values[0], e.values[1], e.values[2], now)
            if (screenOn) _sway.value = tracker.feed(sample, rotation())
            pipeline.accel(sample)
        }
        if (kind != null) { log.add(kind, now); onMotion(kind) }
    }

    private fun rotation(): Int = when (context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    override fun onAccuracyChanged(s: Sensor?, a: Int) {}
}
