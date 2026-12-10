/*
 * Copyright (C) 2016 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.systemui.doze;

import static android.app.StatusBarManager.SESSION_KEYGUARD;

import static com.android.systemui.doze.DozeMachine.State.DOZE_SUSPEND_TRIGGERS;
import static com.android.systemui.doze.DozeMachine.State.FINISH;
import static com.android.systemui.doze.DozeMachine.State.UNINITIALIZED;

import android.annotation.Nullable;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.AmbientDisplayConfiguration;
import android.os.SystemClock;
import android.text.format.Formatter;
import android.util.IndentingPrintWriter;
import android.util.Log;
import android.view.Display;

import androidx.annotation.NonNull;

import com.android.internal.annotations.VisibleForTesting;
import com.android.internal.logging.InstanceId;
import com.android.internal.logging.UiEvent;
import com.android.internal.logging.UiEventLogger;
import com.android.systemui.biometrics.AuthController;
import com.android.systemui.broadcast.BroadcastDispatcher;
import com.android.systemui.dock.DockManager;
import com.android.systemui.doze.DozeMachine.State;
import com.android.systemui.doze.dagger.DozeScope;
import com.android.systemui.keyguard.shared.model.FingerprintAuthenticationStatus;
import com.android.systemui.log.SessionTracker;
import com.android.systemui.settings.UserTracker;
import com.android.systemui.statusbar.phone.DozeParameters;
import com.android.systemui.statusbar.policy.DevicePostureController;
import com.android.systemui.statusbar.policy.KeyguardStateController;
import com.android.systemui.user.domain.interactor.SelectedUserInteractor;
import com.android.systemui.util.Assert;
import com.android.systemui.util.sensors.ActivityDetectionProximitySensor;
import com.android.systemui.util.sensors.AsyncSensorManager;
import com.android.systemui.util.sensors.ProximityCheck;
import com.android.systemui.util.sensors.ProximitySensor;
import com.android.systemui.util.settings.SecureSettings;
import com.android.systemui.util.wakelock.WakeLock;

import java.io.PrintWriter;
import java.util.Optional;
import java.util.function.Consumer;

import javax.inject.Inject;

/**
 * Handles triggers for ambient state changes.
 */
@DozeScope
public class DozeTriggers implements DozeMachine.Part {

    private static final String TAG = "DozeTriggers";
    private static final boolean DEBUG = DozeService.DEBUG;

    /** adb shell am broadcast -a com.android.systemui.doze.pulse com.android.systemui */
    private static final String PULSE_ACTION = "com.android.systemui.doze.pulse";

    /**
     * Last value sent by the wake-display sensor.
     * Assuming that the screen should start on.
     */
    private static boolean sWakeDisplaySensorState = true;

    private static final int PROXIMITY_TIMEOUT_DELAY_MS = 500;

    private final Context mContext;
    private final SessionTracker mSessionTracker;
    private DozeMachine mMachine;
    private final DozeLog mDozeLog;
    private final DozeSensors mDozeSensors;
    private final DozeHost mDozeHost;
    private final AmbientDisplayConfiguration mConfig;
    private final DozeParameters mDozeParameters;
    private final AsyncSensorManager mSensorManager;
    private final WakeLock mWakeLock;
    private final boolean mAllowPulseTriggers;
    private final TriggerReceiver mBroadcastReceiver = new TriggerReceiver();
    private final DockEventListener mDockEventListener = new DockEventListener();
    private final DockManager mDockManager;
    private final ProximityCheck mProxCheck;
    private final BroadcastDispatcher mBroadcastDispatcher;
    private final AuthController mAuthController;
    private final KeyguardStateController mKeyguardStateController;
    private final UserTracker mUserTracker;
    private final SelectedUserInteractor mSelectedUserInteractor;
    private final UiEventLogger mUiEventLogger;

    private long mNotificationPulseTime;
    private Runnable mAodInterruptRunnable;

    /** see {@link #onProximityFar} prox for callback */
    private boolean mWantProxSensor;
    private boolean mWantTouchScreenSensors;
    private boolean mWantSensors;
    private boolean mInAod;

    private final UserTracker.Callback mUserChangedCallback =
            new UserTracker.Callback() {
                @Override
                public void onUserChanged(int newUser, @NonNull Context userContext) {
                    mDozeSensors.onUserSwitched();
                }
            };

    @VisibleForTesting
    public enum DozingUpdateUiEvent implements UiEventLogger.UiEventEnum {
        @UiEvent(doc = "Dozing updated due to notification.")
        DOZING_UPDATE_NOTIFICATION(433),

        @UiEvent(doc = "Dozing updated due to sigmotion.")
        DOZING_UPDATE_SIGMOTION(434),

        @UiEvent(doc = "Dozing updated because sensor was picked up.")
        DOZING_UPDATE_SENSOR_PICKUP(435),

        @UiEvent(doc = "Dozing updated because sensor was double tapped.")
        DOZING_UPDATE_SENSOR_DOUBLE_TAP(436),

        @UiEvent(doc = "Dozing updated because sensor was long squeezed.")
        DOZING_UPDATE_SENSOR_LONG_SQUEEZE(437),

        @UiEvent(doc = "Dozing updated due to docking.")
        DOZING_UPDATE_DOCKING(438),

        @UiEvent(doc = "Dozing updated because sensor woke up.")
        DOZING_UPDATE_SENSOR_WAKEUP(439),

        @UiEvent(doc = "Dozing updated because sensor woke up the lockscreen.")
        DOZING_UPDATE_SENSOR_WAKE_LOCKSCREEN(440),

        @UiEvent(doc = "Dozing updated because sensor was tapped.")
        DOZING_UPDATE_SENSOR_TAP(441),

        @UiEvent(doc = "Dozing updated because on display auth was triggered from AOD.")
        DOZING_UPDATE_AUTH_TRIGGERED(657),

        @UiEvent(doc = "Dozing updated because quick pickup sensor woke up.")
        DOZING_UPDATE_QUICK_PICKUP(708),

        @UiEvent(doc = "Dozing updated - sensor wakeup timed out (from quick pickup or presence)")
        DOZING_UPDATE_WAKE_TIMEOUT(794),

        @UiEvent(doc = "Dozing updated due to minmode.")
        DOZING_UPDATE_MINMODE(2221);

        private final int mId;

        DozingUpdateUiEvent(int id) {
            mId = id;
        }

        @Override
        public int getId() {
            return mId;
        }

        static DozingUpdateUiEvent fromReason(int reason) {
            switch (reason) {
                case 1: return DOZING_UPDATE_NOTIFICATION;
                case 2: return DOZING_UPDATE_SIGMOTION;
                case 3: return DOZING_UPDATE_SENSOR_PICKUP;
                case 4: return DOZING_UPDATE_SENSOR_DOUBLE_TAP;
                case 5: return DOZING_UPDATE_SENSOR_LONG_SQUEEZE;
                case 6: return DOZING_UPDATE_DOCKING;
                case 7: return DOZING_UPDATE_SENSOR_WAKEUP;
                case 8: return DOZING_UPDATE_SENSOR_WAKE_LOCKSCREEN;
                case 9: return DOZING_UPDATE_SENSOR_TAP;
                case 10, 13: return DOZING_UPDATE_AUTH_TRIGGERED;
                case 11: return DOZING_UPDATE_QUICK_PICKUP;
                case 14: return DOZING_UPDATE_MINMODE;
                default: return null;
            }
        }
    }

    @Inject
    public DozeTriggers(Context context, DozeHost dozeHost,
            AmbientDisplayConfiguration config,
            DozeParameters dozeParameters, AsyncSensorManager sensorManager,
            WakeLock wakeLock, DockManager dockManager,
            @ActivityDetectionProximitySensor ProximitySensor proximitySensor,
            @ActivityDetectionProximitySensor ProximityCheck proxCheck,
            DozeLog dozeLog, BroadcastDispatcher broadcastDispatcher,
            SecureSettings secureSettings, AuthController authController,
            UiEventLogger uiEventLogger,
            SessionTracker sessionTracker,
            KeyguardStateController keyguardStateController,
            DevicePostureController devicePostureController,
            UserTracker userTracker,
            SelectedUserInteractor selectedUserInteractor) {
        mContext = context;
        mDozeHost = dozeHost;
        mConfig = config;
        mDozeParameters = dozeParameters;
        mSensorManager = sensorManager;
        mWakeLock = wakeLock;
        mAllowPulseTriggers = true;
        mSessionTracker = sessionTracker;

        mDozeSensors = new DozeSensors(mContext.getResources(), mSensorManager, dozeParameters,
                config, wakeLock, this::onSensor, this::onProximityFar, dozeLog, proximitySensor,
                secureSettings, authController, devicePostureController, selectedUserInteractor);
        mDockManager = dockManager;
        mProxCheck = proxCheck;
        mDozeLog = dozeLog;
        mBroadcastDispatcher = broadcastDispatcher;
        mAuthController = authController;
        mUiEventLogger = uiEventLogger;
        mKeyguardStateController = keyguardStateController;
        mUserTracker = userTracker;
        mSelectedUserInteractor = selectedUserInteractor;
    }

    @Override
    public void setDozeMachine(DozeMachine dozeMachine) {
        mMachine = dozeMachine;
    }

    @Override
    public void destroy() {
        mDozeSensors.destroy();
        mProxCheck.destroy();
    }

    private void onNotification(Runnable onPulseSuppressedListener) {
        if (DozeMachine.DEBUG) {
            Log.d(TAG, "requestNotificationPulse");
        }
        if (!sWakeDisplaySensorState) {
            Log.d(TAG, "Wake display false. Pulse denied.");
            runIfNotNull(onPulseSuppressedListener);
            mDozeLog.tracePulseDropped("wakeDisplaySensor");
            return;
        }
        mNotificationPulseTime = SystemClock.elapsedRealtime();
        if (!mConfig.pulseOnNotificationEnabled(mSelectedUserInteractor.getSelectedUserId())) {
            runIfNotNull(onPulseSuppressedListener);
            mDozeLog.tracePulseDropped("pulseOnNotificationsDisabled");
            return;
        }
        if (mDozeHost.isAlwaysOnSuppressed()) {
            runIfNotNull(onPulseSuppressedListener);
            mDozeLog.tracePulseDropped("dozeSuppressed");
            return;
        }
        requestPulse(DozeLog.PULSE_REASON_NOTIFICATION, false /* performedProxCheck */,
                onPulseSuppressedListener);
        mDozeLog.traceNotificationPulse();
    }

    private void onSideFingerprintAcquisitionStarted() {
        requestPulse(DozeLog.PULSE_REASON_FINGERPRINT_ACTIVATED, false, null);
    }

    private static void runIfNotNull(Runnable runnable) {
        if (runnable != null) {
            runnable.run();
        }
    }

    private void proximityCheckThenCall(Consumer<Boolean> callback,
            boolean alreadyPerformedProxCheck,
            int reason) {
        Boolean cachedProxNear = mDozeSensors.isProximityCurrentlyNear();
        if (alreadyPerformedProxCheck) {
            callback.accept(null);
        } else if (cachedProxNear != null) {
            callback.accept(cachedProxNear);
        } else {
            final long start = SystemClock.uptimeMillis();
            mProxCheck.check(PROXIMITY_TIMEOUT_DELAY_MS, near -> {
                final long end = SystemClock.uptimeMillis();
                mDozeLog.traceProximityResult(
                        near != null && near,
                        end - start,
                        reason);
                callback.accept(near);
                mWakeLock.release(TAG);
            });
            mWakeLock.acquire(TAG);
        }
    }

    @VisibleForTesting
    void onSensor(int pulseReason, float screenX, float screenY, float[] rawValues) {
        boolean isDoubleTap = pulseReason == DozeLog.REASON_SENSOR_DOUBLE_TAP;
        boolean isTap = pulseReason == DozeLog.REASON_SENSOR_TAP;
        boolean isPickup = pulseReason == DozeLog.REASON_SENSOR_PICKUP;
        boolean isLongPress = pulseReason == DozeLog.PULSE_REASON_SENSOR_LONG_PRESS;
        boolean isWakeOnPresence = pulseReason == DozeLog.REASON_SENSOR_WAKE_UP_PRESENCE;
        boolean isWakeOnReach = pulseReason == DozeLog.PULSE_REASON_SENSOR_WAKE_REACH;
        boolean isUdfpsLongPress = pulseReason == DozeLog.REASON_SENSOR_UDFPS_LONG_PRESS;
        boolean isQuickPickup = pulseReason == DozeLog.REASON_SENSOR_QUICK_PICKUP;
        boolean isWakeDisplayEvent = isQuickPickup || ((isWakeOnPresence || isWakeOnReach)
                && rawValues != null && rawValues.length > 0 && rawValues[0] != 0);

        if (isWakeOnPresence) {
            onWakeScreen(isWakeDisplayEvent,
                    mMachine.getState(),
                    pulseReason);
        } else if (isLongPress) {
            requestPulse(pulseReason, true /* alreadyPerformedProxCheck */,
                    null /* onPulseSuppressedListener */);
        } else if (isWakeOnReach || isQuickPickup) {
            if (isWakeDisplayEvent) {
                requestPulse(pulseReason, true /* alreadyPerformedProxCheck */,
                        null /* onPulseSuppressedListener */);
            }
        } else {
            proximityCheckThenCall((isNear) -> {
                if (isNear != null && isNear) {
                    // In pocket, drop event.
                    mDozeLog.traceSensorEventDropped(pulseReason, "prox reporting near");
                    return;
                }
                if (isDoubleTap || isTap) {
                    mDozeHost.onSlpiTap(screenX, screenY);
                    gentleWakeUp(pulseReason);
                } else if (isPickup) {
                    if (shouldDropPickupEvent())  {
                        mDozeLog.traceSensorEventDropped(pulseReason, "keyguard occluded");
                        return;
                    }
                    gentleWakeUp(pulseReason);
                } else if (isUdfpsLongPress) {
                    if (canPulse(mMachine.getState(), true)) {
                        mDozeLog.d("updfsLongPress - setting aodInterruptRunnable to run when "
                                + "the display is on");
                        // Since the gesture won't be received by the UDFPS view, we need to
                        // manually inject an event once the display is ON
                        mAodInterruptRunnable = () ->
                                mAuthController.onAodInterrupt((int) screenX, (int) screenY,
                                        rawValues[3] /* major */, rawValues[4] /* minor */);
                    } else {
                        mDozeLog.d("udfpsLongPress - Not sending aodInterrupt. "
                                + "Unsupported doze state.");
                    }
                    requestPulse(DozeLog.REASON_SENSOR_UDFPS_LONG_PRESS, true, null);
                } else {
                    mDozeHost.extendPulse(pulseReason);
                }
            }, true /* alreadyPerformedProxCheck */, pulseReason);
        }

        if (isPickup && !shouldDropPickupEvent()) {
            final long timeSinceNotification =
                    SystemClock.elapsedRealtime() - mNotificationPulseTime;
            final boolean withinVibrationThreshold =
                    timeSinceNotification < mDozeParameters.getPickupVibrationThreshold();
            mDozeLog.tracePickupWakeUp(withinVibrationThreshold);
        }
    }

    private boolean shouldDropPickupEvent() {
        return mKeyguardStateController.isOccluded();
    }

    private void gentleWakeUp(@DozeLog.Reason int reason) {
        // Log screen wake up reason (lift/pickup, tap, double-tap)
        Optional.ofNullable(DozingUpdateUiEvent.fromReason(reason))
                .ifPresent(uiEventEnum -> mUiEventLogger.log(uiEventEnum, getKeyguardSessionId()));
        if (mDozeParameters.getDisplayNeedsBlanking()) {
            // Let's prepare the display to wake-up by drawing black.
            // This will cover the hardware wake-up sequence, where the display
            // becomes black for a few frames.
            mDozeHost.setAodDimmingScrim(1f);
        }
        mMachine.wakeUp(reason);
    }

    // ------------------------------------------------------------------ Loxy: flat AOD
    // User, 12 Nov: "not only proximity, the AOD must also turn off when the phone is put down
    // flat". STATIONARY_DETECT (wake-up, one shot) fires after a few seconds without motion; one
    // accelerometer sample then tells whether the phone lies flat (screen up or down) and the AOD
    // pauses like for proximity. MOTION_DETECT (wake-up, one shot) brings it back. Both are
    // hardware wake-up sensors here, so nothing polls while the CPU sleeps.
    private static final String LOXY_FLAT_TAG = "DozeTriggers.flat";
    /** |z| of gravity (m/s^2) above which the phone lies flat: within ~26 degrees. */
    private static final float LOXY_FLAT_MIN_Z = 8.8f;
    private boolean mLoxyFlatPaused;
    /** Gravity on the screen axis from the last sample (m/s^2; + face up, - face down). */
    private float mLoxyLastZ;
    private boolean mLoxyStationaryArmed;

    // ------------------------------------------------------------------ Loxy: pocket, not a hand
    // User, 10 Dec 2026: "aodda el yakınlık sensörüne gidince ekran hemen kapanıyo". A hand over
    // the sensor (reaching for the phone, a wave) no longer pauses the AOD. Covered for
    // LOXY_POCKET_MS without a break and not lying face up (a phone in a pocket or bag stands
    // upright or lies face down): then it pauses, as Apple's always-on display does in a pocket.
    private static final long LOXY_POCKET_MS = 3000;
    /** Gravity on the screen axis above this (m/s^2) is lying face up: a hand, not a pocket. */
    private static final float LOXY_POCKET_MAX_Z = 6.0f;
    private static final String LOXY_POCKET_TAG = "DozeTriggers.pocket";
    private boolean mLoxyNear;
    private boolean mLoxyPocketSampling;
    private final android.hardware.SensorEventListener mLoxyPocketAccel =
            new android.hardware.SensorEventListener() {
                @Override
                public void onSensorChanged(android.hardware.SensorEvent e) {
                    if (!mLoxyPocketSampling) return;
                    loxyPocketEnd();
                    loxyPocketDecide(e.values[2]);
                }

                @Override
                public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}
            };
    private final Runnable mLoxyPocketTimeout = () -> {
        if (mLoxyPocketSampling) {
            loxyPocketEnd();
            loxyPocketDecide(0f); // no reading: covered this long counts as a pocket
        }
    };

    /** Holds the processor through the LOXY_POCKET_MS wait (the AOD lets it sleep otherwise). */
    private boolean mLoxyWaitHeld;
    private final Runnable mLoxyPocketWait = () -> {
        loxyPocketSample();
        loxyReleaseWait();
    };

    private void loxyReleaseWait() {
        if (mLoxyWaitHeld) {
            mLoxyWaitHeld = false;
            mWakeLock.release(LOXY_POCKET_TAG);
        }
    }

    private void loxyNear(boolean near) {
        mLoxyNear = near;
        android.os.Handler h = mContext.getMainThreadHandler();
        h.removeCallbacks(mLoxyPocketWait);
        loxyReleaseWait();
        if (near) {
            mWakeLock.acquire(LOXY_POCKET_TAG);
            mLoxyWaitHeld = true;
            h.postDelayed(mLoxyPocketWait, LOXY_POCKET_MS);
        } else {
            loxyPocketEnd();
        }
    }

    private void loxyPocketSample() {
        if (!mLoxyNear || mMachine == null || mLoxyPocketSampling) return;
        if (mMachine.getState() != DozeMachine.State.DOZE_AOD) return;
        android.hardware.Sensor acc =
                mSensorManager.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
        if (acc == null) {
            loxyPocketDecide(0f);
            return;
        }
        mLoxyPocketSampling = true;
        mWakeLock.acquire(LOXY_POCKET_TAG);
        mSensorManager.registerListener(mLoxyPocketAccel, acc,
                android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        mContext.getMainThreadHandler().postDelayed(mLoxyPocketTimeout, 1500);
    }

    private void loxyPocketEnd() {
        if (!mLoxyPocketSampling) return;
        mLoxyPocketSampling = false;
        mContext.getMainThreadHandler().removeCallbacks(mLoxyPocketTimeout);
        mSensorManager.unregisterListener(mLoxyPocketAccel);
        mWakeLock.release(LOXY_POCKET_TAG);
    }

    private void loxyPocketDecide(float z) {
        if (!mLoxyNear || mMachine == null) return;
        if (mMachine.getState() != DozeMachine.State.DOZE_AOD) return;
        if (z > LOXY_POCKET_MAX_Z) {
            mDozeLog.d("Loxy: covered but face up (z " + z + "), AOD stays");
            return;
        }
        mDozeLog.d("Loxy: covered " + LOXY_POCKET_MS + " ms (z " + z + "), in a pocket, pausing AOD");
        mMachine.requestState(DozeMachine.State.DOZE_AOD_PAUSING);
    }
    private boolean mLoxyMotionArmed;
    private boolean mLoxySampling;

    private final android.hardware.TriggerEventListener mLoxyStationary =
            new android.hardware.TriggerEventListener() {
                @Override
                public void onTrigger(android.hardware.TriggerEvent event) {
                    mLoxyStationaryArmed = false;
                    loxySampleFlat();
                }
            };

    private final android.hardware.TriggerEventListener mLoxyMotion =
            new android.hardware.TriggerEventListener() {
                @Override
                public void onTrigger(android.hardware.TriggerEvent event) {
                    mLoxyMotionArmed = false;
                    loxyOnMotion();
                }
            };

    private final android.hardware.SensorEventListener mLoxyAccel =
            new android.hardware.SensorEventListener() {
                @Override
                public void onSensorChanged(android.hardware.SensorEvent e) {
                    if (!mLoxySampling) return;
                    mLoxyLastZ = e.values[2];
                    loxyEndSample();
                    loxyOnFlatSample(Math.abs(e.values[2]) >= LOXY_FLAT_MIN_Z);
                }

                @Override
                public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {}
            };

    private final Runnable mLoxySampleTimeout = this::loxyEndSample;

    private android.hardware.Sensor loxySensor(int type) {
        return mSensorManager.getDefaultSensor(type, true);
    }

    private void loxyArmStationary() {
        if (mLoxyFlatPaused || mLoxyStationaryArmed) return;
        android.hardware.Sensor s = loxySensor(android.hardware.Sensor.TYPE_STATIONARY_DETECT);
        if (s != null) {
            mLoxyStationaryArmed = mSensorManager.requestTriggerSensor(mLoxyStationary, s);
        }
    }

    private void loxyArmMotion() {
        if (mLoxyMotionArmed) return;
        android.hardware.Sensor s = loxySensor(android.hardware.Sensor.TYPE_MOTION_DETECT);
        if (s != null) {
            mLoxyMotionArmed = mSensorManager.requestTriggerSensor(mLoxyMotion, s);
        }
    }

    private void loxySampleFlat() {
        if (mMachine == null || mMachine.getState() != DozeMachine.State.DOZE_AOD) return;
        android.hardware.Sensor acc =
                mSensorManager.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER);
        if (acc == null || mLoxySampling) return;
        mLoxySampling = true;
        mWakeLock.acquire(LOXY_FLAT_TAG);
        mSensorManager.registerListener(mLoxyAccel, acc,
                android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        mContext.getMainThreadHandler().postDelayed(mLoxySampleTimeout, 2000);
    }

    private void loxyEndSample() {
        if (!mLoxySampling) return;
        mLoxySampling = false;
        mContext.getMainThreadHandler().removeCallbacks(mLoxySampleTimeout);
        mSensorManager.unregisterListener(mLoxyAccel);
        mWakeLock.release(LOXY_FLAT_TAG);
    }

    private void loxyOnFlatSample(boolean flat) {
        if (mMachine == null) return;
        // 10 Dec (Apple's always-on display): face down pauses it, face up on a table it stays on
        if (flat && mLoxyLastZ < 0f && mMachine.getState() == DozeMachine.State.DOZE_AOD) {
            mLoxyFlatPaused = true;
            mDozeLog.d("Loxy: lying face down, pausing AOD");
            mMachine.requestState(DozeMachine.State.DOZE_AOD_PAUSING);
        }
        // Flat or not: the next movement re-evaluates (picked up, or put down flat later).
        loxyArmMotion();
    }

    private void loxyOnMotion() {
        if (mLoxyFlatPaused) {
            mLoxyFlatPaused = false;
            DozeMachine.State state = mMachine != null ? mMachine.getState() : null;
            if (state == DozeMachine.State.DOZE_AOD_PAUSED
                    || state == DozeMachine.State.DOZE_AOD_PAUSING) {
                mDozeLog.d("Loxy: moved, unpausing AOD");
                mMachine.requestState(DozeMachine.State.DOZE_AOD);
                return; // DOZE_AOD arms the stationary sensor again
            }
        }
        if (mMachine != null && mMachine.getState() == DozeMachine.State.DOZE_AOD) {
            loxyArmStationary();
        }
    }

    private void loxyDisarmFlat() {
        loxyEndSample();
        if (mLoxyStationaryArmed) {
            android.hardware.Sensor s = loxySensor(android.hardware.Sensor.TYPE_STATIONARY_DETECT);
            if (s != null) mSensorManager.cancelTriggerSensor(mLoxyStationary, s);
            mLoxyStationaryArmed = false;
        }
        if (mLoxyMotionArmed) {
            android.hardware.Sensor s = loxySensor(android.hardware.Sensor.TYPE_MOTION_DETECT);
            if (s != null) mSensorManager.cancelTriggerSensor(mLoxyMotion, s);
            mLoxyMotionArmed = false;
        }
        mLoxyFlatPaused = false;
        loxyNear(false);
    }

    private void onProximityFar(boolean far) {
        // Proximity checks are asynchronous and the user might have interacted with the phone
        // when a new event is arriving. This means that a state transition might have happened
        // and the proximity check is now obsolete.
        if (mMachine.isExecutingTransition()) {
            mDozeLog.d("onProximityFar called during transition. Ignoring sensor response.");
            return;
        }

        final boolean near = !far;
        final DozeMachine.State state = mMachine.getState();
        final boolean paused = (state == DozeMachine.State.DOZE_AOD_PAUSED);
        final boolean pausing = (state == DozeMachine.State.DOZE_AOD_PAUSING);
        final boolean aod = (state == DozeMachine.State.DOZE_AOD);

        if (state == DozeMachine.State.DOZE_PULSING
                || state == DozeMachine.State.DOZE_PULSING_BRIGHT
                || state == State.DOZE_PULSING_WITHOUT_UI
                || state == State.DOZE_PULSING_AUTH_UI) {
            mDozeLog.traceSetIgnoreTouchWhilePulsing(near);
            mDozeHost.onIgnoreTouchWhilePulsing(near);
        }

        loxyNear(near);
        if (far && (paused || pausing) && !mLoxyFlatPaused) {
            mDozeLog.d("Prox FAR, unpausing AOD");
            mMachine.requestState(DozeMachine.State.DOZE_AOD);
        } else if (near && aod) {
            // Loxy: no pause on a hand; loxyNear() pauses only a pocket (see above)
            mDozeLog.d("Loxy: prox NEAR, pocket check in " + LOXY_POCKET_MS + " ms");
        }
    }

    /**
     * When a wake screen event is received from a sensor
     * @param wake {@code true} when it's time to wake up, {@code false} when we should sleep.
     * @param state The current state, or null if the state could not be determined due to enqueued
     *              transitions.
     */
    private void onWakeScreen(boolean wake, @Nullable DozeMachine.State state, int reason) {
        mDozeLog.traceWakeDisplay(wake, reason);
        sWakeDisplaySensorState = wake;

        if (wake) {
            proximityCheckThenCall((isNear) -> {
                if (isNear != null && isNear) {
                    // In pocket, drop event.
                    return;
                }
                if (state == DozeMachine.State.DOZE) {
                    mMachine.requestState(DozeMachine.State.DOZE_AOD);
                    // Log sensor triggered
                    Optional.ofNullable(DozingUpdateUiEvent.fromReason(reason))
                            .ifPresent(uiEventEnum ->
                                    mUiEventLogger.log(uiEventEnum, getKeyguardSessionId()));
                }
            }, false /* alreadyPerformedProxCheck */, reason);
        } else {
            boolean paused = (state == DozeMachine.State.DOZE_AOD_PAUSED);
            boolean pausing = (state == DozeMachine.State.DOZE_AOD_PAUSING);

            if (!pausing && !paused) {
                mMachine.requestState(DozeMachine.State.DOZE);
                // log wake timeout
                mUiEventLogger.log(DozingUpdateUiEvent.DOZING_UPDATE_WAKE_TIMEOUT);
            }
        }
    }

    @Override
    public void transitionTo(DozeMachine.State oldState, DozeMachine.State newState) {
        if (oldState == DOZE_SUSPEND_TRIGGERS && (newState != FINISH
                && newState != UNINITIALIZED)) {
            // Register callbacks that were unregistered when we switched to
            // DOZE_SUSPEND_TRIGGERS state.
            registerCallbacks();
        }
        switch (newState) {
            case INITIALIZED:
                mAodInterruptRunnable = null;
                sWakeDisplaySensorState = true;
                registerCallbacks();
                mDozeSensors.requestTemporaryDisable();
                break;
            case DOZE:
                mAodInterruptRunnable = null;
                mWantProxSensor = false;
                mWantSensors = true;
                mWantTouchScreenSensors = true;
                mInAod = false;
                break;
            case DOZE_AOD:
                mAodInterruptRunnable = null;
                mWantProxSensor = true;
                mWantSensors = true;
                mWantTouchScreenSensors = true;
                mInAod = true;
                if (!sWakeDisplaySensorState) {
                    onWakeScreen(false, newState, DozeLog.REASON_SENSOR_WAKE_UP_PRESENCE);
                }
                loxyArmStationary();
                break;
            case DOZE_AOD_PAUSED:
            case DOZE_AOD_PAUSING:
                mWantProxSensor = true;
                break;
            case DOZE_PULSING:
            case DOZE_PULSING_WITHOUT_UI:
            case DOZE_PULSING_AUTH_UI:
            case DOZE_PULSING_BRIGHT:
                mWantProxSensor = true;
                mWantTouchScreenSensors = false;
                break;
            case DOZE_AOD_DOCKED:
                mWantProxSensor = false;
                mWantTouchScreenSensors = false;
                break;
            case DOZE_AOD_MINMODE:
                mWantProxSensor = false;
                mWantTouchScreenSensors = false;
                break;
            case DOZE_PULSE_DONE:
                mDozeSensors.requestTemporaryDisable();
                break;
            case DOZE_SUSPEND_TRIGGERS:
            case FINISH:
                stopListeningToAllTriggers();
                break;
            default:
        }
        mDozeSensors.setListening(mWantSensors, mWantTouchScreenSensors, mInAod);
    }

    private void registerCallbacks() {
        mBroadcastReceiver.register(mBroadcastDispatcher);
        mDockManager.addListener(mDockEventListener);
        mDozeHost.addCallback(mHostCallback);
        mUserTracker.addCallback(mUserChangedCallback, mContext.getMainExecutor());
    }

    private void unregisterCallbacks() {
        mBroadcastReceiver.unregister(mBroadcastDispatcher);
        mDozeHost.removeCallback(mHostCallback);
        mDockManager.removeListener(mDockEventListener);
        mUserTracker.removeCallback(mUserChangedCallback);
    }

    private void stopListeningToAllTriggers() {
        loxyDisarmFlat();
        unregisterCallbacks();
        mDozeSensors.setListening(false, false, false);
        mDozeSensors.setProxListening(false);
        mWantSensors = false;
        mWantProxSensor = false;
        mWantTouchScreenSensors = false;
        mInAod = false;
    }

    @Override
    public void onScreenState(int state) {
        mDozeSensors.onScreenState(state);
        final boolean lowPowerStateOrOff = state == Display.STATE_DOZE
                || state == Display.STATE_DOZE_SUSPEND || state == Display.STATE_OFF;
        // Loxy (12 Nov): this LCD has no doze display state; the AOD's DOZE_SUSPEND request
        // ends up as STATE_ON (DozeLog: "Display state changed to ON" in DOZE_AOD). Without
        // this the proximity sensor never listened in AOD, so the AOD never paused in a
        // pocket or face down (user: "aod hiçbir zaman kapanmıyor").
        final boolean aodAtFullPower = mInAod && state == Display.STATE_ON;
        mDozeSensors.setProxListening(mWantProxSensor && (lowPowerStateOrOff || aodAtFullPower));
        mDozeSensors.setListeningWithPowerState(mWantSensors, mWantTouchScreenSensors,
                mInAod, lowPowerStateOrOff);

        if (mAodInterruptRunnable != null && state == Display.STATE_ON) {
            mAodInterruptRunnable.run();
            mAodInterruptRunnable = null;
        }
    }

    private void requestPulse(final int reason, boolean performedProxCheck,
            Runnable onPulseSuppressedListener) {
        Assert.isMainThread();
        mDozeHost.extendPulse(reason);

        final DozeMachine.State dozeState = mMachine.getState();

        // When already pulsing we're allowed to show the wallpaper directly without
        // requesting a new pulse.
        final boolean selectiveUiPulsing = dozeState == State.DOZE_PULSING_WITHOUT_UI
                || dozeState == State.DOZE_PULSING_AUTH_UI;
        final boolean alreadyPulsing = dozeState == DozeMachine.State.DOZE_PULSING
                || selectiveUiPulsing;
        if (alreadyPulsing
                && reason == DozeLog.PULSE_REASON_SENSOR_WAKE_REACH) {
            mMachine.requestState(DozeMachine.State.DOZE_PULSING_BRIGHT);
            return;
        }

        // When already in pulsing, we can show the new Notification without requesting a new pulse.
        if (dozeState == State.DOZE_PULSING && reason == DozeLog.PULSE_REASON_NOTIFICATION) {
            return;
        }

        // When already pulsing, quick pickup and longpress gestures don't need to request
        // a new pulse
        if (alreadyPulsing
                && (reason == DozeLog.REASON_SENSOR_QUICK_PICKUP
                || reason == DozeLog.REASON_SENSOR_UDFPS_LONG_PRESS)) {
            return;
        }

        // When already showing auth UI, PULSE_REASON_FINGERPRINT_PULSE_SHOW_AUTH_UI
        // doesn't need to request a new pulse
        if ((dozeState == State.DOZE_PULSING_AUTH_UI || dozeState == State.DOZE_PULSING)
                && reason == DozeLog.PULSE_REASON_FINGERPRINT_PULSE_SHOW_AUTH_UI) {
            return;
        }

        // When already showing full aod UI, PULSE_REASON_FINGERPRINT_PULSE_SHOW_FULL_UI
        // doesn't need to request a new pulse
        if (dozeState == State.DOZE_PULSING
                && reason == DozeLog.PULSE_REASON_FINGERPRINT_PULSE_SHOW_FULL_UI) {
            return;
        }

        // When we're already pulsing and showing selective or no UI,
        // we can directly go to other pulsing states.
        if (selectiveUiPulsing) {
            if (reason == DozeLog.PULSE_REASON_FINGERPRINT_PULSE_SHOW_AUTH_UI) {
                mMachine.requestState(State.DOZE_PULSING_AUTH_UI);
            } else {
                // all other pulses should show full aod ui
                mMachine.requestState(State.DOZE_PULSING);
            }
            return;
        }

        if (!mAllowPulseTriggers || mDozeHost.isPulsePending()
                || !canPulse(dozeState, performedProxCheck)) {
            if (!mAllowPulseTriggers) {
                mDozeLog.tracePulseDropped("requestPulse - !mAllowPulseTriggers");
            } else if (mDozeHost.isPulsePending()) {
                mDozeLog.tracePulseDropped("requestPulse - pulsePending");
            } else if (!canPulse(dozeState, performedProxCheck)) {
                mDozeLog.tracePulseDropped("requestPulse - dozeState cannot pulse", dozeState);
            }
            runIfNotNull(onPulseSuppressedListener);
            return;
        }

        mDozeHost.setPulsePending(true);
        proximityCheckThenCall((isNear) -> {
            if (isNear != null && isNear) {
                // in pocket, abort pulse
                mDozeLog.tracePulseDropped("requestPulse - inPocket");
                mDozeHost.setPulsePending(false);
                runIfNotNull(onPulseSuppressedListener);
            } else {
                // not in pocket, continue pulsing
                final boolean isPulsePending = mDozeHost.isPulsePending();
                mDozeHost.setPulsePending(false);
                if (!isPulsePending || mDozeHost.isPulsingBlocked()
                        || !canPulse(dozeState, performedProxCheck)) {
                    if (!isPulsePending) {
                        mDozeLog.tracePulseDropped("continuePulseRequest - pulse no longer"
                                + " pending, pulse was cancelled before it could start"
                                + " transitioning to pulsing state.");
                    } else if (mDozeHost.isPulsingBlocked()) {
                        mDozeLog.tracePulseDropped("continuePulseRequest - pulsingBlocked");
                    } else if (!canPulse(dozeState, performedProxCheck)) {
                        mDozeLog.tracePulseDropped("continuePulseRequest"
                                + " - doze state cannot pulse", dozeState);
                    }
                    runIfNotNull(onPulseSuppressedListener);
                    return;
                }

                mMachine.requestPulse(reason);
            }
        }, !mDozeParameters.getProxCheckBeforePulse() || performedProxCheck, reason);

        // Logs request pulse reason on AOD screen.
        Optional.ofNullable(DozingUpdateUiEvent.fromReason(reason))
                .ifPresent(uiEventEnum -> mUiEventLogger.log(uiEventEnum, getKeyguardSessionId()));
    }

    private boolean canPulse(
            @Nullable DozeMachine.State dozeState,
            boolean pulsePerformedProximityCheck
    ) {
        final boolean dozePausedOrPausing = dozeState == State.DOZE_AOD_PAUSED
                || dozeState == State.DOZE_AOD_PAUSING;
        return dozeState == DozeMachine.State.DOZE
                || dozeState == DozeMachine.State.DOZE_AOD
                || dozeState == DozeMachine.State.DOZE_AOD_DOCKED
                || dozeState == DozeMachine.State.DOZE_AOD_MINMODE
                || (dozePausedOrPausing && pulsePerformedProximityCheck);
    }

    @Nullable
    private InstanceId getKeyguardSessionId() {
        return mSessionTracker.getSessionId(SESSION_KEYGUARD);
    }

    @Override
    public void dump(PrintWriter pw) {
        pw.println(" mAodInterruptRunnable=" + mAodInterruptRunnable);

        pw.print(" notificationPulseTime=");
        pw.println(Formatter.formatShortElapsedTime(mContext, mNotificationPulseTime));

        pw.println(" DozeHost#isPulsePending=" + mDozeHost.isPulsePending());
        pw.println("DozeSensors:");
        IndentingPrintWriter idpw = new IndentingPrintWriter(pw);
        idpw.increaseIndent();
        mDozeSensors.dump(idpw);
    }

    private class TriggerReceiver extends BroadcastReceiver {
        private boolean mRegistered;

        @Override
        public void onReceive(Context context, Intent intent) {
            if (PULSE_ACTION.equals(intent.getAction())) {
                if (DozeMachine.DEBUG) Log.d(TAG, "Received pulse intent");
                requestPulse(DozeLog.PULSE_REASON_INTENT, false, /* performedProxCheck */
                        null /* onPulseSuppressedListener */);
            }
        }

        public void register(BroadcastDispatcher broadcastDispatcher) {
            if (mRegistered) {
                return;
            }
            IntentFilter filter = new IntentFilter(PULSE_ACTION);
            broadcastDispatcher.registerReceiver(this, filter);
            mRegistered = true;
        }

        public void unregister(BroadcastDispatcher broadcastDispatcher) {
            if (!mRegistered) {
                return;
            }
            broadcastDispatcher.unregisterReceiver(this);
            mRegistered = false;
        }
    }

    private class DockEventListener implements DockManager.DockEventListener {
        @Override
        public void onEvent(int event) {
            if (DEBUG) Log.d(TAG, "dock event = " + event);
            switch (event) {
                case DockManager.STATE_DOCKED:
                case DockManager.STATE_DOCKED_HIDE:
                    mDozeSensors.ignoreTouchScreenSensorsSettingInterferingWithDocking(true);
                    break;
                case DockManager.STATE_NONE:
                    mDozeSensors.ignoreTouchScreenSensorsSettingInterferingWithDocking(false);
                    break;
                default:
                    // no-op
            }
        }
    }

    private DozeHost.Callback mHostCallback = new DozeHost.Callback() {
        private int mUdfpsHelpMessagesThisAodSession = 0;
        @Override
        public void onNotificationAlerted(Runnable onPulseSuppressedListener) {
            onNotification(onPulseSuppressedListener);
        }

        @Override
        public void onSideFingerprintAcquisitionStarted() {
            DozeTriggers.this.onSideFingerprintAcquisitionStarted();
        }

        @Override
        public void onFingerprintPulseWhileScreenOff(FingerprintAuthenticationStatus state) {
            mUdfpsHelpMessagesThisAodSession++;
            mDozeLog.traceFingerprintScreenOffPulseEvent(state, mUdfpsHelpMessagesThisAodSession);
            if (mUdfpsHelpMessagesThisAodSession >= 3) {
                requestPulse(DozeLog.PULSE_REASON_FINGERPRINT_PULSE_SHOW_FULL_UI, true, null);
            } else {
                requestPulse(DozeLog.PULSE_REASON_FINGERPRINT_PULSE_SHOW_AUTH_UI, true, null);
            }
        }
    };
}
