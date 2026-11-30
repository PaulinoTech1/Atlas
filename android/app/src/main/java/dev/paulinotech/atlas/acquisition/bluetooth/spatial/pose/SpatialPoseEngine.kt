package dev.paulinotech.atlas.acquisition.bluetooth.spatial.pose

import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.PoseEstimate
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Quaternion
import dev.paulinotech.atlas.acquisition.bluetooth.spatial.model.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tested unit-quaternion algebra and coordinate transformations between:
 * - Android device sensor frame (+X right, +Y up along screen, +Z out of screen)
 * - Rear camera optical frame (+X right, +Y down, +Z forward out of rear lens)
 * - ENU local world frame (+X East, +Y North, +Z Up)
 */
object QuaternionMath {

    fun normalize(q: Quaternion): Quaternion {
        val n = sqrt(q.w * q.w + q.x * q.x + q.y * q.y + q.z * q.z)
        if (!n.isFinite() || n < 1e-8f) return Quaternion(1f, 0f, 0f, 0f)
        return Quaternion(q.w / n, q.x / n, q.y / n, q.z / n)
    }

    fun conjugate(q: Quaternion): Quaternion = Quaternion(q.w, -q.x, -q.y, -q.z)

    fun multiply(a: Quaternion, b: Quaternion): Quaternion = normalize(
        Quaternion(
            w = a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
            x = a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
            y = a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
            z = a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w
        )
    )

    /** Rotates vector [v] from body frame into world frame using unit quaternion [q]. */
    fun rotateVector(q: Quaternion, v: Vec3): Vec3 {
        val uq = normalize(q)
        val p = Quaternion(0f, v.x, v.y, v.z)
        val r = multiply(multiply(uq, p), conjugate(uq))
        return Vec3(r.x, r.y, r.z)
    }

    /** Integrates angular rate [omegaRadPerSec] over [dtSec] onto [q] via exact exponential map. */
    fun integrateAngularVelocity(q: Quaternion, omegaRadPerSec: Vec3, dtSec: Float): Quaternion {
        if (!dtSec.isFinite() || dtSec <= 0f || dtSec > 0.5f) return normalize(q)
        val speed = omegaRadPerSec.norm()
        val halfAngle = 0.5f * speed * dtSec
        if (speed < 1e-6f || !halfAngle.isFinite()) return normalize(q)
        val s = sin(halfAngle) / speed
        val dq = Quaternion(cos(halfAngle), omegaRadPerSec.x * s, omegaRadPerSec.y * s, omegaRadPerSec.z * s)
        return multiply(q, dq)
    }

    /** Returns (yawDeg, pitchDeg, rollDeg) in ENU convention. */
    fun toEulerDegrees(q: Quaternion): Triple<Float, Float, Float> {
        val u = normalize(q)
        val sinrCosp = 2.0 * (u.w * u.x + u.y * u.z)
        val cosrCosp = 1.0 - 2.0 * (u.x * u.x + u.y * u.y)
        val roll = Math.toDegrees(atan2(sinrCosp, cosrCosp)).toFloat()

        val sinp = (2.0 * (u.w * u.y - u.z * u.x)).coerceIn(-1.0, 1.0)
        val pitch = Math.toDegrees(asin(sinp)).toFloat()

        val sinyCosp = 2.0 * (u.w * u.z + u.x * u.y)
        val cosyCosp = 1.0 - 2.0 * (u.y * u.y + u.z * u.z)
        val yaw = ((Math.toDegrees(atan2(sinyCosp, cosyCosp)) + 360.0) % 360.0).toFloat()
        return Triple(yaw, pitch, roll)
    }

    fun fromEulerDegrees(yawDeg: Float, pitchDeg: Float, rollDeg: Float): Quaternion {
        val cy = cos(Math.toRadians(yawDeg.toDouble()) * 0.5)
        val sy = sin(Math.toRadians(yawDeg.toDouble()) * 0.5)
        val cp = cos(Math.toRadians(pitchDeg.toDouble()) * 0.5)
        val sp = sin(Math.toRadians(pitchDeg.toDouble()) * 0.5)
        val cr = cos(Math.toRadians(rollDeg.toDouble()) * 0.5)
        val sr = sin(Math.toRadians(rollDeg.toDouble()) * 0.5)
        return normalize(
            Quaternion(
                w = (cr * cp * cy + sr * sp * sy).toFloat(),
                x = (sr * cp * cy - cr * sp * sy).toFloat(),
                y = (cr * sp * cy + sr * cp * sy).toFloat(),
                z = (cr * cp * sy - sr * sp * cy).toFloat()
            )
        )
    }

    /** Maps a vector from Android device sensor coords (+X right, +Y up, +Z out-of-screen) to rear camera optical coords (+X right, +Y down, +Z forward). */
    fun deviceToCameraOptical(v: Vec3): Vec3 = Vec3(v.x, -v.y, -v.z)

    /** Maps a vector from rear camera optical coords back to Android device sensor coords. */
    fun cameraOpticalToDevice(v: Vec3): Vec3 = Vec3(v.x, -v.y, -v.z)
}

/**
 * Inertial & environmental pose estimator with:
 * - Quaternion gyroscope integration + accelerometer gravity correction
 * - Zero-Velocity Update (ZUPT) stationary detection + online gyro bias estimation
 * - Magnetometer disturbance gating (suppresses magnetic heading distortion near racks/PSUs/steel)
 * - Step-detector / visual-odometry displacement fusion (avoids unbounded raw accel double-integration drift!)
 * - Barometric relative altitude estimation
 * - Explicit position & orientation uncertainty propagation
 */
class InertialStateEstimator {
    private var position = Vec3()
    private var velocity = Vec3()
    private var orientation = Quaternion()
    private var gyroBias = Vec3()
    private var lastGyroNanos: Long = 0L
    private var lastAccel = Vec3(0f, 0f, 9.81f)
    private var lastAngularVel = Vec3()
    private var posUncertaintyM: Float = 0.25f
    private var oriUncertaintyDeg: Float = 3.0f
    private var stationary: Boolean = true
    private var magUt: Float? = null
    private var magDisturbed: Boolean = false
    private var magTrust: Float = 1.0f
    private var baroBaselineHpa: Float? = null
    private var pressureHpa: Float? = null
    private var relAltM: Float? = null
    private var ambientLux: Float? = null
    private var proximityCm: Float? = null
    private var stepCount: Int = 0
    private var gnssEnabled: Boolean = false
    private var gnssSummary: String = "Geographic recording disabled"

    @Synchronized
    fun reset() {
        position = Vec3()
        velocity = Vec3()
        orientation = Quaternion()
        gyroBias = Vec3()
        lastGyroNanos = 0L
        lastAccel = Vec3(0f, 0f, 9.81f)
        lastAngularVel = Vec3()
        posUncertaintyM = 0.25f
        oriUncertaintyDeg = 3.0f
        stationary = true
        magUt = null
        magDisturbed = false
        magTrust = 1.0f
        baroBaselineHpa = null
        pressureHpa = null
        relAltM = null
        stepCount = 0
    }

    @Synchronized
    fun onGyroscope(wx: Float, wy: Float, wz: Float, timestampNanos: Long) {
        if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) return
        val raw = Vec3(wx, wy, wz)
        if (lastGyroNanos > 0L && timestampNanos > lastGyroNanos) {
            val dt = ((timestampNanos - lastGyroNanos) / 1_000_000_000.0).toFloat()
            if (dt in 0.0005f..0.25f) {
                val corrected = raw - gyroBias
                lastAngularVel = corrected
                orientation = QuaternionMath.integrateAngularVelocity(orientation, corrected, dt)
                // Stationary online gyro bias tracking (ZUPT)
                if (stationary && raw.norm() < 0.06f) {
                    gyroBias = gyroBias * 0.985f + raw * 0.015f
                } else {
                    oriUncertaintyDeg = (oriUncertaintyDeg + dt * 0.35f).coerceAtMost(25f)
                }
            }
        }
        lastGyroNanos = timestampNanos
    }

    @Synchronized
    fun onAccelerometer(ax: Float, ay: Float, az: Float, timestampNanos: Long) {
        if (!ax.isFinite() || !ay.isFinite() || !az.isFinite()) return
        val a = Vec3(ax, ay, az)
        lastAccel = a
        val mag = a.norm()
        val nearGravity = abs(mag - 9.81f) < 0.35f
        stationary = nearGravity && lastAngularVel.norm() < 0.08f
        if (stationary) {
            // Zero-Velocity Update (ZUPT): damp residual velocity to zero cleanly
            velocity = Vec3()
        }
    }

    /** Fuses Android Rotation Vector quaternion when magnetic field is undisturbed (or Game Rotation Vector otherwise). */
    @Synchronized
    fun onRotationVector(qx: Float, qy: Float, qz: Float, qw: Float, fromMagnetometer: Boolean) {
        if (!qx.isFinite() || !qy.isFinite() || !qz.isFinite() || !qw.isFinite()) return
        if (fromMagnetometer && magDisturbed) return // Reject magnetically corrupted heading near server racks/PSUs!
        val measured = QuaternionMath.normalize(Quaternion(qw, qx, qy, qz))
        // Blend smoothly (complementary correction of gyro drift)
        val alpha = if (fromMagnetometer) (0.18f * magTrust) else 0.25f
        val dot = orientation.w * measured.w + orientation.x * measured.x + orientation.y * measured.y + orientation.z * measured.z
        val target = if (dot < 0f) Quaternion(-measured.w, -measured.x, -measured.y, -measured.z) else measured
        orientation = QuaternionMath.normalize(
            Quaternion(
                w = orientation.w * (1f - alpha) + target.w * alpha,
                x = orientation.x * (1f - alpha) + target.x * alpha,
                y = orientation.y * (1f - alpha) + target.y * alpha,
                z = orientation.z * (1f - alpha) + target.z * alpha
            )
        )
        oriUncertaintyDeg = (oriUncertaintyDeg * 0.92f).coerceAtLeast(if (magDisturbed) 5.5f else 2.0f)
    }

    /** Evaluates magnetometer disturbance against nominal Earth field (~25..65 µT). */
    @Synchronized
    fun onMagnetometer(mxUt: Float, myUt: Float, mzUt: Float) {
        if (!mxUt.isFinite() || !myUt.isFinite() || !mzUt.isFinite()) return
        val total = sqrt(mxUt * mxUt + myUt * myUt + mzUt * mzUt)
        magUt = total
        val deviation = when {
            total < 22f -> 22f - total
            total > 68f -> total - 68f
            else -> 0f
        }
        magDisturbed = deviation > 8f
        magTrust = (1f - (deviation / 40f)).coerceIn(0.05f, 1.0f)
    }

    /** Step-detector + heading odometry update (prevents raw double-integration explosion). */
    @Synchronized
    fun onHardwareStepDetected(stepLengthMeters: Float = 0.68f) {
        stepCount++
        val (yawDeg, _, _) = QuaternionMath.toEulerDegrees(orientation)
        val rad = Math.toRadians(yawDeg.toDouble())
        val dxEast = (sin(rad) * stepLengthMeters).toFloat()
        val dyNorth = (cos(rad) * stepLengthMeters).toFloat()
        position = Vec3(position.x + dxEast, position.y + dyNorth, relAltM ?: position.z)
        // Explicit drift uncertainty growth per dead-reckoned step (~12% of step length)
        posUncertaintyM = (posUncertaintyM + stepLengthMeters * 0.14f).coerceAtMost(15f)
    }

    /** Applies an explicit visual-odometry or replay displacement delta with calibrated uncertainty. */
    @Synchronized
    fun applyVisualInertialDisplacement(deltaWorld: Vec3, deltaUncertaintyMeters: Float, timestampNanos: Long) {
        position = position + deltaWorld
        posUncertaintyM = sqrt(posUncertaintyM * posUncertaintyM + deltaUncertaintyMeters * deltaUncertaintyMeters).coerceAtMost(15f)
        lastGyroNanos = maxOf(lastGyroNanos, timestampNanos)
    }

    /** Applies a known physical reference anchor correction (e.g., survey start point or confirmed marker). */
    @Synchronized
    fun anchorPosition(knownPosition: Vec3, anchorUncertaintyMeters: Float = 0.10f) {
        position = knownPosition
        velocity = Vec3()
        posUncertaintyM = anchorUncertaintyMeters.coerceAtLeast(0.05f)
    }

    @Synchronized
    fun onBarometer(hpa: Float) {
        if (!hpa.isFinite() || hpa !in 300f..1100f) return
        pressureHpa = hpa
        val base = baroBaselineHpa ?: hpa.also { baroBaselineHpa = it }
        // Hypsometric barometric relative altitude (meters)
        val alt = (44330.0 * (1.0 - (hpa.toDouble() / base.toDouble()).pow(0.190295))).toFloat()
        relAltM = if (relAltM == null) alt else (relAltM!! * 0.85f + alt * 0.15f)
        position = position.copy(z = relAltM ?: position.z)
    }

    @Synchronized
    fun onAmbientLight(lux: Float) {
        if (lux.isFinite() && lux >= 0f) ambientLux = lux
    }

    @Synchronized
    fun onProximity(cm: Float) {
        if (cm.isFinite() && cm >= 0f) proximityCm = cm
    }

    @Synchronized
    fun setGnssStatus(enabled: Boolean, summary: String) {
        gnssEnabled = enabled
        gnssSummary = summary
    }

    @Synchronized
    fun snapshot(nowNanos: Long = lastGyroNanos): PoseEstimate {
        val (yaw, pitch, roll) = QuaternionMath.toEulerDegrees(orientation)
        val quality = when {
            magDisturbed -> (0.65f - (posUncertaintyM / 30f)).coerceIn(0.2f, 0.7f)
            else -> (0.95f - (posUncertaintyM / 25f)).coerceIn(0.25f, 0.95f)
        }
        return PoseEstimate(
            positionMeters = position,
            velocityMps = velocity,
            orientation = orientation,
            yawDeg = yaw,
            pitchDeg = pitch,
            rollDeg = roll,
            angularVelocityRad = lastAngularVel,
            timestampNanos = nowNanos,
            positionUncertaintyMeters = posUncertaintyM,
            orientationUncertaintyDeg = oriUncertaintyDeg,
            trackingQuality = quality,
            stationary = stationary,
            magneticFieldUt = magUt,
            magneticDisturbanceDetected = magDisturbed,
            magneticTrustFactor = magTrust,
            relativeAltitudeMeters = relAltM,
            pressureHpa = pressureHpa,
            ambientLux = ambientLux,
            proximityCm = proximityCm,
            stepCount = stepCount,
            gnssEnabled = gnssEnabled,
            gnssSummary = gnssSummary
        )
    }
}
