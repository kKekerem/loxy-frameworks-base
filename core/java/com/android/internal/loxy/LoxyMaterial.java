/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.internal.loxy;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.hardware.HardwareBuffer;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.ViewRootImpl;
import android.view.WindowManager;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Loxy's material, part of every {@link View} (Loxy OS, 15 Dec 2026; user: "bir buton var is glass true açınca
 * cisime cam nesnesi eklenecek. ama cam açık kapalı olsun fark etmez cismin kenarında jilet kadar ince, eğik bükük
 * olmayan düz bir şerit olacak yarı şeffafımsı en azından belli eden. ona ışık vuracak sol üstten" — "bunu
 * sistemsel olarak yapacaksın").
 *
 * <p>Two things, both drawn by the system for any view that asks:
 * <ul>
 *   <li><b>The glass</b> ({@link View#setLoxyGlass}): the view's backdrop — what is already drawn behind it in its
 *       window this frame, by HWUI's own {@code BackdropFilterDrawable} — is softened a little and bent by a lens at
 *       its rim, with a faint tint, then the view draws over it. Real content, every frame; no pictures, no tricks
 *       in the apps.</li>
 *   <li><b>The edge strip</b> ({@link View#setLoxyEdge}, always on with the glass): a razor-thin, flat (no bevel,
 *       no curve shading), semi-transparent strip exactly along the view's outline, lit from the top left: brightest
 *       where the edge faces the light, still visible elsewhere.</li>
 * </ul>
 * The shape is the view's outline. A view without one gets a continuous-corner shape (a capsule when it is small),
 * never a square. The numbers come from Loxy UI (Settings.Secure {@code loxy_cam_*}) and follow it live.
 *
 * @hide
 */
public final class LoxyMaterial {
    private static final String TAG = "LoxyMaterial";

    /** Prefix of the system settings written by Loxy UI (Ayarlar → Loxy UI → Malzemeler → Sıvı cam). */
    public static final String KEY_PREFIX = "loxy_cam_";

    /*
     * The three kinds of glass (user, 15 Dec: "camın 3 türü olsun"): clear where nothing is hard to read, light blur
     * almost everywhere, heavy blur where text would be hard to read. Each kind's blur and tint, and which kind every
     * place uses, are set one by one in Loxy UI.
     */
    /** Not glass. */
    public static final int KIND_NONE = 0;
    /** Clear: no blur (only the lens and a faint tint). */
    public static final int KIND_CLEAR = 1;
    /** Light blur: the default almost everywhere. */
    public static final int KIND_LIGHT = 2;
    /** Heavy blur: for places where text over the glass would be hard to read. */
    public static final int KIND_HEAVY = 3;

    /** Setting keys of the kinds, as Loxy UI writes them (index = kind). */
    public static final String[] KIND_KEYS = {"", "seffaf", "hafif", "yogun"};

    /**
     * Every place glass is used (LOXY_SIVI_CAM_YERLERI.md) with its default kind. Loxy UI lists these and stores the
     * user's choice as {@code loxy_cam_yer_<place>} (0 off, 1 clear, 2 light, 3 heavy).
     */
    public static final String[] PLACES = {
            "kilit_saat", "kilit_dugme", "medya_kontrol", "tutamak",
            "dock", "klasor", "sekme_cubugu", "arama", "dugme", "ses_paneli", "denetim_merkezi", "widget",
            "bildirim", "menu", "popover", "alt_sayfa", "uyari", "klavye"};
    private static final int[] PLACE_DEFAULTS = {
            KIND_CLEAR, KIND_CLEAR, KIND_CLEAR, KIND_CLEAR,
            KIND_LIGHT, KIND_LIGHT, KIND_LIGHT, KIND_LIGHT, KIND_LIGHT, KIND_LIGHT, KIND_LIGHT, KIND_LIGHT,
            KIND_HEAVY, KIND_HEAVY, KIND_HEAVY, KIND_HEAVY, KIND_HEAVY, KIND_HEAVY};

    /** The kind a place uses when the user has not chosen one. */
    public static int defaultKind(String place) {
        for (int i = 0; i < PLACES.length; i++) {
            if (PLACES[i].equals(place)) return PLACE_DEFAULTS[i];
        }
        return KIND_LIGHT;
    }

    // ------------------------------------------------------------------ shaders

    /** The glass body: applied to the backdrop snapshot (device pixels, origin at the view's top left). */
    private static final String GLASS = ""
            + "uniform shader backdrop;\n"
            + "uniform float2 uOrigin;\n"
            + "uniform float2 uSize;\n"
            + "uniform float uRadius;\n"
            + "uniform float uN;\n"
            + "uniform float uBezel;\n"
            + "uniform float uRefract;\n"
            + "uniform float uDisperse;\n"
            + "uniform float uMag;\n"
            + "uniform float uSat;\n"
            + "uniform float uLift;\n"
            + "uniform half4 uTint;\n"
            // 1 when SurfaceFlinger draws the glass over other windows: here only this window's own content is
            // bent, its transparency kept (the layer underneath shows through), no second tint
            + "uniform float uKeep;\n"
            // rounded box; super-ellipse corners when uN > 2 (continuous corner), circular when uN == 2
            + "float sdShape(float2 p, float2 b, float r) {\n"
            + "  float2 q = abs(p) - b + r;\n"
            + "  if (uN > 2.01 && q.x > 0.0 && q.y > 0.0) {\n"
            + "    float2 m = q / max(r, 1e-3);\n"
            + "    float l = pow(pow(m.x, uN) + pow(m.y, uN), 1.0 / uN);\n"
            + "    return (l - 1.0) * r + min(max(q.x, q.y), 0.0);\n"
            + "  }\n"
            + "  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half3 sat(half3 c, float s) {\n"
            + "  half l = dot(c, half3(0.2126, 0.7152, 0.0722));\n"
            + "  return mix(half3(l), c, half(s));\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 hb = uSize * 0.5;\n"
            + "  float2 p = xy - uOrigin - hb;\n"
            + "  float r = min(uRadius, min(hb.x, hb.y));\n"
            + "  float d = sdShape(p, hb, r);\n"
            // outside the shape: unchanged (the outline clip cuts it away)
            + "  if (d > 0.5) return backdrop.eval(xy);\n"
            + "  float e = 0.75;\n"
            + "  float2 g = float2(sdShape(p + float2(e, 0.0), hb, r) - sdShape(p - float2(e, 0.0), hb, r),\n"
            + "                    sdShape(p + float2(0.0, e), hb, r) - sdShape(p - float2(0.0, e), hb, r));\n"
            + "  float2 n = g / max(length(g), 1e-4);\n"
            // the lens: flat in the middle, a quarter-circle bezel at the rim bends what is behind inwards
            + "  float t = clamp(1.0 + d / max(uBezel, 1.0), 0.0, 1.0);\n"
            + "  float u = min(t, 0.985);\n"
            + "  float prof = clamp(u / sqrt(1.0 - u * u) / 3.2, 0.0, 1.0);\n"
            + "  float2 off = -n * prof * uRefract - p * uMag * (1.0 - 0.4 * t);\n"
            + "  half4 mid = backdrop.eval(xy + off);\n"
            + "  half3 col;\n"
            + "  if (uDisperse > 0.001) {\n"
            + "    float2 sp = n * prof * uRefract * 0.2 * uDisperse;\n"
            + "    col = half3(backdrop.eval(xy + off - sp).r, mid.g, backdrop.eval(xy + off + sp).b);\n"
            + "  } else {\n"
            + "    col = mid.rgb;\n"
            + "  }\n"
            + "  if (uKeep > 0.5) {\n"
            + "    half a = mid.a;\n"
            + "    if (a < 0.002) return half4(0.0);\n"
            + "    half3 u = clamp(col / a, 0.0, 1.0);\n"
            + "    u = clamp(sat(u, uSat) + half(uLift), 0.0, 1.0);\n"
            + "    return half4(u * a, a);\n"
            + "  }\n"
            + "  col = sat(col, uSat);\n"
            + "  col = clamp(col + half(uLift), 0.0, 1.0);\n"
            + "  col = mix(col, uTint.rgb, uTint.a);\n"
            + "  return half4(col, 1.0);\n"
            + "}\n";

    /**
     * The glass over OTHER windows, run by SurfaceFlinger on a layer under this window (post-process "behind"):
     * [backdrop] is what lies behind, blurred by the layer's background blur; [sharp] is the same unblurred, kept
     * outside the shape. Layer-local pixels. Uniforms are plain floats (packed in declaration order).
     */
    private static final String GLASS_SF = ""
            + "uniform shader backdrop;\n"
            + "uniform shader sharp;\n"
            + "uniform float uOx;\n"
            + "uniform float uOy;\n"
            + "uniform float uW;\n"
            + "uniform float uH;\n"
            + "uniform float uRadius;\n"
            + "uniform float uN;\n"
            + "uniform float uBezel;\n"
            + "uniform float uRefract;\n"
            + "uniform float uDisperse;\n"
            + "uniform float uMag;\n"
            + "uniform float uSat;\n"
            + "uniform float uLift;\n"
            + "uniform float uTintR;\n"
            + "uniform float uTintG;\n"
            + "uniform float uTintB;\n"
            + "uniform float uTintA;\n"
            + "uniform float uClear;\n"
            + "uniform float uAlpha;\n"
            + "float sdShape(float2 p, float2 b, float r) {\n"
            + "  float2 q = abs(p) - b + r;\n"
            + "  if (uN > 2.01 && q.x > 0.0 && q.y > 0.0) {\n"
            + "    float2 m = q / max(r, 1e-3);\n"
            + "    float l = pow(pow(m.x, uN) + pow(m.y, uN), 1.0 / uN);\n"
            + "    return (l - 1.0) * r + min(max(q.x, q.y), 0.0);\n"
            + "  }\n"
            + "  return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;\n"
            + "}\n"
            + "half3 sat(half3 c, float s) {\n"
            + "  half l = dot(c, half3(0.2126, 0.7152, 0.0722));\n"
            + "  return mix(half3(l), c, half(s));\n"
            + "}\n"
            + "half3 look(float2 q) {\n"
            + "  return uClear > 0.5 ? sharp.eval(q).rgb : backdrop.eval(q).rgb;\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 hb = float2(uW, uH) * 0.5;\n"
            + "  float2 p = xy - float2(uOx, uOy) - hb;\n"
            + "  float r = min(uRadius, min(hb.x, hb.y));\n"
            + "  float d = sdShape(p, hb, r);\n"
            + "  half4 outside = sharp.eval(xy);\n"
            + "  if (d > 1.0) return outside;\n"
            + "  float e = 0.75;\n"
            + "  float2 g = float2(sdShape(p + float2(e, 0.0), hb, r) - sdShape(p - float2(e, 0.0), hb, r),\n"
            + "                    sdShape(p + float2(0.0, e), hb, r) - sdShape(p - float2(0.0, e), hb, r));\n"
            + "  float2 n = g / max(length(g), 1e-4);\n"
            + "  float t = clamp(1.0 + d / max(uBezel, 1.0), 0.0, 1.0);\n"
            + "  float u = min(t, 0.985);\n"
            + "  float prof = clamp(u / sqrt(1.0 - u * u) / 3.2, 0.0, 1.0);\n"
            + "  float2 off = -n * prof * uRefract - p * uMag * (1.0 - 0.4 * t);\n"
            + "  half3 col;\n"
            + "  if (uDisperse > 0.001) {\n"
            + "    float2 sp = n * prof * uRefract * 0.2 * uDisperse;\n"
            + "    col = half3(look(xy + off - sp).r, look(xy + off).g, look(xy + off + sp).b);\n"
            + "  } else {\n"
            + "    col = look(xy + off);\n"
            + "  }\n"
            + "  col = sat(col, uSat);\n"
            + "  col = clamp(col + half(uLift), 0.0, 1.0);\n"
            + "  col = mix(col, half3(uTintR, uTintG, uTintB), half(uTintA));\n"
            + "  half cov = half(clamp(0.5 - d, 0.0, 1.0) * uAlpha);\n"
            + "  return mix(outside, half4(col, 1.0), cov);\n"
            + "}\n";

    /** The SurfaceFlinger handle of GLASS_SF in this process; null where it cannot be registered. */
    private static IBinder sSfShader;
    private static boolean sSfTried;

    private static IBinder sfShader() {
        synchronized (LoxyMaterial.class) {
            if (!sSfTried) {
                sSfTried = true;
                try {
                    // needs READ_FRAME_BUFFER (system and platform-signed apps: SystemUI, Loxy Ev, Settings)
                    sSfShader = SurfaceControl.registerShader("loxy_glass", GLASS_SF);
                } catch (Throwable t) {
                    sSfShader = null;
                }
                if (sSfShader == null) Log.i(TAG, "glass over other windows unavailable in this process");
            }
            return sSfShader;
        }
    }

    /**
     * 259: the glass over OTHER windows in a FREE shape (the lock clock's numerals; any outline path that is not a
     * rounded box). [shape] is this layer's own buffer, one pixel per layer pixel: r the coverage, g the signed distance
     * to the edge (0.5 on it, 1 at uBezel inside, 0 at uBezel outside). The same lens as GLASS_SF, read from the mask;
     * the razor-thin edge strip lit from the top left and a faint shadow away from the light are drawn here too.
     */
    private static final String GLASS_SF_MASK = ""
            + "uniform shader backdrop;\n"
            + "uniform shader sharp;\n"
            + "uniform shader shape;\n"
            + "uniform float uDp;\n"
            + "uniform float uBezel;\n"
            + "uniform float uRefract;\n"
            + "uniform float uDisperse;\n"
            + "uniform float uSat;\n"
            + "uniform float uLift;\n"
            + "uniform float uTintR;\n"
            + "uniform float uTintG;\n"
            + "uniform float uTintB;\n"
            + "uniform float uTintA;\n"
            + "uniform float uClear;\n"
            + "uniform float uLightX;\n"
            + "uniform float uLightY;\n"
            + "uniform float uEdgeW;\n"
            + "uniform float uEdgeGain;\n"
            + "uniform float uEdgeBack;\n"
            + "uniform float uEdgeShift;\n"
            + "uniform float uShadow;\n"
            + "uniform float uAlpha;\n"
            + "half3 sat(half3 c, float s) {\n"
            + "  half l = dot(c, half3(0.2126, 0.7152, 0.0722));\n"
            + "  return mix(half3(l), c, half(s));\n"
            + "}\n"
            + "half3 look(float2 q) {\n"
            + "  return uClear > 0.5 ? sharp.eval(q).rgb : backdrop.eval(q).rgb;\n"
            + "}\n"
            + "float sdAt(float2 q) {\n"
            + "  return (float(shape.eval(q).g) - 0.5) * 2.0 * uBezel;\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  half4 outside = sharp.eval(xy);\n"
            + "  half4 m = shape.eval(xy);\n"
            + "  float cover = float(m.r);\n"
            + "  float2 L = float2(uLightX, uLightY);\n"
            + "  if (cover < 0.004) {\n"
            + "    if (uShadow <= 0.0) return outside;\n"
            + "    float sh = smoothstep(0.42, 0.62, float(shape.eval(xy - L * 3.0 * uDp).g));\n"
            + "    float sa = clamp(sh * uShadow * uAlpha, 0.0, 1.0);\n"
            + "    return half4(outside.rgb * half(1.0 - sa), outside.a);\n"
            + "  }\n"
            + "  float sd = (float(m.g) - 0.5) * 2.0 * uBezel;\n"
            + "  float2 g = float2(sdAt(xy + float2(1.0, 0.0)) - sdAt(xy - float2(1.0, 0.0)),\n"
            + "                    sdAt(xy + float2(0.0, 1.0)) - sdAt(xy - float2(0.0, 1.0)));\n"
            + "  float2 n = -g / max(length(g), 1e-4);\n"
            + "  float t = clamp(1.0 - sd / max(uBezel, 1.0), 0.0, 1.0);\n"
            + "  float u = min(t, 0.985);\n"
            + "  float prof = clamp(u / sqrt(1.0 - u * u) / 3.2, 0.0, 1.0);\n"
            + "  float2 off = -n * prof * uRefract;\n"
            + "  half3 col;\n"
            + "  if (uDisperse > 0.001) {\n"
            + "    float2 sp = n * prof * uRefract * 0.2 * uDisperse;\n"
            + "    col = half3(look(xy + off - sp).r, look(xy + off).g, look(xy + off + sp).b);\n"
            + "  } else {\n"
            + "    col = look(xy + off);\n"
            + "  }\n"
            + "  col = sat(col, uSat);\n"
            + "  col = clamp(col + half(uLift), 0.0, 1.0);\n"
            + "  col = mix(col, half3(uTintR, uTintG, uTintB), half(uTintA));\n"
            + "  float facing = max(0.0, dot(n, -L));\n"
            + "  float away = max(0.0, dot(n, L));\n"
            + "  float band = clamp(uEdgeW + 0.5 - sd, 0.0, 1.0);\n"
            + "  if (band > 0.001) {\n"
            + "    half h = half(clamp(uEdgeGain * pow(facing, 1.6) + uEdgeBack * pow(away, 1.6), 0.0, 1.0));\n"
            + "    half l = dot(col, half3(0.2126, 0.7152, 0.0722));\n"
            + "    half s = half(uEdgeShift);\n"
            + "    half3 o;\n"
            + "    if (l > 0.62) { o = col * (1.0 - s * (1.0 - 0.6 * h)); }\n"
            + "    else { o = col + (1.0 - col) * min(s + h, 1.0); }\n"
            + "    col = mix(col, o, half(band));\n"
            + "  }\n"
            + "  half a = half(clamp(cover, 0.0, 1.0) * uAlpha);\n"
            + "  return mix(outside, half4(col, 1.0), a);\n"
            + "}\n";

    private static IBinder sSfMaskShader;
    private static boolean sSfMaskTried;

    /** The SurfaceFlinger handle of GLASS_SF_MASK in this process; null where it cannot be registered. */
    private static IBinder sfMaskShader() {
        synchronized (LoxyMaterial.class) {
            if (!sSfMaskTried) {
                sSfMaskTried = true;
                try {
                    sSfMaskShader = SurfaceControl.registerShader("loxy_glass_mask", GLASS_SF_MASK);
                } catch (Throwable t) {
                    sSfMaskShader = null;
                }
                if (sSfMaskShader == null) Log.i(TAG, "free-shape glass over other windows unavailable here");
            }
            return sSfMaskShader;
        }
    }

    /** 259: the shadow of a free-shaped glass. 0 since item 268 (user, 16 Dec: "gölge efekti felan yok"). */
    private static final float FREE_SHADOW = 0f;

    /** One worker for the masks of free-shaped glass (their distance field is not built on the UI thread). */
    private static java.util.concurrent.ExecutorService sMaskExec;

    private static synchronized java.util.concurrent.ExecutorService maskExec() {
        if (sMaskExec == null) {
            sMaskExec = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "LoxyGlassMask");
                t.setDaemon(true);
                return t;
            });
        }
        return sMaskExec;
    }

    /**
     * The edge strip's light: the outline's outward normal against a light from the top left. Gives only how much
     * light falls on each point of the edge (in red); the colour comes from {@link #EDGE_BLEND}.
     */
    private static final String EDGE = ""
            + "uniform float2 uSize;\n"
            + "uniform float uRadius;\n"
            + "uniform float2 uLight;\n"
            + "uniform float uGain;\n"
            + "uniform float uBack;\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 hb = uSize * 0.5;\n"
            + "  float2 p = xy - hb;\n"
            + "  float r = min(uRadius, min(hb.x, hb.y));\n"
            + "  float2 q = abs(p) - (hb - r);\n"
            + "  float2 n;\n"
            + "  if (q.x > 0.0 && q.y > 0.0) { n = normalize(q); }\n"
            + "  else if (q.x > q.y) { n = float2(1.0, 0.0); }\n"
            + "  else { n = float2(0.0, 1.0); }\n"
            + "  n *= float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);\n"
            + "  float2 l = normalize(uLight);\n"
            + "  float facing = max(0.0, dot(n, -l));\n"
            + "  float back = max(0.0, dot(n, l));\n"
            + "  half h = half(clamp(uGain * pow(facing, 1.6) + uBack * pow(back, 1.6), 0.0, 1.0));\n"
            + "  return half4(h, h, h, 1.0);\n"
            + "}\n";

    /**
     * The edge strip's colour (user, 15 Dec: "kendini belli edecek ama kalınlıkla değil renkle. beyazsa beyazın çok
     * az değişik tonu"): a slightly shifted tone of whatever is under the strip — a touch deeper on a light surface,
     * a touch lighter on a dark one, so white gets an off-white edge and blue a lighter blue. The light from the top
     * left lifts it where it falls. Reads the destination (a runtime blender).
     */
    private static final String EDGE_BLEND = ""
            + "uniform float uShift;\n"
            + "half4 main(half4 src, half4 dst) {\n"
            + "  half a = dst.a;\n"
            + "  half3 c = a > 0.002 ? dst.rgb / a : half3(0.5);\n"
            + "  half l = dot(c, half3(0.2126, 0.7152, 0.0722));\n"
            + "  half h = src.r;\n"
            + "  half s = half(uShift);\n"
            + "  half3 o;\n"
            // light surfaces: a little deeper, less so where the light falls
            + "  if (l > 0.62) { o = c * (1.0 - s * (1.0 - 0.6 * h)); }\n"
            // dark surfaces: a little lighter, much lighter where the light falls
            + "  else { o = c + (1.0 - c) * min(s + h, 1.0); }\n"
            + "  half oa = max(a, 0.35);\n"
            + "  return half4(o * oa, oa);\n"
            + "}\n";

    // ------------------------------------------------------------------ the numbers (Loxy UI)

    /**
     * The values of Loxy UI → Malzemeler → Sıvı cam. Defaults (item 268, user 16 Dec: "sadece jilet kadar ince bi
     * çerçeve var kenarda. onun üstünden ışık vuruyo ve o ışık sadece ama sadece o çerçevede kalıyo gölge efekti
     * felan yok. az sade ol"): the light lives only in the razor-thin strip; no shadow, no lift, no bevel shading, no
     * tint on clear glass. The liquid bending at the edge stays (19:19: "liquid glass değil ki düz blur, düzelt").
     * The knobs stay in Loxy UI.
     */
    static final class Params {
        float bezelDp = 16f;
        float refractDp = 16f;
        /** Blur (dp) and tint (%) of each kind (index = kind; 0 unused). */
        // user, 15 Dec: the light kind 25 % less blurred than 1.5 dp
        final float[] kindBlurDp = {0f, 0f, 1.125f, 10f};
        final float[] kindTintPct = {0f, 0f, 2f, 10f};
        /** The user's kind per place (absent: the place's default). */
        final java.util.HashMap<String, Integer> places = new java.util.HashMap<>();
        float dispersion = 0.3f;
        float saturation = 1.15f;
        float magnify = 0f;
        float lift = 0f;
        float lightDeg = 45f;
        float edgeGain = 1f;
        float edgeWidthDp = 0.5f;
        /** The strip's tone shift from what is under it (0.07 = 7 %). */
        float edgeShift = 0.07f;
        /** A weaker light from the bottom right (user's choice D, 15 Dec: light from the top left + a counter light). */
        float edgeBack = 0.5f;

        int kindFor(String place) {
            Integer k = places.get(place);
            return k != null ? Math.max(KIND_NONE, Math.min(KIND_HEAVY, k)) : defaultKind(place);
        }
    }

    private static volatile Params sParams;
    private static boolean sObserving;
    private static final Set<LoxyMaterial> sLive = Collections.newSetFromMap(new WeakHashMap<>());

    private static float read(ContentResolver cr, String key, float def, float scale) {
        try {
            String s = Settings.Secure.getString(cr, KEY_PREFIX + key);
            if (s == null || s.isEmpty()) return def;
            return Float.parseFloat(s.trim()) / scale;
        } catch (RuntimeException e) {
            return def;
        }
    }

    private static Params load(Context c) {
        Params p = new Params();
        ContentResolver cr = c.getContentResolver();
        if (cr == null) return p;
        p.bezelDp = read(cr, "kalinlik", p.bezelDp, 1f);
        p.refractDp = read(cr, "kirilma", p.refractDp, 1f);
        // blur in tenths of a dp (15 = 1.5 dp); "bulaniklik" is the older single knob = the light kind
        float oldLight = read(cr, "bulaniklik", p.kindBlurDp[KIND_LIGHT], 10f);
        float oldTint = read(cr, "ton", p.kindTintPct[KIND_LIGHT], 1f);
        for (int k = KIND_CLEAR; k <= KIND_HEAVY; k++) {
            float defBlur = k == KIND_LIGHT ? oldLight : p.kindBlurDp[k];
            float defTint = k == KIND_LIGHT ? oldTint : p.kindTintPct[k];
            p.kindBlurDp[k] = read(cr, "bulaniklik_" + KIND_KEYS[k], defBlur, 10f);
            p.kindTintPct[k] = read(cr, "ton_" + KIND_KEYS[k], defTint, 1f);
        }
        for (String place : PLACES) {
            float k = read(cr, "yer_" + place, -1f, 1f);
            if (k >= 0f) p.places.put(place, (int) k);
        }
        p.dispersion = read(cr, "ayrisma", p.dispersion, 100f);
        p.saturation = read(cr, "doygunluk", p.saturation, 100f);
        p.magnify = read(cr, "buyutme", p.magnify, 1000f);
        p.lift = read(cr, "aydinlik", p.lift, 1000f);
        p.lightDeg = read(cr, "isik", p.lightDeg, 1f);
        p.edgeGain = read(cr, "serit", p.edgeGain, 100f);
        p.edgeWidthDp = read(cr, "serit_eni", p.edgeWidthDp, 100f);
        p.edgeShift = read(cr, "serit_ton", p.edgeShift, 100f);
        p.edgeBack = read(cr, "serit_karsi", p.edgeBack, 100f);
        return p;
    }

    private static Params params(Context c) {
        Params p = sParams;
        if (p != null) return p;
        synchronized (LoxyMaterial.class) {
            if (sParams == null) {
                Context app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
                sParams = load(app);
                observe(app);
            }
            return sParams;
        }
    }

    /** Follows Loxy UI: a changed knob rebuilds every live material of this process. */
    private static void observe(Context app) {
        if (sObserving || Looper.getMainLooper() == null) return;
        sObserving = true;
        try {
            ContentObserver o = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean self) {
                    sParams = load(app);
                    ArrayList<LoxyMaterial> live;
                    synchronized (sLive) {
                        live = new ArrayList<>(sLive);
                    }
                    for (LoxyMaterial m : live) m.refresh();
                }
            };
            ArrayList<String> keys = new ArrayList<>(java.util.Arrays.asList("kalinlik", "kirilma",
                    "bulaniklik", "ayrisma", "doygunluk", "buyutme", "aydinlik", "ton", "isik", "serit",
                    "serit_eni", "serit_ton", "serit_karsi"));
            for (int k = KIND_CLEAR; k <= KIND_HEAVY; k++) {
                keys.add("bulaniklik_" + KIND_KEYS[k]);
                keys.add("ton_" + KIND_KEYS[k]);
            }
            for (String place : PLACES) keys.add("yer_" + place);
            for (String k : keys) {
                app.getContentResolver().registerContentObserver(
                        Settings.Secure.getUriFor(KEY_PREFIX + k), false, o);
            }
        } catch (RuntimeException e) {
            // no settings access in this process: the defaults stay
            Log.w(TAG, "Loxy UI glass settings not followed here: " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ per view

    private final View mView;
    /** Glass now (the resolved kind is not KIND_NONE). */
    private boolean mGlass;
    /** The kind asked for directly (setKind), or KIND_NONE. */
    private int mKind;
    /** The place asked for (setPlace): its kind comes from Loxy UI. Null when a kind was asked for directly. */
    private String mPlace;
    /** The kind in use now. */
    private int mEffKind;
    private boolean mEdge;
    private boolean mOwnShape;
    private ViewOutlineProvider mPrevProvider;
    private boolean mPrevClip;
    private boolean mClipOwned;
    private boolean mEffectSet;
    /** What the effect was last built from: rebuilt only when one of these changes. */
    private Params mBuiltParams;
    private float mBuiltW = -1f;
    private float mBuiltH;
    private float mBuiltR;
    private boolean mBuiltDark;
    private int mBuiltKind;
    /** 258: the colour inside the glass (Apple's glassProminent); 0 = the neutral glass. */
    private int mTintColor;
    private int mBuiltTint;
    /**
     * 259: the outline is a free shape (a path that is not convex: the lock clock's numerals), not a rounded box.
     * Over other windows its glass then takes the shape from a mask (mMaskBuf) built off the UI thread.
     */
    private boolean mFree;
    private boolean mMaskDirty = true;
    /** The newest mask asked for; an older one arriving late is dropped. */
    private int mMaskAsked;
    /** Bumped when a new mask is in use (the lens numbers are rebuilt with it). */
    private int mMaskGen;
    private int mBuiltMaskGen;
    private HardwareBuffer mMaskBuf;
    private float mMaskBezel = 1f;
    private boolean mDirty = true;

    private final Outline mOutline = new Outline();
    private final Path mPath = new Path();
    private final Path mLocal = new Path();
    private final RectF mRect = new RectF();
    private float mRadius;
    private boolean mContinuous;
    private int mW;
    private int mH;

    private RuntimeShader mGlassShader;
    private RuntimeShader mEdgeShader;
    private android.graphics.RuntimeXfermode mEdgeBlend;
    private boolean mNoBlend;
    private Paint mEdgePaint;

    /** The view's own render node (its position on screen each frame, for the layer over other windows). */
    private final RenderNode mNode;
    /** The glass over other windows (a SurfaceFlinger layer under this window), when there is any. */
    private Sf mSf;
    private int mSfBlur;
    private float mSfCorner;
    private byte[] mSfUniforms;
    private float mSfAlpha = 1f;
    private final RectF mSfShape = new RectF();
    /** The window shows what is behind it: in-window glass then keeps its transparency, never paints it over. */
    private boolean mSeeThrough;

    public LoxyMaterial(View v, RenderNode node) {
        mView = v;
        mNode = node;
    }

    /** View: attached to a window. */
    public void onAttached() {
        syncSf();
    }

    /** View: leaving its window. */
    public void onDetached() {
        if (mSf != null) mSf.detach();
    }

    public boolean isGlass() {
        return mGlass;
    }

    public boolean isEdge() {
        return mEdge || mGlass;
    }

    /** The kind in use now (KIND_NONE when not glass). */
    public int getKind() {
        return mEffKind;
    }

    /** The place this view was given, or null. */
    public String getPlace() {
        return mPlace;
    }

    /** Glass on (the light kind) or off. The edge strip comes with it. */
    public void setGlass(boolean on) {
        setKind(on ? KIND_LIGHT : KIND_NONE);
    }

    /** One of KIND_NONE, KIND_CLEAR, KIND_LIGHT, KIND_HEAVY, chosen by the caller. */
    public void setKind(int kind) {
        mPlace = null;
        mKind = Math.max(KIND_NONE, Math.min(KIND_HEAVY, kind));
        resolve();
    }

    /** 258: the colour inside the glass (Apple's glassProminent); 0 takes it out (neutral glass). */
    public void setTint(int color) {
        if (color == mTintColor) return;
        mTintColor = color;
        if (mGlass) {
            update();
            mView.invalidate();
        }
    }

    /** Glass whose kind the user chooses for this place in Loxy UI (one of {@link #PLACES}); null takes it off. */
    public void setPlace(String place) {
        mPlace = place;
        mKind = KIND_NONE;
        resolve();
    }

    /** Works out the kind in use and brings everything in line with it. */
    private void resolve() {
        int k = mPlace != null ? params(mView.getContext()).kindFor(mPlace) : mKind;
        boolean on = k != KIND_NONE;
        boolean changed = k != mEffKind;
        mEffKind = k;
        if (on != mGlass) {
            mGlass = on;
            apply();
        }
        if (changed) {
            mBuiltW = -1f;
            mDirty = true;
            if (mGlass) update();
            mView.invalidate();
        }
    }

    /** The edge strip alone (an object that is not glass still shows its edge). */
    public void setEdge(boolean on) {
        if (on == mEdge) return;
        mEdge = on;
        apply();
        mView.invalidate();
    }

    /** View: the size changed. */
    public void onSizeChanged() {
        mDirty = true;
        if (!isEdge()) return;
        checkShape();
        if (mGlass) update();
    }

    /** View: the outline was rebuilt. */
    public void onOutlineChanged() {
        mDirty = true;
        if (!isEdge()) return;
        checkShape();
        if (mGlass) update();
    }

    /** Rebuilds from the current numbers (Loxy UI changed, or the theme). */
    void refresh() {
        Runnable r = () -> {
            mDirty = true;
            mBuiltW = -1f;
            if (mPlace != null) resolve();
            if (mGlass) update();
            mView.invalidate();
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else mView.post(r);
    }

    /** Brings shape, clip, effect and registration in line with mGlass / mEdge. */
    private void apply() {
        boolean any = mGlass || mEdge;
        synchronized (sLive) {
            if (any) sLive.add(this);
            else sLive.remove(this);
        }
        if (any) {
            checkShape();
        } else if (mOwnShape) {
            mOwnShape = false;
            mView.setOutlineProvider(mPrevProvider);
        }
        clip();
        if (!mGlass && mEffectSet) {
            mView.setBackdropRenderEffect(null);
            mEffectSet = false;
            mBuiltW = -1f;
        }
        syncSf();
        mDirty = true;
    }

    /**
     * Glass in a see-through window (the home screen over the wallpaper, a panel over apps) also needs what lies
     * behind the window: a SurfaceFlinger layer under it does that part. Opaque windows need none.
     */
    private void syncSf() {
        // kill switch: setprop persist.loxy.cam.sf false → glass only inside its own window, as before
        mSeeThrough = mView.isAttachedToWindow() && seeThroughWindow();
        boolean want = mGlass && mSeeThrough
                && SystemProperties.getBoolean("persist.loxy.cam.sf", true) && sfShader() != null;
        if (want) {
            if (mSf == null) mSf = new Sf();
            if (!mSf.attached()) {
                mSf.attach();
                mBuiltW = -1f;
                if (mGlass) update();
            }
        } else if (mSf != null && mSf.attached()) {
            mSf.detach();
            mBuiltW = -1f;
            if (mGlass) update();
        }
    }

    private boolean seeThroughWindow() {
        android.view.ViewGroup.LayoutParams lp = mView.getRootView().getLayoutParams();
        if (!(lp instanceof WindowManager.LayoutParams)) return false;
        WindowManager.LayoutParams w = (WindowManager.LayoutParams) lp;
        return (w.flags & WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0
                || PixelFormat.formatHasAlpha(w.format);
    }

    /**
     * Glass is cut to its shape; so is a view whose own shape was square (its square background must not show).
     * The view's own clip setting comes back when neither holds.
     */
    private void clip() {
        boolean want = mGlass || mOwnShape;
        if (want && !mClipOwned) {
            mPrevClip = mView.getClipToOutline();
            mClipOwned = true;
            mView.setClipToOutline(true);
        } else if (!want && mClipOwned) {
            mClipOwned = false;
            mView.setClipToOutline(mPrevClip);
        }
    }

    /**
     * Never a square: a laid-out view whose outline is empty or a plain rectangle gets the continuous-corner shape
     * (a capsule when small). Views not laid out yet are decided at their first size.
     */
    private void checkShape() {
        if (mOwnShape) return;
        if (mView.getWidth() <= 0 || mView.getHeight() <= 0) return;
        ViewOutlineProvider prov = mView.getOutlineProvider();
        boolean square = true;
        if (prov != null) {
            mOutline.setEmpty();
            prov.getOutline(mView, mOutline);
            if (mOutline.mMode == Outline.MODE_PATH) {
                square = false;
            } else if (mOutline.mMode == Outline.MODE_ROUND_RECT) {
                square = mOutline.mRadius < 0.5f;
            }
        }
        if (square) {
            mPrevProvider = prov;
            mOwnShape = true;
            mView.setOutlineProvider(SHAPE);
            clip();
        }
    }

    /** The shape of this view now, from its outline (into mPath, mRect, mRadius, mContinuous). */
    private boolean measure() {
        int w = mView.getWidth();
        int h = mView.getHeight();
        if (w <= 0 || h <= 0) return false;
        if (!mDirty && w == mW && h == mH) return true;
        mW = w;
        mH = h;
        mDirty = false;
        mOutline.setEmpty();
        mOutline.setAlpha(1f);
        ViewOutlineProvider prov = mView.getOutlineProvider();
        if (prov != null) prov.getOutline(mView, mOutline);
        mPath.reset();
        float d = mView.getResources().getDisplayMetrics().density;
        mFree = false;
        if (mOutline.mMode == Outline.MODE_ROUND_RECT) {
            mRect.set(mOutline.mRect);
            mRadius = Math.max(0f, mOutline.mRadius);
            // 16 Dec (Anayasa Madde 19: G2 corners, a plain circular arc is forbidden): a rounded-rect outline gets
            // the continuous corner of the same radius. It lies inside the circular one (touching at 45 degrees),
            // so the view's clip never cuts it. Capsules and circles, and radii a continuous corner cannot reach
            // (more than half / 1.528: it would poke outside the clip), keep their round ends.
            float half = Math.min(mRect.width(), mRect.height()) / 2f;
            mContinuous = mRadius >= 0.5f && mRadius <= half / 1.52866483f;
            if (mContinuous) {
                shapePath(mPath, mRect, mRadius);
            } else {
                mPath.addRoundRect(mRect, mRadius, mRadius, Path.Direction.CW);
            }
        } else if (mOutline.mMode == Outline.MODE_PATH && mOutline.mPath != null) {
            mPath.set(mOutline.mPath);
            mPath.computeBounds(mRect, true);
            // 259: a path that is not convex (several contours, holes: numerals, letters) is a free shape
            @SuppressWarnings("deprecation")
            boolean free = !mPath.isConvex();
            mFree = free;
            if (free) {
                mRadius = 0f;
                mContinuous = false;
                mMaskDirty = true;
                return !mRect.isEmpty();
            }
            // a drawn shape (continuous corners): its corner, estimated for the lens
            mRadius = Math.min(mRect.width(), mRect.height()) * 0.22f;
            mContinuous = true;
        } else {
            mRect.set(0, 0, w, h);
            mRadius = defaultRadius(w, h, d);
            mContinuous = mRadius < Math.min(w, h) / 2f - 0.5f;
            shapePath(mPath, mRect, mRadius);
        }
        return !mRect.isEmpty();
    }

    /** Builds and sets the backdrop effect for the current shape and numbers. */
    private void update() {
        if (!mGlass) return;
        if (!measure()) return;
        Context c = mView.getContext();
        Params p = params(c);
        float d = mView.getResources().getDisplayMetrics().density;
        boolean dark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        int kind = Math.max(KIND_CLEAR, mEffKind);
        if (mEffectSet && p == mBuiltParams && dark == mBuiltDark && kind == mBuiltKind && mBuiltW == mRect.width()
                && mBuiltH == mRect.height() && mBuiltR == mRadius && mBuiltTint == mTintColor
                && !(mFree && mMaskDirty) && mBuiltMaskGen == mMaskGen) {
            return;
        }
        try {
            if (mGlassShader == null) mGlassShader = new RuntimeShader(GLASS);
            RuntimeShader s = mGlassShader;
            float half = Math.min(mRect.width(), mRect.height()) / 2f;
            // the rim fits the object: never more than 80 % of its half size, the bend shrinks with it
            float bez = Math.min(p.bezelDp * d, half * 0.8f);
            float k = p.bezelDp > 0f ? bez / (p.bezelDp * d) : 1f;
            s.setFloatUniform("uOrigin", mRect.left, mRect.top);
            s.setFloatUniform("uSize", mRect.width(), mRect.height());
            s.setFloatUniform("uRadius", mRadius);
            s.setFloatUniform("uN", mContinuous ? 4f : 2f);
            s.setFloatUniform("uBezel", bez);
            s.setFloatUniform("uRefract", p.refractDp * d * Math.max(0.55f, k));
            s.setFloatUniform("uDisperse", half < 30f * d ? p.dispersion * 0.4f : p.dispersion);
            s.setFloatUniform("uMag", p.magnify);
            s.setFloatUniform("uSat", p.saturation);
            s.setFloatUniform("uLift", p.lift);
            float ta = Math.max(0f, Math.min(1f, p.kindTintPct[kind] / 100f));
            // 258: a coloured glass carries its colour inside (strong enough to read as the button's colour, the
            // backdrop still bends through it), the same in both themes
            boolean tinted = android.graphics.Color.alpha(mTintColor) > 0;
            float cr = android.graphics.Color.red(mTintColor) / 255f;
            float cg = android.graphics.Color.green(mTintColor) / 255f;
            float cb = android.graphics.Color.blue(mTintColor) / 255f;
            float cA = Math.max(ta, 0.72f * android.graphics.Color.alpha(mTintColor) / 255f);
            if (tinted) s.setFloatUniform("uTint", cr, cg, cb, cA);
            else if (dark) s.setFloatUniform("uTint", 0f, 0f, 0f, ta);
            else s.setFloatUniform("uTint", 1f, 1f, 1f, ta * 1.4f);
            boolean sf = mSf != null && mSf.attached();
            // in a see-through window the in-window part never paints over what is behind (even past the layer bound)
            s.setFloatUniform("uKeep", sf || mSeeThrough ? 1f : 0f);
            if (sf) {
                // the same lens over what lies behind the window, by SurfaceFlinger
                float tr = dark ? 0f : 1f;
                float tA = dark ? ta : Math.min(1f, ta * 1.4f);
                float tg = tr;
                float tb = tr;
                if (tinted) {
                    tr = cr;
                    tg = cg;
                    tb = cb;
                    tA = cA;
                }
                mSfBlur = Math.round(p.kindBlurDp[kind] * d);
                if (mFree) {
                    // 259: a free shape: the mask layer (its distance field is built off the UI thread)
                    if (mMaskDirty) askMask(p, d);
                    mSfCorner = 0f;
                    // the whole view: the shadow reaches past the shape
                    mSfShape.set(0, 0, mW, mH);
                    double la = Math.toRadians(p.lightDeg);
                    float kb = p.bezelDp > 0f ? mMaskBezel / (p.bezelDp * d) : 1f;
                    mSfUniforms = floats(d, mMaskBezel, p.refractDp * d * Math.max(0.55f, Math.min(1f, kb)),
                            mMaskBezel < 30f * d ? p.dispersion * 0.4f : p.dispersion, p.saturation, p.lift,
                            tr, tg, tb, tA, kind == KIND_CLEAR ? 1f : 0f, (float) Math.cos(la), (float) Math.sin(la),
                            Math.max(1f, p.edgeWidthDp * d), 0.45f * p.edgeGain, 0.45f * p.edgeBack, p.edgeShift,
                            FREE_SHADOW, mSfAlpha);
                    if (mMaskBuf != null) mSf.push();
                } else {
                // a circular corner inside the continuous one (the shader draws the exact shape, this only bounds the blur)
                mSfCorner = mContinuous ? mRadius * 0.5f : mRadius;
                mSfShape.set(mRect);
                mSfUniforms = floats(mRect.left, mRect.top, mRect.width(), mRect.height(), mRadius,
                        mContinuous ? 4f : 2f, bez, p.refractDp * d * Math.max(0.55f, k),
                        half < 30f * d ? p.dispersion * 0.4f : p.dispersion, p.magnify, p.saturation, p.lift,
                        tr, tg, tb, tA, kind == KIND_CLEAR ? 1f : 0f, mSfAlpha);
                mSf.push();
                }
            }
            RenderEffect e = RenderEffect.createRuntimeShaderEffect(s, "backdrop");
            float blur = p.kindBlurDp[kind] * d;
            if (blur >= 0.5f) {
                e = RenderEffect.createChainEffect(e,
                        RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP));
            }
            mView.setBackdropRenderEffect(e);
            mEffectSet = true;
            mBuiltParams = p;
            mBuiltDark = dark;
            mBuiltKind = kind;
            mBuiltTint = mTintColor;
            mBuiltMaskGen = mMaskGen;
            mBuiltW = mRect.width();
            mBuiltH = mRect.height();
            mBuiltR = mRadius;
        } catch (RuntimeException ex) {
            // no runtime shaders here (very old GPU paths): the edge strip alone
            Log.w(TAG, "glass unavailable: " + ex.getMessage());
            if (mEffectSet) {
                mView.setBackdropRenderEffect(null);
                mEffectSet = false;
            }
        }
    }

    /**
     * 259: asks for the mask of the current free shape (coverage + signed distance) off the UI thread; it is put in
     * use, and the lens numbers rebuilt, when it arrives (an older answer is dropped).
     */
    private void askMask(Params p, float d) {
        mMaskDirty = false;
        final int ask = ++mMaskAsked;
        final int w = mW;
        final int h = mH;
        if (w <= 0 || h <= 0 || (long) w * h > 6_000_000L) return;
        final Path shape = new Path(mPath);
        final float bezelMax = Math.max(1f, p.bezelDp * d);
        maskExec().execute(() -> {
            final float[] bez = new float[1];
            final HardwareBuffer buf = makeMask(shape, w, h, bezelMax, bez);
            mView.post(() -> {
                if (ask != mMaskAsked || buf == null) {
                    if (buf != null) buf.close();
                    return;
                }
                HardwareBuffer old = mMaskBuf;
                mMaskBuf = buf;
                mMaskBezel = bez[0];
                mMaskGen++;
                if (old != null) old.close();
                if (mGlass) update();
                mView.invalidate();
            });
        });
    }

    private static final float FAR = 1e20f;
    // the worker's arrays (one worker thread: never shared)
    private static float[] sIn;
    private static float[] sOut;
    private static int[] sPx;
    private static double[] sF;
    private static double[] sD;
    private static int[] sV;
    private static double[] sZ;

    /**
     * The mask of [shape] at w x h: r the coverage, g the signed distance to the edge (exact Euclidean, Felzenszwalb;
     * sub-pixel on the anti-aliased rim) mapped as 0.5 + d / (2 bezel). The rim is never deeper than 85 % of the
     * deepest inside point (a thin stroke is not all rim). Worker thread.
     */
    private static HardwareBuffer makeMask(Path shape, int w, int h, float bezelMax, float[] bezOut) {
        try {
            Bitmap cov = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8);
            Canvas cc = new Canvas(cov);
            cc.drawPath(shape, new Paint(Paint.ANTI_ALIAS_FLAG));
            int stride = cov.getRowBytes();
            byte[] a = new byte[stride * h];
            cov.copyPixelsToBuffer(ByteBuffer.wrap(a));
            cov.recycle();
            int n = w * h;
            if (sIn == null || sIn.length < n) {
                sIn = new float[n];
                sOut = new float[n];
                sPx = new int[n];
            }
            int m = Math.max(w, h);
            if (sF == null || sF.length < m) {
                sF = new double[m];
                sD = new double[m];
                sV = new int[m];
                sZ = new double[m + 1];
            }
            float[] in = sIn;
            float[] out = sOut;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    boolean inside = (a[y * stride + x] & 0xFF) >= 128;
                    in[y * w + x] = inside ? FAR : 0f;
                    out[y * w + x] = inside ? 0f : FAR;
                }
            }
            edt(in, w, h);
            edt(out, w, h);
            float depth = 0f;
            for (int i = 0; i < n; i++) {
                int v = a[(i / w) * stride + (i % w)] & 0xFF;
                float sd;
                if (v > 0 && v < 255) {
                    sd = v / 255f - 0.5f;
                } else if (v >= 128) {
                    sd = (float) Math.sqrt(in[i]) - 0.5f;
                } else {
                    sd = 0.5f - (float) Math.sqrt(out[i]);
                }
                in[i] = sd;
                if (sd > depth) depth = sd;
            }
            float bez = Math.max(1.5f, Math.min(bezelMax, depth * 0.85f));
            bezOut[0] = bez;
            int[] px = sPx;
            for (int i = 0; i < n; i++) {
                int v = a[(i / w) * stride + (i % w)] & 0xFF;
                float g = 0.5f + in[i] / (2f * bez);
                int gi = Math.round(Math.max(0f, Math.min(1f, g)) * 255f);
                px[i] = 0xFF000000 | (v << 16) | (gi << 8);
            }
            Bitmap mask = Bitmap.createBitmap(px, 0, w, w, h, Bitmap.Config.ARGB_8888);
            Bitmap hw = mask.copy(Bitmap.Config.HARDWARE, false);
            mask.recycle();
            if (hw == null) return null;
            HardwareBuffer buf = hw.getHardwareBuffer();
            hw.recycle();
            return buf;
        } catch (RuntimeException | OutOfMemoryError e) {
            Log.w(TAG, "glass mask unavailable: " + e);
            return null;
        }
    }

    /** Squared Euclidean distance transform of [g] (0 = feature) in place: columns, then rows. */
    private static void edt(float[] g, int w, int h) {
        double[] f = sF;
        double[] d = sD;
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) f[y] = g[y * w + x];
            edt1(f, d, h);
            for (int y = 0; y < h; y++) g[y * w + x] = (float) d[y];
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) f[x] = g[y * w + x];
            edt1(f, d, w);
            for (int x = 0; x < w; x++) g[y * w + x] = (float) d[x];
        }
    }

    /** One line of the transform (Felzenszwalb and Huttenlocher, lower envelope of parabolas). */
    private static void edt1(double[] f, double[] d, int n) {
        int[] v = sV;
        double[] z = sZ;
        int k = 0;
        v[0] = 0;
        z[0] = -Double.MAX_VALUE;
        z[1] = Double.MAX_VALUE;
        for (int q = 1; q < n; q++) {
            double s = ((f[q] + (double) q * q) - (f[v[k]] + (double) v[k] * v[k])) / (2.0 * q - 2.0 * v[k]);
            while (s <= z[k]) {
                k--;
                s = ((f[q] + (double) q * q) - (f[v[k]] + (double) v[k] * v[k])) / (2.0 * q - 2.0 * v[k]);
            }
            k++;
            v[k] = q;
            z[k] = s;
            z[k + 1] = Double.MAX_VALUE;
        }
        k = 0;
        for (int q = 0; q < n; q++) {
            while (z[k + 1] < q) k++;
            double dq = q - v[k];
            d[q] = dq * dq + f[v[k]];
        }
    }

    /**
     * The layer over other windows fades with the view and its parents. Run when the view draws and before every
     * frame of its window (259: a parent's alpha alone - a lock screen transition - never redraws the view).
     */
    void syncSfAlpha() {
        if (mSf == null || !mSf.attached() || mSfUniforms == null) return;
        float a = mView.getAlpha();
        for (android.view.ViewParent q = mView.getParent(); q instanceof View; q = q.getParent()) {
            a *= ((View) q).getAlpha();
        }
        if (Math.abs(a - mSfAlpha) > 0.004f) {
            mSfAlpha = a;
            // the fade is the last float of the lens numbers
            ByteBuffer.wrap(mSfUniforms).order(ByteOrder.nativeOrder()).putFloat(mSfUniforms.length - 4, a);
            mSf.push();
        }
    }

    /** View.draw, last: the edge strip along the outline. */
    public void drawEdge(Canvas canvas) {
        if (!isEdge() || !measure()) return;
        Context c = mView.getContext();
        Params p = params(c);
        if (p.edgeWidthDp <= 0f) return;
        float d = mView.getResources().getDisplayMetrics().density;
        boolean dark = (c.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        float sw = Math.max(1f, p.edgeWidthDp * d);
        // the theme turned (dark ↔ light): the glass tint follows on the next frame
        if (mGlass && mEffectSet && dark != mBuiltDark) mView.post(this::update);
        // the layer over other windows fades with the view and its parents
        if (mSf != null && mSf.attached()) {
            syncSfAlpha();
            // 259: a free-shaped glass over other windows gets its strip from the mask layer (exact normals)
            if (mFree && mGlass) return;
        }
        if (mEdgePaint == null) {
            mEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            mEdgePaint.setStyle(Paint.Style.STROKE);
        }
        if (mNoBlend) {
            mEdgePaint.setXfermode(null);
            mEdgePaint.setShader(null);
            mEdgePaint.setColor(dark ? 0x30FFFFFF : 0x1C000000);
        } else try {
            if (mEdgeShader == null) mEdgeShader = new RuntimeShader(EDGE);
            RuntimeShader s = mEdgeShader;
            s.setFloatUniform("uSize", mRect.width(), mRect.height());
            s.setFloatUniform("uRadius", mRadius);
            double a = Math.toRadians(p.lightDeg);
            s.setFloatUniform("uLight", (float) Math.cos(a), (float) Math.sin(a));
            s.setFloatUniform("uGain", 0.45f * p.edgeGain);
            s.setFloatUniform("uBack", 0.45f * p.edgeBack);
            mEdgePaint.setShader(s);
            if (mEdgeBlend == null) mEdgeBlend = new android.graphics.RuntimeXfermode(EDGE_BLEND);
            mEdgeBlend.setFloatUniform("uShift", p.edgeShift);
            mEdgePaint.setXfermode(mEdgeBlend);
        } catch (RuntimeException ex) {
            // no runtime blending here: a faint fixed tone instead
            Log.w(TAG, "edge colour unavailable: " + ex.getMessage());
            mNoBlend = true;
            mEdgePaint.setXfermode(null);
            mEdgePaint.setShader(null);
            mEdgePaint.setColor(dark ? 0x30FFFFFF : 0x1C000000);
        }
        // a stroke twice as wide, clipped to the shape: exactly [sw] of it lies inside, along the edge
        mEdgePaint.setStrokeWidth(sw * 2f);
        int save = canvas.save();
        // View.draw runs scrolled; the outline is in the view's unscrolled coordinates
        canvas.translate(mView.getScrollX(), mView.getScrollY());
        canvas.clipPath(mPath);
        // the shader works in the shape's own box
        canvas.translate(mRect.left, mRect.top);
        mLocal.set(mPath);
        mLocal.offset(-mRect.left, -mRect.top);
        canvas.drawPath(mLocal, mEdgePaint);
        canvas.restoreToCount(save);
    }

    // ------------------------------------------------------------------ surfaces that draw their own shape

    /**
     * The same material for surfaces that draw their own shape and blur (AOSP notification cards with SurfaceFlinger
     * blur regions, panels with several radii): blur, tint and the edge strip of the kind chosen for a place in
     * Settings → Loxy UI → Malzemeler → Sıvı cam. One setting, one place: these never keep values of their own.
     */
    public static final class Surface {
        private Paint mPaint;
        private RuntimeShader mShader;
        private android.graphics.RuntimeXfermode mBlend;
        private boolean mNoBlend;
        private final Path mLocal = new Path();

        /** Whether [place] is glass at all (kind ≠ none). */
        public static boolean isGlass(Context c, String place) {
            return params(c).kindFor(place) != KIND_NONE;
        }

        /** Blur radius (px) of [place]'s kind; 0 = clear glass or no glass. */
        public static int blurPx(Context c, String place) {
            Params p = params(c);
            int k = p.kindFor(place);
            if (k == KIND_NONE) return 0;
            return Math.round(p.kindBlurDp[k] * c.getResources().getDisplayMetrics().density);
        }

        /** Tint laid over the blurred backdrop for [place] (dark: a black veil, light: a white one). */
        public static int tint(Context c, String place) {
            Params p = params(c);
            int k = p.kindFor(place);
            if (k == KIND_NONE) return 0;
            float a = Math.max(0f, Math.min(1f, p.kindTintPct[k] / 100f));
            boolean dark = (c.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            int al = Math.round(Math.min(1f, dark ? a : a * 1.4f) * 255f);
            return (al << 24) | (dark ? 0x000000 : 0xFFFFFF);
        }

        /**
         * The edge strip along [shape] (in canvas coordinates; [bounds] its box, [radius] its corner): razor thin,
         * flat, lit from the top left, shown by colour (a shade of what lies under it), never by width.
         */
        public void drawEdge(Canvas canvas, Context c, Path shape, RectF bounds, float radius, int alpha) {
            Params p = params(c);
            if (p.edgeWidthDp <= 0f || bounds.isEmpty()) return;
            float sw = Math.max(1f, p.edgeWidthDp * c.getResources().getDisplayMetrics().density);
            boolean dark = (c.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            if (mPaint == null) {
                mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                mPaint.setStyle(Paint.Style.STROKE);
            }
            if (!mNoBlend) {
                try {
                    if (mShader == null) mShader = new RuntimeShader(EDGE);
                    mShader.setFloatUniform("uSize", bounds.width(), bounds.height());
                    mShader.setFloatUniform("uRadius", radius);
                    double a = Math.toRadians(p.lightDeg);
                    mShader.setFloatUniform("uLight", (float) Math.cos(a), (float) Math.sin(a));
                    mShader.setFloatUniform("uGain", 0.45f * p.edgeGain);
                    mShader.setFloatUniform("uBack", 0.45f * p.edgeBack);
                    mPaint.setShader(mShader);
                    if (mBlend == null) mBlend = new android.graphics.RuntimeXfermode(EDGE_BLEND);
                    mBlend.setFloatUniform("uShift", p.edgeShift);
                    mPaint.setXfermode(mBlend);
                } catch (RuntimeException ex) {
                    mNoBlend = true;
                }
            }
            if (mNoBlend) {
                mPaint.setXfermode(null);
                mPaint.setShader(null);
                mPaint.setColor(dark ? 0x30FFFFFF : 0x1C000000);
            }
            mPaint.setAlpha(alpha);
            mPaint.setStrokeWidth(sw * 2f);
            int save = canvas.save();
            canvas.clipPath(shape);
            canvas.translate(bounds.left, bounds.top);
            mLocal.set(shape);
            mLocal.offset(-bounds.left, -bounds.top);
            canvas.drawPath(mLocal, mPaint);
            canvas.restoreToCount(save);
        }
    }

    // ------------------------------------------------------------------ the blur behind a whole window (215e-3)

    /** Original alpha of popup backgrounds this class emptied for the glass (restored when the place goes off). */
    private static final WeakHashMap<android.graphics.drawable.Drawable, Integer> sPopupAlpha = new WeakHashMap<>();

    /**
     * 215e-6k (16 Dec): a PopupWindow of the system's own list menus (spinners, overflow and popup menus,
     * autocomplete: the content holds the framework's drop-down list) is THE system glass of the "menu" place when it
     * is on in Loxy UI, as Apple's menus are glass. Other PopupWindows (an app's own designs) are left alone. Its background drawable keeps its shape (the outline the glass takes) but
     * draws nothing, and the window becomes translucent so the glass layer under it shows. Popups with a transparent
     * background (the floating text toolbar draws its own) are left alone. Never throws into PopupWindow.
     */
    public static void popupGlass(View bgView, android.graphics.drawable.Drawable bg, View content,
            WindowManager.LayoutParams p) {
        if (bgView == null || bg == null || content == null || bgView == content) return;
        try {
            Integer prev = sPopupAlpha.get(bg);
            if (prev == null && bg.getOpacity() == PixelFormat.TRANSPARENT) return;
            // A list menu (225, 16 Dec: an app's own too, Apple's menus are glass in every app). An app's list keeps
            // the look its app designed when its box is the opposite of the theme (its text colours were picked for
            // that box); any other PopupWindow (an app's own design) is left alone.
            int list = listKind(content, 2);
            String place = list > 0 ? "menu" : null;
            if (place != null && list == 2 && prev == null && !polarityMatches(bgView.getContext(), bg, null)) {
                place = null;
            }
            if (place == null || !Surface.isGlass(bgView.getContext(), place)) {
                if (prev != null) {
                    bg.setAlpha(prev);
                    sPopupAlpha.remove(bg);
                }
                return;
            }
            if (prev == null) {
                bg.mutate();
                sPopupAlpha.put(bg, bg.getAlpha());
            }
            bg.setAlpha(0);
            bgView.setLoxyGlassPlace(place);
            if (p != null) p.format = PixelFormat.TRANSLUCENT;
        } catch (RuntimeException e) {
            Log.w(TAG, "popup glass", e);
        }
    }

    /** 1: the content holds the framework's own list, 2: another (an app's) AbsListView, 0: no list. */
    static int listKind(View v, int depth) {
        if (v instanceof android.widget.AbsListView) {
            String n = v.getClass().getName();
            return n.startsWith("android.widget.") || n.startsWith("com.android.internal.") ? 1 : 2;
        }
        if (depth <= 0 || !(v instanceof android.view.ViewGroup)) return 0;
        android.view.ViewGroup g = (android.view.ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            int k = listKind(g.getChildAt(i), depth - 1);
            if (k > 0) return k;
        }
        return 0;
    }

    /**
     * 225: true when [bg]'s own box has the theme's polarity (a light box in light mode, a dark one in dark mode),
     * so the text an app put on it reads on the glass the same way. Sampled at the box's centre; [size] is the
     * window's size for a drawable not laid out yet (null: a large square). False when it cannot be told.
     */
    private static boolean polarityMatches(android.content.Context c, android.graphics.drawable.Drawable bg,
            android.graphics.Rect size) {
        android.graphics.Bitmap bm = null;
        try {
            android.graphics.Rect b = new android.graphics.Rect(bg.getBounds());
            if (b.isEmpty()) {
                if (size != null && !size.isEmpty()) b.set(size); else b.set(0, 0, 800, 800);
                bg.setBounds(b);
            }
            bm = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas cv = new android.graphics.Canvas(bm);
            cv.translate(2 - b.exactCenterX(), 2 - b.exactCenterY());
            bg.draw(cv);
            int px = bm.getPixel(2, 2);
            if (android.graphics.Color.alpha(px) < 160) return false;
            float lum = (0.2126f * android.graphics.Color.red(px) + 0.7152f * android.graphics.Color.green(px)
                    + 0.0722f * android.graphics.Color.blue(px)) / 255f;
            boolean dark = (c.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
            return dark ? lum < 0.4f : lum > 0.6f;
        } catch (RuntimeException e) {
            return false;
        } finally {
            if (bm != null) bm.recycle();
        }
    }

    /**
     * 225c (16 Dec): an app's Material bottom sheet (BottomSheetDialog / BottomSheetDialogFragment) is THE system
     * glass of the "alt_sayfa" place when it is on in Loxy UI, as Apple's sheets are glass in every app. Such a sheet
     * lives in a full-screen dialog window (not floating, so {@link #dialogGlass} does not see it); the sheet is the
     * view with the Material library's id design_bottom_sheet in the app's own resources. It keeps its shape (the
     * outline of its own background, rounded top, following the drag) but its fill draws nothing; only when that fill
     * has the theme's polarity ({@link #polarityMatches}), otherwise the app's sheet stays as drawn. Dialog windows
     * only (TYPE_APPLICATION; an activity's own window is never looked at). Called by DecorView after its first
     * layout. Never throws into DecorView.
     */
    public static void sheetGlass(View decor, android.view.Window window) {
        if (decor == null || window == null || window.isFloating()) return;
        try {
            WindowManager.LayoutParams a = window.getAttributes();
            if (a == null || a.type != WindowManager.LayoutParams.TYPE_APPLICATION) return;
            android.content.Context c = decor.getContext();
            int id = c.getResources().getIdentifier("design_bottom_sheet", "id", c.getPackageName());
            if (id == 0) return;
            View sheet = decor.findViewById(id);
            if (sheet == null || sheet.getWidth() <= 0 || sheet.getHeight() <= 0) return;
            android.graphics.drawable.Drawable bg = sheet.getBackground();
            if (bg == null || bg.getOpacity() == PixelFormat.TRANSPARENT) return;
            if (!Surface.isGlass(c, "alt_sayfa")) return;
            if (!polarityMatches(c, bg, null)) return;
            bg.mutate();
            sPopupAlpha.put(bg, bg.getAlpha());
            bg.setAlpha(0);
            sheet.setLoxyGlassPlace("alt_sayfa");
        } catch (RuntimeException e) {
            Log.w(TAG, "sheet glass", e);
        }
    }

    /**
     * 225 (16 Dec): an app's floating dialog (AlertDialog, AppCompat, Material Components ...) is THE system glass of
     * the "uyari" place when it is on in Loxy UI, as Apple's alerts are glass in every app. Its window background keeps
     * its shape (the outline the glass takes; corners under 12 dp take the system's 24 dp and the content is clipped
     * to them: nothing square) but draws nothing. Only when the dialog's own box has the theme's polarity
     * ({@link #polarityMatches}); otherwise, and for a box that is not a rounded rectangle, the dialog stays as its
     * app drew it. Called by DecorView after its first layout. Never throws into DecorView.
     */
    public static void dialogGlass(View decor, android.view.Window window) {
        if (decor == null || window == null || !window.isFloating()) return;
        try {
            WindowManager.LayoutParams a = window.getAttributes();
            if (a == null || a.type < WindowManager.LayoutParams.FIRST_APPLICATION_WINDOW
                    || a.type > WindowManager.LayoutParams.LAST_APPLICATION_WINDOW) {
                return;
            }
            android.graphics.drawable.Drawable bg = decor.getBackground();
            if (bg == null || bg.getOpacity() == PixelFormat.TRANSPARENT) return;
            android.content.Context c = decor.getContext();
            if (!Surface.isGlass(c, "uyari")) return;
            if (bg.getBounds().isEmpty()) bg.setBounds(0, 0, decor.getWidth(), decor.getHeight());
            Outline o = new Outline();
            bg.getOutline(o);
            if (o.mMode != Outline.MODE_ROUND_RECT || o.mRect == null || o.mRect.isEmpty()) return;
            if (!polarityMatches(c, bg, null)) return;
            bg.mutate();
            sPopupAlpha.put(bg, bg.getAlpha());
            bg.setAlpha(0);
            final float min = 24f * c.getResources().getDisplayMetrics().density;
            if (o.mRadius < min / 2f) {
                decor.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View v, Outline out) {
                        android.graphics.drawable.Drawable b = v.getBackground();
                        if (b != null) b.getOutline(out);
                        if (out.mMode == Outline.MODE_ROUND_RECT && out.mRect != null) {
                            out.setRoundRect(out.mRect, Math.max(out.mRadius, min));
                        }
                        // no window shadow under the glass (as with the emptied background's own outline)
                        out.setAlpha(0f);
                    }
                });
                decor.setClipToOutline(true);
            }
            decor.setLoxyGlassPlace("uyari");
        } catch (RuntimeException e) {
            Log.w(TAG, "dialog glass", e);
        }
    }

    /**
     * Blurs what lies behind the window holding [v] with a bufferless layer that is the window's LOWEST child
     * (z = -2): the window's system-glass layers (z = -1) come after it and show the blurred scene through their
     * lens instead of being frosted by the window's own blur, which is what FLAG_BLUR_BEHIND / a background blur
     * on the window surface does to everything under the window's content. [radiusPx] 0 takes it away. Works
     * before the window exists (it waits for attach) and follows surface changes until the window goes.
     */
    public static void setWindowBlur(View v, int radiusPx) {
        if (v == null) return;
        ViewRootImpl root = v.getViewRootImpl();
        if (root == null) {
            if (radiusPx <= 0) return;
            v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                @Override
                public void onViewAttachedToWindow(View x) {
                    x.removeOnAttachStateChangeListener(this);
                    setWindowBlur(x, radiusPx);
                }

                @Override
                public void onViewDetachedFromWindow(View x) {
                }
            });
            return;
        }
        WindowBlur b;
        synchronized (sWindowBlur) {
            b = sWindowBlur.get(root);
            if (b == null) {
                if (radiusPx <= 0) return;
                b = new WindowBlur(root);
                sWindowBlur.put(root, b);
            }
        }
        b.set(radiusPx);
    }

    private static final java.util.WeakHashMap<ViewRootImpl, WindowBlur> sWindowBlur =
            new java.util.WeakHashMap<>();

    /**
     * The window's lowest-child blur layer for callers that set its radius themselves each frame (SystemUI's
     * BlurUtils, synced with the window's frames): created and shown on first use, kept in the window's size;
     * null while the window has no surface or when persist.loxy.blur.alt is false (then blur the window as before).
     */
    public static SurfaceControl windowBlurLayer(View v) {
        if (v == null || !SystemProperties.getBoolean("persist.loxy.blur.alt", true)) return null;
        ViewRootImpl root = v.getViewRootImpl();
        if (root == null) return null;
        WindowBlur b;
        synchronized (sWindowBlur) {
            b = sWindowBlur.get(root);
            if (b == null) {
                b = new WindowBlur(root);
                sWindowBlur.put(root, b);
            }
        }
        return b.layer();
    }

    private static final class WindowBlur implements ViewRootImpl.SurfaceChangedCallback {
        private final java.lang.ref.WeakReference<ViewRootImpl> mRoot;
        private final Object mLock = new Object();
        private SurfaceControl mSc;
        private int mRadius;
        /** The radius is set by the caller (windowBlurLayer), frame by frame. */
        private boolean mExternal;
        private int mCropW;
        private int mCropH;

        WindowBlur(ViewRootImpl root) {
            mRoot = new java.lang.ref.WeakReference<>(root);
            root.addSurfaceChangedCallback(this);
        }

        void set(int radiusPx) {
            ViewRootImpl root = mRoot.get();
            if (root == null) return;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            synchronized (mLock) {
                mRadius = Math.max(0, radiusPx);
                apply(t, root);
            }
            root.applyTransactionOnDraw(t);
            View rv = root.getView();
            if (rv != null) rv.invalidate();
        }

        /** The layer for a caller that sets the radius itself; its crop follows the window's size. */
        SurfaceControl layer() {
            ViewRootImpl root = mRoot.get();
            if (root == null) return null;
            synchronized (mLock) {
                mExternal = true;
                View rv = root.getView();
                int w = rv != null ? rv.getWidth() : 0;
                int h = rv != null ? rv.getHeight() : 0;
                if (mSc == null || !mSc.isValid() || w != mCropW || h != mCropH) {
                    if (mSc != null && !mSc.isValid()) mSc = null;
                    SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                    apply(t, root);
                    t.apply();
                }
                return mSc != null && mSc.isValid() ? mSc : null;
            }
        }

        /** Caller holds mLock. */
        private void apply(SurfaceControl.Transaction t, ViewRootImpl root) {
            SurfaceControl parent = root.getSurfaceControl();
            if (parent == null || !parent.isValid()) return;
            if (mSc == null) {
                if (mRadius <= 0 && !mExternal) return;
                mSc = new SurfaceControl.Builder()
                        .setName("LoxyWindowBlur")
                        .setEffectLayer()
                        .setParent(parent)
                        .setCallsite("LoxyMaterial.setWindowBlur")
                        .build();
            } else {
                t.reparent(mSc, parent);
            }
            t.setLayer(mSc, -2);
            View rv = root.getView();
            if (rv != null && rv.getWidth() > 0 && rv.getHeight() > 0) {
                t.setWindowCrop(mSc, rv.getWidth(), rv.getHeight());
                mCropW = rv.getWidth();
                mCropH = rv.getHeight();
            }
            if (mExternal) {
                // the caller sets the radius with the window's frames
                t.show(mSc);
                return;
            }
            t.setBackgroundBlurRadius(mSc, mRadius);
            if (mRadius > 0) {
                t.show(mSc);
            } else {
                t.hide(mSc);
            }
        }

        @Override
        public void surfaceCreated(SurfaceControl.Transaction t) {
            ViewRootImpl root = mRoot.get();
            if (root == null) return;
            synchronized (mLock) {
                apply(t, root);
            }
        }

        @Override
        public void surfaceReplaced(SurfaceControl.Transaction t) {
            surfaceCreated(t);
        }

        @Override
        public void surfaceDestroyed() {
            synchronized (mLock) {
                if (mSc != null) {
                    new SurfaceControl.Transaction().remove(mSc).apply();
                    mSc = null;
                }
            }
        }
    }

    // ------------------------------------------------------------------ the glass over other windows

    /** Floats in declaration order, as SurfaceFlinger hands them to GLASS_SF. */
    private static byte[] floats(float... v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(ByteOrder.nativeOrder());
        for (float f : v) b.putFloat(f);
        return b.array();
    }

    /**
     * A bufferless SurfaceFlinger layer just under this view's window, exactly where the view is drawn this
     * frame (RenderThread reports the position, as for SurfaceView, and the change rides on the window's own
     * frame). It blurs what lies behind the window and bends it with the Loxy lens (GLASS_SF); the window,
     * see-through around the glass view, shows it.
     */
    /** SurfaceFlinger glass layers per window: at most SF_SINIR (a safety bound; the rest stays in-window glass). */
    private static final java.util.WeakHashMap<ViewRootImpl, int[]> sSfSayisi = new java.util.WeakHashMap<>();
    private static final int SF_SINIR = 12;

    private final class Sf implements RenderNode.PositionUpdateListener,
            ViewRootImpl.SurfaceChangedCallback {
        private final Object mLock = new Object();
        private final SurfaceControl.Transaction mRt = new SurfaceControl.Transaction();
        private final android.graphics.Rect mCrop = new android.graphics.Rect();
        private ViewRootImpl mRoot;
        private SurfaceControl mSc;
        /** 259: this layer carries a free shape's mask buffer (else a bufferless effect layer). */
        private boolean mFreeLayer;
        private HardwareBuffer mSentBuf;
        /** 259: the window's frames, for the fade of the parents (syncSfAlpha). */
        private android.view.ViewTreeObserver mVto;
        private final android.view.ViewTreeObserver.OnPreDrawListener mFade = () -> {
            syncSfAlpha();
            return true;
        };

        boolean attached() {
            return mRoot != null;
        }

        void attach() {
            if (mRoot != null) return;
            ViewRootImpl root = mView.getViewRootImpl();
            if (root == null) return;
            int[] sayi = sSfSayisi.computeIfAbsent(root, r -> new int[1]);
            if (sayi[0] >= SF_SINIR) return;
            sayi[0]++;
            mRoot = root;
            root.addSurfaceChangedCallback(this);
            mNode.addPositionUpdateListener(this);
            mVto = mView.getViewTreeObserver();
            mVto.addOnPreDrawListener(mFade);
            SurfaceControl parent = root.getSurfaceControl();
            if (parent != null && parent.isValid()) {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                create(t, parent);
                root.applyTransactionOnDraw(t);
            }
            mView.invalidate();
        }

        void detach() {
            ViewRootImpl root = mRoot;
            if (root == null) return;
            mNode.removePositionUpdateListener(this);
            root.removeSurfaceChangedCallback(this);
            if (mVto != null && mVto.isAlive()) mVto.removeOnPreDrawListener(mFade);
            mVto = null;
            int[] sayi = sSfSayisi.get(root);
            if (sayi != null && sayi[0] > 0) sayi[0]--;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            synchronized (mLock) {
                if (mSc != null) {
                    t.remove(mSc);
                    mSc = null;
                }
                mRoot = null;
            }
            t.apply();
        }

        private void create(SurfaceControl.Transaction t, SurfaceControl parent) {
            synchronized (mLock) {
                if (mSc == null) {
                    mFreeLayer = mFree;
                    mSentBuf = null;
                    SurfaceControl.Builder b = new SurfaceControl.Builder()
                            .setName(mFreeLayer ? "LoxyGlassShape" : "LoxyGlass")
                            .setParent(parent)
                            .setHidden(true)
                            .setCallsite("LoxyMaterial");
                    // 259: a free shape's layer holds its mask (read by the effect, never drawn itself)
                    if (mFreeLayer) b.setFormat(PixelFormat.TRANSLUCENT);
                    else b.setEffectLayer();
                    mSc = b.build();
                } else {
                    t.reparent(mSc, parent);
                }
                // under the window's own content: the window shows through around the glass view
                t.setLayer(mSc, -1);
                params(t);
            }
        }

        /** Blur, corners, fade and the lens (caller holds mLock). */
        private void params(SurfaceControl.Transaction t) {
            if (mSc == null || mSfUniforms == null) return;
            if (mFreeLayer) {
                HardwareBuffer buf = mMaskBuf;
                IBinder sh = sfMaskShader();
                if (buf == null || sh == null) return;
                if (mSentBuf != buf) {
                    t.setBuffer(mSc, buf);
                    mSentBuf = buf;
                }
                t.setBackgroundBlurRadius(mSc, mSfBlur);
                t.setCornerRadius(mSc, 0f);
                t.setPostProcess(mSc, sh, mSfUniforms, SurfaceControl.Transaction.SAMPLE_BEHIND);
                return;
            }
            t.setBackgroundBlurRadius(mSc, mSfBlur);
            t.setCornerRadius(mSc, mSfCorner);
            t.setPostProcess(mSc, sfShader(), mSfUniforms, SurfaceControl.Transaction.SAMPLE_BEHIND);
        }

        /** New numbers (UI thread): they arrive with the next frame of the window. */
        void push() {
            ViewRootImpl root = mRoot;
            if (root == null) return;
            // 259: the shape turned free (or back): a layer of the other sort
            boolean remake;
            synchronized (mLock) {
                remake = mSc != null && mFreeLayer != mFree;
            }
            if (remake) {
                detach();
                attach();
                return;
            }
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            synchronized (mLock) {
                if (mSc == null) return;
                params(t);
            }
            root.applyTransactionOnDraw(t);
            mView.invalidate();
        }

        @Override
        public void surfaceCreated(SurfaceControl.Transaction t) {
            ViewRootImpl root = mRoot;
            if (root != null && root.getSurfaceControl().isValid()) create(t, root.getSurfaceControl());
        }

        @Override
        public void surfaceReplaced(SurfaceControl.Transaction t) {
            surfaceCreated(t);
        }

        @Override
        public void surfaceDestroyed() {
            synchronized (mLock) {
                if (mSc != null) {
                    new SurfaceControl.Transaction().remove(mSc).apply();
                    mSc = null;
                }
            }
        }

        @Override
        public void positionChanged(long frame, int left, int top, int right, int bottom) {
            positionChanged(frame, left, top, right, bottom, 0, 0, right - left, bottom - top,
                    right - left, bottom - top, true);
        }

        @Override
        public void positionChanged(long frame, int left, int top, int right, int bottom, int clipLeft,
                int clipTop, int clipRight, int clipBottom, int nodeWidth, int nodeHeight,
                boolean shouldDisableClip) {
            ViewRootImpl root;
            synchronized (mLock) {
                root = mRoot;
                if (mSc == null || root == null || nodeWidth <= 0 || nodeHeight <= 0) return;
                // the node's size on screen against its own size: the scale of an animation
                float sx = (right - left) / (float) nodeWidth;
                float sy = (bottom - top) / (float) nodeHeight;
                mRt.setPosition(mSc, left, top);
                mRt.setMatrix(mSc, sx, 0f, 0f, sy);
                // only the glass's own shape, and only what the parents leave visible
                if (shouldDisableClip) mCrop.set(0, 0, nodeWidth, nodeHeight);
                else mCrop.set(clipLeft, clipTop, clipRight, clipBottom);
                if (!mSfShape.isEmpty() && !mCrop.intersect(Math.round(mSfShape.left), Math.round(mSfShape.top),
                        Math.round(mSfShape.right), Math.round(mSfShape.bottom))) {
                    mRt.hide(mSc);
                } else {
                    mRt.setCrop(mSc, mCrop);
                    mRt.show(mSc);
                }
            }
            root.mergeWithNextTransaction(mRt, frame);
        }

        @Override
        public void positionLost(long frame) {
            ViewRootImpl root;
            synchronized (mLock) {
                root = mRoot;
                if (mSc == null || root == null) return;
                mRt.hide(mSc);
            }
            root.mergeWithNextTransaction(mRt, frame);
        }
    }

    // ------------------------------------------------------------------ shapes

    /** Small objects are capsules (Apple's buttons and bars); larger ones take a 24 dp continuous corner. */
    static float defaultRadius(int w, int h, float d) {
        float half = Math.min(w, h) / 2f;
        return Math.min(w, h) <= 64f * d ? half : Math.min(half, 24f * d);
    }

    /** The shape for a view that had none: a capsule or a continuous-corner rectangle. */
    private static final ViewOutlineProvider SHAPE = new ViewOutlineProvider() {
        @Override
        public void getOutline(View v, Outline o) {
            int w = v.getWidth();
            int h = v.getHeight();
            if (w <= 0 || h <= 0) {
                o.setEmpty();
                return;
            }
            float d = v.getResources().getDisplayMetrics().density;
            float r = defaultRadius(w, h, d);
            if (r >= Math.min(w, h) / 2f - 0.5f) {
                o.setRoundRect(0, 0, w, h, r);
            } else {
                Path p = new Path();
                shapePath(p, new RectF(0, 0, w, h), r);
                o.setPath(p);
            }
        }
    };

    /**
     * A rectangle with continuous corners (the curvature grows smoothly from the straight edge: no circular arc).
     * [r] is the corner's size as a circular radius would be given; the curve starts 1.528 r from the corner. A
     * radius of half the short side gives a capsule (true half circles, as Apple's capsules).
     */
    public static void shapePath(Path out, RectF b, float r) {
        float w = b.width();
        float h = b.height();
        float half = Math.min(w, h) / 2f;
        if (r >= half - 0.5f) {
            out.addRoundRect(b, half, half, Path.Direction.CW);
            return;
        }
        float k = 1.52866483f;
        r = Math.min(r, half / k);
        // the top-right corner relative to its corner point, travelling along the top edge then down the right
        float[] c = {
                -1.08849323f, 0f, -0.86840689f, 0f, -0.63149399f, 0.07491100f,
                -0.37282392f, 0.16905899f, -0.16905899f, 0.37282392f, -0.07491100f, 0.63149399f,
                0f, 0.86840689f, 0f, 1.08849323f, 0f, k};
        float[][] corners = {{b.right, b.top}, {b.right, b.bottom}, {b.left, b.bottom}, {b.left, b.top}};
        out.moveTo(b.left + k * r, b.top);
        for (int i = 0; i < 4; i++) {
            float cx = corners[i][0];
            float cy = corners[i][1];
            // the start of this corner on the incoming edge
            float[] s = rot(-k, 0f, i);
            out.lineTo(cx + s[0] * r, cy + s[1] * r);
            for (int j = 0; j < 18; j += 6) {
                float[] p1 = rot(c[j], c[j + 1], i);
                float[] p2 = rot(c[j + 2], c[j + 3], i);
                float[] p3 = rot(c[j + 4], c[j + 5], i);
                out.cubicTo(cx + p1[0] * r, cy + p1[1] * r, cx + p2[0] * r, cy + p2[1] * r,
                        cx + p3[0] * r, cy + p3[1] * r);
            }
        }
        out.close();
    }

    /** (dx, dy) of the top-right corner turned [n] quarter turns clockwise: (dx, dy) → (-dy, dx). */
    private static float[] rot(float dx, float dy, int n) {
        for (int i = 0; i < n; i++) {
            float t = dx;
            dx = -dy;
            dy = t;
        }
        return new float[] {dx, dy};
    }
}
