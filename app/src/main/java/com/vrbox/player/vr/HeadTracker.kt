package com.vrbox.player.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import android.view.Surface
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Gyroscope head tracking.
 *
 * Uses Android's fused rotation-vector sensor (gyroscope + accelerometer + magnetometer, sampled
 * at the fastest rate the phone allows). Produces:
 *  - view:        world -> eye rotation (look around the 360 scene)
 *  - cameraToWorld: eye -> world (used to turn hand / gaze rays into world rays)
 *
 * Axis conventions:
 *  - Android world: X east, Y north, Z up.
 *  - GL world: X right, Y up, Z back (camera looks along -Z).
 *  - The phone is in landscape inside the box. The display rotation decides which device axis
 *    is "up" for the viewer (top of phone on the left for ROTATION_90, on the right for 270).
 */
class HeadTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var rotationSensor: Sensor? = null

    private val rotation = FloatArray(9)          // device -> Android world
    private var hasRotation = false

    private val base = FloatArray(16)             // device -> camera axes (landscape remap)
    private val worldToGl = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 0f, -1f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f
    )
    private val rotGl = FloatArray(16)
    private val rawCamToWorld = FloatArray(16)
    private val recenterRot = FloatArray(16)      // rotation about GL Y
    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)
    private val tmpC = FloatArray(16)

    private var recenterYaw = 0f                  // radians

    private val viewMatrix = FloatArray(16)
    private val camToWorld = FloatArray(16)
    private val forward = floatArrayOf(0f, 0f, -1f)

    @Volatile var sensorAvailable = false
        private set

    init {
        Matrix.setIdentityM(viewMatrix, 0)
        Matrix.setIdentityM(camToWorld, 0)
        Matrix.setIdentityM(recenterRot, 0)
        Matrix.setIdentityM(base, 0)
        Matrix.setIdentityM(rawCamToWorld, 0)
    }

    fun start(displayRotation: Int) {
        setDisplayRotation(displayRotation)
        val sm = sensorManager
        rotationSensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            ?: sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
        if (rotationSensor == null) {
            sensorAvailable = false
            return
        }
        sensorAvailable = true
        hasRotation = false
        recenterYaw = 0f
        Matrix.setIdentityM(recenterRot, 0)
        sm.registerListener(this, rotationSensor, SensorManager.SENSOR_DELAY_FASTEST)
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    fun setDisplayRotation(displayRotation: Int) {
        // Columns are the camera axes (right, up, back) expressed in device coordinates.
        when (displayRotation) {
            Surface.ROTATION_90 -> { // top of the phone on the left
                base[0] = 0f; base[1] = -1f; base[2] = 0f
                base[4] = 1f; base[5] = 0f; base[6] = 0f
                base[8] = 0f; base[9] = 0f; base[10] = 1f
            }
            Surface.ROTATION_270 -> { // top of the phone on the right
                base[0] = 0f; base[1] = 1f; base[2] = 0f
                base[4] = -1f; base[5] = 0f; base[6] = 0f
                base[8] = 0f; base[9] = 0f; base[10] = 1f
            }
            else -> Matrix.setIdentityM(base, 0)
        }
    }

    /** Makes the current viewing direction the centre of the scene (yaw only). */
    fun recenter() {
        if (!hasRotation) {
            recenterYaw = 0f
            Matrix.setIdentityM(recenterRot, 0)
            return
        }
        // Forward = cameraToWorld * (0,0,-1) = -third column.
        val fx = -rawCamToWorld[8]
        val fz = -rawCamToWorld[10]
        recenterYaw = atan2(fx, -fz)
        updateMatrices()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR && event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rotation, event.values)
        hasRotation = true
        updateMatrices()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun updateMatrices() {
        // rot matrix (column-major) from row-major rotation[9] (device -> Android world)
        rotGl[0] = rotation[0]; rotGl[1] = rotation[3]; rotGl[2] = rotation[6]; rotGl[3] = 0f
        rotGl[4] = rotation[1]; rotGl[5] = rotation[4]; rotGl[6] = rotation[7]; rotGl[7] = 0f
        rotGl[8] = rotation[2]; rotGl[9] = rotation[5]; rotGl[10] = rotation[8]; rotGl[11] = 0f
        rotGl[12] = 0f; rotGl[13] = 0f; rotGl[14] = 0f; rotGl[15] = 1f

        // rawCamToWorld = worldToGl * rotGl * base
        Matrix.multiplyMM(tmpA, 0, worldToGl, 0, rotGl, 0)
        Matrix.multiplyMM(rawCamToWorld, 0, tmpA, 0, base, 0)

        // camToWorld = RotY(recenterYaw) * rawCamToWorld. RotY(yaw0) turns the forward vector
        // computed at recenter time exactly onto -Z (the centre of the scene).
        val c = kotlin.math.cos(recenterYaw)
        val s = kotlin.math.sin(recenterYaw)
        Matrix.setIdentityM(tmpB, 0)
        tmpB[0] = c; tmpB[2] = -s
        tmpB[8] = s; tmpB[10] = c
        Matrix.multiplyMM(tmpC, 0, tmpB, 0, rawCamToWorld, 0)
        synchronized(this) {
            System.arraycopy(tmpC, 0, camToWorld, 0, 16)
            Matrix.transposeM(viewMatrix, 0, camToWorld, 0)
            forward[0] = -camToWorld[8]
            forward[1] = -camToWorld[9]
            forward[2] = -camToWorld[10]
        }
    }

    /** World -> eye rotation. Copy, safe to use on the GL thread. */
    fun view(): FloatArray = synchronized(this) { viewMatrix.copyOf() }

    /** Eye -> world rotation. */
    fun cameraToWorld(): FloatArray = synchronized(this) { camToWorld.copyOf() }

    /** Gaze direction in world space (unit vector). */
    fun forwardWorld(): FloatArray = synchronized(this) { forward.copyOf() }

    /** Right vector in world space (unit vector). */
    fun rightWorld(): FloatArray = synchronized(this) {
        floatArrayOf(camToWorld[0], camToWorld[1], camToWorld[2])
    }

    /** Up vector in world space (unit vector). */
    fun upWorld(): FloatArray = synchronized(this) {
        floatArrayOf(camToWorld[4], camToWorld[5], camToWorld[6])
    }

    /** Normalised forward vector for testing. */
    fun forwardLength(): Float = sqrt(forward[0] * forward[0] + forward[1] * forward[1] + forward[2] * forward[2])
}
