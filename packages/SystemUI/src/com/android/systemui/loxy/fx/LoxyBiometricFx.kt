/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.fx

import android.content.Context
import android.graphics.RectF
import android.hardware.biometrics.BiometricSourceType
import com.android.keyguard.KeyguardUpdateMonitor
import com.android.keyguard.KeyguardUpdateMonitorCallback
import com.android.systemui.biometrics.AuthController
import com.android.systemui.biometrics.data.repository.FacePropertyRepository
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.loxy.LoxyPrefs
import com.android.systemui.loxy.LoxyTheme
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.loxy.common.LoxyKeys
import javax.inject.Inject
import kotlin.math.max
import kotlin.math.min

/**
 * Fingerprint ([LoxyKeys.FP_ANIM]) and face ([LoxyKeys.FACE_ANIM]) unlock styles and which of them
 * keep the stock AOSP unlock ripple (AuthRippleView / AuthRippleScrim).
 */
object LoxyBioStyles {
    // -------- fingerprint ids (values of loxy_fp_anim)
    const val FP_PRESSURE_RIPPLE = "pressure_ripple" // default: AOSP ripple + pressure ring + home ripple
    const val FP_MINIMAL = "minimal" // faint AOSP ripple only
    const val FP_PRISM = "prism"
    const val FP_CYBER = "cyber"
    const val FP_QUANTUM = "quantum"
    const val FP_RING = "ring"
    const val FP_DOTSCAN = "dotscan"
    const val FP_AURORA = "aurora"
    const val FP_GLASS = "glass"
    const val FP_BLOOM = "bloom"
    const val FP_PULSE = "pulse"
    /** Rear sensors (Redmi Note 8 Pro): light through the back; the default there. */
    const val FP_REAR = "rear"

    // -------- face ids (values of loxy_face_anim)
    const val FACE_RING_SWEEP = "ring_sweep" // default
    const val FACE_SCAN_LINE = "scan_line"
    const val FACE_GLOW_PULSE = "glow_pulse"
    const val FACE_PARTICLES = "particles"
    const val FACE_LOCK_MORPH = "lock_morph"
    const val FACE_IRIS = "iris"
    const val FACE_ISLAND_CHECK = "island_check"
    const val FACE_AOSP = "aosp" // stock ripple from the camera

    const val OFF = "off"

    @JvmStatic fun fingerprint(): String = LoxyPrefs.getString(LoxyKeys.FP_ANIM, FP_PRESSURE_RIPPLE)

    @JvmStatic fun face(): String = LoxyPrefs.getString(LoxyKeys.FACE_ANIM, FACE_RING_SWEEP)

    /** Whether the stock AOSP unlock ripple plays for this biometric. */
    @JvmStatic
    fun stockRipple(isFace: Boolean): Boolean =
        if (isFace) {
            face() == FACE_AOSP
        } else {
            fingerprint().let { it == FP_PRESSURE_RIPPLE || it == FP_MINIMAL }
        }

    /** Alpha (0..255) of the stock ripple colour: faint for "minimal". */
    @JvmStatic
    fun stockRippleAlpha(isFace: Boolean, aospAlpha: Int): Int =
        if (!isFace && fingerprint() == FP_MINIMAL) 24 else aospAlpha
}

/**
 * Plays the Loxy fingerprint and face unlock effects in the [LoxyFxOverlay], independent of the
 * keyguard implementation (legacy views or the scene container), from [KeyguardUpdateMonitor]:
 * - fingerprint: on a successful keyguard authentication, at the sensor (UDFPS centre, the side
 *   sensor's configured position, or the screen centre for a rear sensor as on the emulator);
 * - face: a scanning loop while face authentication runs, then the success phase, at the front
 *   camera (FacePropertyRepository, else the top cutout).
 */
@SysUISingleton
class LoxyBiometricFx
@Inject
constructor(
    private val context: Context,
    private val overlay: LoxyFxOverlay,
    private val authController: AuthController,
    private val keyguardUpdateMonitor: KeyguardUpdateMonitor,
    private val keyguardStateController: KeyguardStateController,
    private val facePropertyRepository: FacePropertyRepository,
) {
    private val callback =
        object : KeyguardUpdateMonitorCallback() {
            override fun onBiometricAuthenticated(
                userId: Int,
                biometricSourceType: BiometricSourceType,
                isStrongBiometric: Boolean,
            ) {
                when (biometricSourceType) {
                    BiometricSourceType.FINGERPRINT -> onFingerprintSuccess()
                    BiometricSourceType.FACE -> onFaceSuccess()
                    else -> {}
                }
            }

            override fun onBiometricRunningStateChanged(
                running: Boolean,
                biometricSourceType: BiometricSourceType,
            ) {
                if (biometricSourceType == BiometricSourceType.FACE) onFaceRunning(running)
            }

            override fun onBiometricAuthFailed(biometricSourceType: BiometricSourceType) {
                if (biometricSourceType == BiometricSourceType.FACE) {
                    overlay.find(LoxyFxOverlay.KEY_FACE)?.scanning = false
                }
            }
        }

    fun start() {
        keyguardUpdateMonitor.registerCallback(callback)
    }

    private fun allowed(type: BiometricSourceType): Boolean =
        keyguardStateController.isShowing &&
            keyguardUpdateMonitor.isUnlockingWithBiometricAllowed(type)

    // ---------------------------------------------------------------- fingerprint
    private fun onFingerprintSuccess() {
        val variant = LoxyBioStyles.fingerprint()
        if (variant == LoxyBioStyles.OFF || variant == LoxyBioStyles.FP_MINIMAL) return
        if (!allowed(BiometricSourceType.FINGERPRINT)) return
        val dp = overlay.density
        val (w, h) = overlay.screenSize()
        val loc = authController.fingerprintSensorLocation
        val udfps = authController.isUdfpsSupported
        val ox: Float
        val oy: Float
        val size: Float
        if (loc != null && (udfps || authController.isSfpsSupported)) {
            ox = loc.x.toFloat().coerceIn(0f, w.toFloat())
            oy = loc.y.toFloat().coerceIn(0f, h.toFloat())
            val r = authController.udfpsRadius
            size = if (udfps && r > 0f) r else 30f * dp
        } else {
            // Rear sensor: nothing on the glass. The light starts at the point in front of the
            // sensor on the back (device overlay, loxy_rear_fingerprint_location_normalized_*).
            val res = context.resources
            ox = w * res.getFloat(R.dimen.loxy_rear_fingerprint_location_normalized_x)
            oy = h * res.getFloat(R.dimen.loxy_rear_fingerprint_location_normalized_y)
            size = 36f * dp
        }
        val rear = !(loc != null && (udfps || authController.isSfpsSupported))
        // The default (pressure ring at the sensor) is made for a sensor under the glass; a rear
        // sensor gets its own effect unless another variant was picked.
        val shown =
            if (rear && variant == LoxyBioStyles.FP_PRESSURE_RIPPLE) LoxyBioStyles.FP_REAR
            else variant
        val accent = LoxyTheme.accent(context)
        val spec =
            when (shown) {
                LoxyBioStyles.FP_REAR -> Spec(LoxyFxShaders.FP_REAR, 0f, accent, k = 90f, z = 1f)
                LoxyBioStyles.FP_PRISM -> Spec(LoxyFxShaders.FP_PRISM, 0f, accent, k = 150f, z = 0.95f)
                LoxyBioStyles.FP_CYBER -> Spec(LoxyFxShaders.FP_CYBER, 9f, CYAN, k = 220f, z = 0.8f)
                LoxyBioStyles.FP_QUANTUM -> Spec(LoxyFxShaders.FP_QUANTUM, 0f, VIOLET, k = 140f, z = 0.9f)
                LoxyBioStyles.FP_RING -> Spec(LoxyFxShaders.FP_RING, 4.5f, GREEN, k = 170f, z = 1f)
                LoxyBioStyles.FP_DOTSCAN -> Spec(LoxyFxShaders.FP_DOTSCAN, 6.5f, accent, k = 110f, z = 1f)
                LoxyBioStyles.FP_AURORA -> Spec(LoxyFxShaders.FP_AURORA, 0f, TEAL, k = 90f, z = 1f)
                LoxyBioStyles.FP_GLASS -> Spec(LoxyFxShaders.FP_GLASS, 6f, accent, k = 260f, z = 0.62f)
                LoxyBioStyles.FP_BLOOM -> Spec(LoxyFxShaders.FP_BLOOM, 5f, PINK, k = 200f, z = 0.7f)
                LoxyBioStyles.FP_PULSE -> Spec(LoxyFxShaders.FP_PULSE, 7.5f, accent, k = 120f, z = 1f)
                else -> Spec(LoxyFxShaders.FP_PRESSURE, 3f, accent, k = 380f, z = 0.62f) // pressure
            }
        val script: (FxRun) -> Boolean =
            when (shown) {
                LoxyBioStyles.FP_REAR -> withDrift(FxRun.BURST)
                LoxyBioStyles.FP_RING -> FxRun.chained(0.97f)
                LoxyBioStyles.FP_DOTSCAN -> FxRun.chained(0.96f)
                LoxyBioStyles.FP_GLASS -> FxRun.chained(0.9f)
                LoxyBioStyles.FP_PULSE -> FxRun.chained(0.3f)
                else -> withDrift(FxRun.BURST)
            }
        val run =
            build(LoxyFxOverlay.KEY_FINGERPRINT, shown, spec, ox, oy, size, w, h, accent, script)
                ?: return
        when (shown) {
            LoxyBioStyles.FP_REAR -> run.aux.apply { stiffness = 25f; damping = 1f }
            LoxyBioStyles.FP_PULSE -> run.aux.apply { stiffness = 120f; damping = 1f }
            LoxyBioStyles.FP_RING -> run.aux.apply { stiffness = 160f; damping = 0.95f }
            LoxyBioStyles.FP_GLASS -> run.aux.apply { stiffness = 220f; damping = 1f }
            LoxyBioStyles.FP_AURORA -> run.aux.apply { stiffness = 18f; damping = 1f }
            LoxyBioStyles.FP_BLOOM -> run.aux.apply { stiffness = 30f; damping = 1f }
            else -> run.aux.apply { stiffness = 40f; damping = 1f }
        }
        overlay.play(run)
    }

    /** Runs [base] and lets `aux` drift towards 1 meanwhile (packets, twinkle, rotation). */
    private fun withDrift(base: (FxRun) -> Boolean): (FxRun) -> Boolean = { r ->
        r.aux.target = 1f
        base(r)
    }

    // ---------------------------------------------------------------- face
    private fun faceVariant(): String? =
        LoxyBioStyles.face().takeUnless { it == LoxyBioStyles.OFF || it == LoxyBioStyles.FACE_AOSP }

    private fun onFaceRunning(running: Boolean) {
        val existing = overlay.find(LoxyFxOverlay.KEY_FACE)
        if (!running) {
            existing?.scanning = false
            return
        }
        if (!keyguardStateController.isShowing) return
        if (existing != null && !existing.cancelled) {
            existing.scanning = true
            return
        }
        startFace(scanning = true, success = false)
    }

    private fun onFaceSuccess() {
        val existing = overlay.find(LoxyFxOverlay.KEY_FACE)
        if (existing != null) {
            existing.success = true
            existing.scanning = false
            return
        }
        if (!allowed(BiometricSourceType.FACE)) return
        startFace(scanning = false, success = true)
    }

    private fun startFace(scanning: Boolean, success: Boolean) {
        val variant = faceVariant() ?: return
        val dp = overlay.density
        val (w, h) = overlay.screenSize()
        val cut = overlay.cameraCutout()
        val sensor = facePropertyRepository.sensorLocation.value
        val ox = sensor?.x?.toFloat() ?: cut?.exactCenterX() ?: (w / 2f)
        val oy = sensor?.y?.toFloat() ?: cut?.exactCenterY() ?: (18f * dp)
        val size = cut?.let { min(it.width(), it.height()) / 2f }?.takeIf { it > 0f } ?: (11f * dp)
        val accent = LoxyTheme.accent(context)
        val source =
            when (variant) {
                LoxyBioStyles.FACE_SCAN_LINE -> LoxyFxShaders.FACE_SCAN_LINE
                LoxyBioStyles.FACE_GLOW_PULSE -> LoxyFxShaders.FACE_GLOW_PULSE
                LoxyBioStyles.FACE_PARTICLES -> LoxyFxShaders.FACE_PARTICLES
                LoxyBioStyles.FACE_LOCK_MORPH -> LoxyFxShaders.FACE_LOCK_MORPH
                LoxyBioStyles.FACE_IRIS -> LoxyFxShaders.FACE_IRIS
                LoxyBioStyles.FACE_ISLAND_CHECK -> LoxyFxShaders.FACE_ISLAND_CHECK
                else -> LoxyFxShaders.FACE_RING_SWEEP
            }
        // Face effects live in the top part of the screen.
        val bottom =
            when (variant) {
                LoxyBioStyles.FACE_GLOW_PULSE -> oy + 420f * dp
                LoxyBioStyles.FACE_PARTICLES -> oy + 340f * dp
                LoxyBioStyles.FACE_SCAN_LINE -> oy + 200f * dp
                else -> oy + 160f * dp
            }
        val spec = Spec(source, 0f, GREEN, k = 240f, z = 0.78f)
        val run =
            build(LoxyFxOverlay.KEY_FACE, variant, spec, ox, oy, size, w, h, accent, FACE_SCRIPT)
                ?: return
        run.bounds.set(0f, 0f, w.toFloat(), min(h.toFloat(), max(bottom, 0f)))
        run.aux.apply { stiffness = 1.2f; damping = 1f } // scan phase: about 0.75 cycles per second
        run.scanning = scanning
        run.success = success
        overlay.play(run)
    }

    // ---------------------------------------------------------------- helpers
    private class Spec(
        val source: String,
        /** Bounds half size in multiples of the reference size, 0 = full screen. */
        val extent: Float,
        val color2: Int,
        val k: Float,
        val z: Float,
    )

    private fun build(
        key: String,
        variant: String,
        spec: Spec,
        ox: Float,
        oy: Float,
        size: Float,
        w: Int,
        h: Int,
        accent: Int,
        script: (FxRun) -> Boolean,
    ): FxRun? {
        val shader = LoxyFxOverlay.shader(spec.source) ?: return null
        val bounds =
            if (spec.extent <= 0f) {
                RectF(0f, 0f, w.toFloat(), h.toFloat())
            } else {
                val e = spec.extent * size
                RectF(
                    max(0f, ox - e),
                    max(0f, oy - e),
                    min(w.toFloat(), ox + e),
                    min(h.toFloat(), oy + e),
                )
            }
        val run = FxRun(key, variant, shader, bounds, ox, oy, size, accent, spec.color2, script)
        run.p.stiffness = spec.k
        run.p.damping = spec.z
        run.tune(context)
        return run
    }

    companion object {
        private const val GREEN = 0xFF34C759.toInt()
        private const val CYAN = 0xFF38BDF8.toInt()
        private const val VIOLET = 0xFF8B5CF6.toInt()
        private const val TEAL = 0xFF2DD4BF.toInt()
        private const val PINK = 0xFFC084FC.toInt()

        /**
         * Face: while [FxRun.scanning] the scan level rises and `aux` chases an ever increasing
         * target (a spring driven phase, no clock); [FxRun.success] plays the success spring; an
         * ended scan without success fades out.
         */
        private val FACE_SCRIPT: (FxRun) -> Boolean = { r ->
            if (r.scanning && !r.success && !r.cancelled) {
                r.scan.target = 1f
                r.fade.target = 1f
                if (r.aux.value > r.aux.target - 0.5f) r.aux.target += 1f
                if (r.phase == 20) r.phase = 0 // a new attempt started while fading
            } else {
                r.scan.target = 0f
            }
            if (r.success && r.phase != 10 && r.phase != 11) {
                r.phase = 10
                r.fade.target = 1f
                r.p.target = 1f
            }
            if (r.phase == 10 && r.p.value > 0.95f) {
                r.fade.stiffness = 150f
                r.fade.damping = 1f
                r.fade.target = 0f
                r.phase = 11
            }
            if (!r.success && (!r.scanning || r.cancelled) && r.phase < 10) {
                r.fade.stiffness = 180f
                r.fade.damping = 1f
                r.fade.target = 0f
                r.phase = 20
            }
            (r.phase == 11 || r.phase == 20) && r.fade.value < 0.01f && r.fade.target == 0f
        }
    }
}
