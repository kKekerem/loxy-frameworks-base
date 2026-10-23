/*
 * Copyright (C) 2026 Loxy OS
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.loxy.fx

/**
 * AGSL sources of the overlay effects (fingerprint, face, hardware buttons). Every shader is
 * [PRELUDE] + a `main`, returns premultiplied colour and is fed by [FxRun.applyUniforms]:
 * - `uP` main spring progress (0 -> 1, may overshoot), `uFade` alpha spring, `uAux` variant
 *   spring (second ring, pop, monotonic scan phase), `uScan` face scanning level 0..1;
 * - `uOrigin` sensor / camera / button centre, `uSize` reference radius in px, `uDir` inward unit
 *   normal for edge effects, `uC1` accent, `uC2` variant colour.
 *
 * Light is emitted with [glow] (rgb <= alpha, drawn SRC_OVER), so effects add light on top of the
 * screen the way One UI's do; iOS-like white specular details are mixed in sparingly.
 */
object LoxyFxShaders {
    const val PRELUDE =
        """
        uniform float2 uRes;
        uniform float2 uOrigin;
        uniform float uP;
        uniform float uFade;
        uniform float uAux;
        uniform float uScan;
        uniform float uSize;
        uniform float uDp;
        uniform float2 uDir;
        uniform float4 uC1;
        uniform float4 uC2;

        const float PI = 3.14159265;
        const float TAU = 6.2831853;

        float hash1(float2 q) { return fract(sin(dot(q, float2(127.1, 311.7))) * 43758.5453); }
        float vnoise(float2 q) {
          float2 i = floor(q);
          float2 f = fract(q);
          float2 u = f * f * (3.0 - 2.0 * f);
          float a = hash1(i);
          float b = hash1(i + float2(1.0, 0.0));
          float c = hash1(i + float2(0.0, 1.0));
          float d = hash1(i + float2(1.0, 1.0));
          return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
        }
        float band(float d, float r, float w) {
          float x = (d - r) / max(w, 0.001);
          return exp(-x * x);
        }
        float sdSeg(float2 p, float2 a, float2 b) {
          float2 pa = p - a;
          float2 ba = b - a;
          float h = clamp(dot(pa, ba) / max(dot(ba, ba), 0.0001), 0.0, 1.0);
          return length(pa - ba * h);
        }
        float sdBox(float2 q, float2 hs, float r) {
          r = min(r, min(hs.x, hs.y));
          float2 k = abs(q) - hs + r;
          return length(max(k, 0.0)) + min(max(k.x, k.y), 0.0) - r;
        }
        // Clockwise angle from 12 o'clock, 0..1 (screen y grows downwards).
        float clock01(float2 d) {
          float a = atan(d.x, -d.y);
          return a < 0.0 ? a / TAU + 1.0 : a / TAU;
        }
        float checkMark(float2 q, float s, float w) {
          float2 k = q / s;
          float d = min(sdSeg(k, float2(-0.55, 0.02), float2(-0.16, 0.42)),
                        sdSeg(k, float2(-0.16, 0.42), float2(0.58, -0.38))) * s;
          return smoothstep(w, w * 0.45, d);
        }
        half4 glow(float3 e) {
          e = clamp(e, 0.0, 1.0);
          float a = max(e.r, max(e.g, e.b));
          return half4(half3(e), half(a));
        }
        half4 paint(float3 c, float a) {
          a = clamp(a, 0.0, 1.0);
          return half4(half3(clamp(c, 0.0, 1.0) * a), half(a));
        }
        """

    // ================================================================ fingerprint (FP_ANIM)

    /** pressure_ripple: a pressed ring springs out of the sensor (the AOSP ripple plays too). */
    const val FP_PRESSURE =
        PRELUDE +
            """
            half4 main(float2 p) {
              float r = length(p - uOrigin);
              float k = clamp(uP, 0.0, 1.0);
              float rr = uSize * mix(0.72, 1.9, uP);
              float ring = band(r, rr, (1.8 + 3.5 * k) * uDp) * (1.0 - 0.65 * k);
              float inner = exp(-r * r / (uSize * uSize * 0.8)) * (1.0 - k) * 0.35;
              float3 e = mix(float3(1.0), uC1.rgb, 0.45) * ring * 0.85 + uC1.rgb * inner;
              return glow(e * uFade);
            }
            """

    /** prism: three spectral rings split by dispersion, with a white core flash. */
    const val FP_PRISM =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float far = length(max(uOrigin, uRes - uOrigin));
              float k = clamp(uP, 0.0, 1.0);
              float rad = mix(uSize * 0.9, far * 0.8, uP);
              float w = (6.0 + 22.0 * k) * uDp;
              float sp = (3.0 + 9.0 * k) * uDp;
              float3 e = float3(band(r, rad + sp, w), band(r, rad, w), band(r, rad - sp, w));
              e *= float3(1.0, 0.78, 1.0) * (0.95 - 0.55 * k);
              // thin white leading edge, like light on the rim of a lens
              e += float3(band(r, rad + sp * 1.8, 1.4 * uDp) * 0.45 * (1.0 - k));
              float core = exp(-r * r / (uSize * uSize * 2.5)) * (1.0 - k);
              e += mix(float3(1.0), uC1.rgb, 0.4) * core * 0.8;
              return glow(e * uFade);
            }
            """

    /** cyber: circuit traces shoot out on 18 rays, with tip nodes, data packets and a hex ring. */
    const val FP_CYBER =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float a = atan(d.y, d.x);
              float n = 18.0;
              float sct = floor((a / TAU + 0.5) * n);
              float rnd = hash1(float2(sct, 3.0));
              float ang = (sct + 0.5) / n * TAU - PI;
              float lineDist = abs(sin(a - ang)) * r;
              float len = mix(uSize, uSize * (2.6 + 4.5 * rnd), clamp(uP, 0.0, 1.2));
              float ray = smoothstep(1.4 * uDp, 0.2 * uDp, lineDist)
                  * smoothstep(uSize * 0.85, uSize * 1.05, r) * step(r, len);
              float2 tip = uOrigin + float2(cos(ang), sin(ang)) * len;
              float node = smoothstep(4.0 * uDp, 1.6 * uDp, length(p - tip));
              float pk = band(r, mix(uSize, len, fract(uAux * 1.6 + rnd)), 5.0 * uDp) * ray;
              float hx = abs(cos(3.0 * a)) * 0.08 + 1.0;
              float hex = band(r, uSize * (1.0 + 0.22 * uP) * hx, 1.3 * uDp);
              float3 e = uC2.rgb * (ray * 0.5 + node * 0.95 + hex * 0.75)
                  + float3(0.85, 1.0, 1.0) * pk;
              return glow(e * uFade);
            }
            """

    /** quantum: three shells of particles burst out and twinkle, accent to violet. */
    const val FP_QUANTUM =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float a = atan(d.y, d.x);
              float far = length(max(uOrigin, uRes - uOrigin));
              float3 e = float3(0.0);
              for (int i = 0; i < 3; i++) {
                float fi = float(i);
                float n = 22.0 + fi * 12.0;
                float sct = floor((a / TAU + 0.5) * n);
                float h = hash1(float2(sct, fi * 7.0 + 1.0));
                float ang = (sct + 0.5 + (h - 0.5) * 0.5) / n * TAU - PI;
                float pr = uSize * (1.0 + fi * 0.3) + far * 0.42 * uP * (0.35 + 0.65 * h);
                float2 pp = uOrigin + float2(cos(ang), sin(ang)) * pr;
                float sz = (1.2 + 1.8 * h) * uDp * (1.3 - 0.6 * clamp(uP, 0.0, 1.0));
                float dd = length(p - pp);
                float pd = smoothstep(sz, sz * 0.2, dd) + 0.35 * exp(-dd * dd / (sz * sz * 9.0));
                float tw = 0.6 + 0.4 * sin(h * 40.0 + uAux * TAU * 2.0);
                e += mix(uC1.rgb, uC2.rgb, h) * pd * tw;
              }
              return glow(e * uFade);
            }
            """

    /** ring: a success ring draws clockwise around the sensor, a check appears, ring flies out. */
    const val FP_RING =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float t = clock01(d);
              float sweep = clamp(uP, 0.0, 1.0);
              float fly = clamp(uAux, 0.0, 1.2);
              float rr = uSize * (1.25 + 0.9 * fly);
              float th = (2.6 + 1.6 * (1.0 - clamp(fly, 0.0, 1.0))) * uDp;
              float ringD = abs(r - rr);
              float arc = step(t, sweep) * smoothstep(th, th - 1.4 * uDp, ringD);
              float2 head = uOrigin + rr * float2(sin(sweep * TAU), -cos(sweep * TAU));
              arc = max(arc, smoothstep(th, th - 1.4 * uDp, length(p - head)) * step(0.01, sweep));
              float track = smoothstep(th, th - 1.4 * uDp, ringD) * 0.16 * (1.0 - fly);
              float chk = checkMark(d, uSize * 0.5, 2.4 * uDp) * smoothstep(0.6, 0.95, uP)
                  * (1.0 - clamp(fly, 0.0, 1.0));
              float halo = band(r, rr, 9.0 * uDp) * 0.3 * (arc + fly * 0.5);
              float3 e = uC2.rgb * (arc + track + halo) + float3(1.0) * chk;
              return glow(e * uFade);
            }
            """

    /** dotscan: a dot matrix lights up under a scan line, then drifts outwards. */
    const val FP_DOTSCAN =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float drift = clamp(uAux, 0.0, 1.2);
              float st = 9.0 * uDp * (1.0 + 1.4 * drift);
              float2 g = floor(d / st + 0.5);
              float2 c = g * st;
              float rad = uSize * 2.2 * (1.0 + 1.1 * drift);
              float inside = smoothstep(rad, rad - st, length(c));
              float scanY = mix(-rad, rad, clamp(uP, 0.0, 1.0));
              float dy = (c.y - scanY) / (st * 1.5);
              float near = exp(-dy * dy) * (1.0 - clamp(drift, 0.0, 1.0));
              float dotR = (1.1 + 1.3 * near) * uDp;
              float pd = smoothstep(dotR, dotR * 0.3, length(d - c));
              float lvl = (0.22 + 0.78 * near) * inside;
              float ly = (d.y - scanY) / (1.4 * uDp);
              float line = exp(-ly * ly) * smoothstep(rad, rad * 0.5, abs(d.x))
                  * (1.0 - step(0.999, uP)) * (1.0 - clamp(drift, 0.0, 1.0));
              float3 e = mix(float3(0.92), uC1.rgb, near) * pd * lvl + uC1.rgb * line * 0.6;
              return glow(e * uFade);
            }
            """

    /** aurora: a soft aurora curtain blooms upwards from the sensor, accent to teal to violet. */
    const val FP_AURORA =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float up = -d.y;
              float k = clamp(uP, 0.0, 1.0);
              float spread = mix(uSize * 1.5, uRes.x * 0.62, uP);
              float xn = d.x / spread;
              float reach = mix(uSize * 1.5, uRes.y * 0.55, uP);
              float yn = up / reach;
              float n = vnoise(float2(d.x / (38.0 * uDp), uAux * 2.5 + up / (150.0 * uDp)));
              float curtain = exp(-xn * xn * 2.4) * smoothstep(-0.18, 0.08, yn)
                  * (1.0 - smoothstep(0.35, 1.0 + 0.3 * n, yn));
              float streak = 0.55 + 0.45 * sin(d.x / (13.0 * uDp) + n * 6.0);
              float3 col = mix(uC1.rgb, uC2.rgb, clamp(yn * 1.4, 0.0, 1.0));
              col = mix(col, float3(0.62, 0.42, 1.0), clamp(yn - 0.45, 0.0, 1.0));
              float base = exp(-dot(d, d) / (uSize * uSize * 3.0)) * (1.0 - 0.5 * k);
              float3 e = col * curtain * streak * 0.72 + uC1.rgb * base * 0.6;
              return glow(e * uFade);
            }
            """

    /** glass: a liquid glass bubble with rim light and specular grows on the sensor and pops. */
    const val FP_GLASS =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float pop = clamp(uAux, 0.0, 1.0);
              float R = uSize * (0.7 + 1.5 * clamp(uP, 0.0, 1.2));
              float inside = smoothstep(R + uDp, R - uDp, r) * (1.0 - pop);
              float z = sqrt(max(0.0, 1.0 - (r * r) / (R * R)));
              float f = 1.0 - z;
              float fres = f * f * f * inside;
              float2 hl = uOrigin + float2(-0.38, -0.42) * R;
              float2 dh = p - hl;
              float spec = exp(-dot(dh, dh) / (R * R * 0.022)) * inside;
              float cr = (r - R * 0.72) / (R * 0.12);
              float caustic = exp(-cr * cr) * smoothstep(0.0, R, d.y) * inside;
              float ringPop = band(r, R * (1.0 + pop * 1.4), (2.0 + 6.0 * pop) * uDp) * pop * (1.0 - pop) * 4.0;
              float3 e = float3(1.0) * (fres * 0.85 + spec * 0.9)
                  + uC1.rgb * (inside * 0.08 + caustic * 0.45)
                  + mix(uC1.rgb, float3(1.0), 0.5) * ringPop;
              return glow(e * uFade);
            }
            """

    /** bloom: six light petals open around the sensor and turn while they fade. */
    const val FP_BLOOM =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float a = atan(d.y, d.x) + uAux * 0.8;
              float open = clamp(uP, 0.0, 1.3);
              float R = uSize * (0.8 + 2.4 * open);
              float petal = pow(abs(cos(3.0 * a)), 0.6);
              float edge = R * (0.35 + 0.65 * petal);
              float m = smoothstep(edge, edge - 2.0 * uDp, r);
              float vein = 0.75 + 0.25 * cos(6.0 * a);
              float t = clamp(r / max(edge, 1.0), 0.0, 1.0);
              float3 col = mix(float3(1.0), mix(uC1.rgb, uC2.rgb, t), 0.6 + 0.4 * t);
              float rim = band(r, edge, 1.5 * uDp) * 0.6;
              float3 e = col * m * (0.3 + 0.4 * t) * vein + col * rim;
              return glow(e * uFade);
            }
            """

    /**
     * rear: a rear sensor's light shines through the phone. A soft bloom with fingerprint ridges
     * grows from where the sensor sits on the back and fades out over the whole screen.
     */
    const val FP_REAR =
        PRELUDE +
            """
            half4 main(float2 p) {
              float r = length(p - uOrigin);
              float k = clamp(uP, 0.0, 1.0);
              float span = length(uRes);
              float bloomR = mix(uSize * 1.5, span * 0.9, k);
              float bloom = exp(-r * r / (bloomR * bloomR)) * (1.0 - k) * 0.55;
              float ridges = 0.5 + 0.5 * sin(r / (3.2 * uDp) - uAux * 6.0);
              float print = exp(-r * r / (uSize * uSize * 4.0)) * ridges * (1.0 - k) * 0.6;
              float ring = band(r, mix(uSize, span * 0.75, k), (6.0 + 30.0 * k) * uDp) * (1.0 - k);
              float3 e = uC1.rgb * (bloom + ring * 0.7) + mix(float3(1.0), uC1.rgb, 0.5) * print;
              return glow(e * uFade);
            }
            """

    /** pulse: a double heartbeat of rings from the sensor. */
    const val FP_PULSE =
        PRELUDE +
            """
            half4 main(float2 p) {
              float r = length(p - uOrigin);
              float k1 = clamp(uP, 0.0, 1.0);
              float k2 = clamp(uAux, 0.0, 1.0);
              float r1 = mix(uSize, uSize * 6.0, uP);
              float r2 = mix(uSize, uSize * 6.0, uAux);
              float e1 = band(r, r1, (3.0 + 10.0 * k1) * uDp) * (1.0 - k1);
              float e2 = band(r, r2, (3.0 + 10.0 * k2) * uDp) * (1.0 - k2) * step(0.002, uAux);
              float core = exp(-r * r / (uSize * uSize)) * ((1.0 - k1) * 0.6 + (1.0 - k2) * 0.3);
              float3 e = uC1.rgb * (e1 + e2 * 0.8) + mix(float3(1.0), uC1.rgb, 0.3) * core * 0.55;
              return glow(e * uFade);
            }
            """

    // ================================================================ face (FACE_ANIM)
    // uScan: scanning level, uAux: monotonic scan phase (fract / sin), uP: success progress.

    /** scan_line: face frame corners under the camera with a scan line; success: check. */
    const val FACE_SCAN_LINE =
        PRELUDE +
            """
            half4 main(float2 p) {
              float k = clamp(uP, 0.0, 1.2);
              float2 c = uOrigin + float2(0.0, 104.0 * uDp);
              float sc = 1.0 - 0.14 * k;
              float2 hs = float2(58.0, 70.0) * uDp * sc;
              float2 q = p - c;
              float sd = sdBox(q, hs, 24.0 * uDp * sc);
              float outline = smoothstep(2.4 * uDp, 0.9 * uDp, abs(sd));
              float corner = smoothstep(hs.x * 0.35, hs.x * 0.5, abs(q.x))
                  * smoothstep(hs.y * 0.4, hs.y * 0.55, abs(q.y));
              float br = outline * max(corner, 0.10 * (1.0 - k));
              float lineY = hs.y * sin(uAux * TAU) * 0.82;
              float dy = (q.y - lineY) / (1.6 * uDp);
              float inside = smoothstep(0.0, -6.0 * uDp, sd);
              float line = exp(-dy * dy) * inside * uScan * (1.0 - clamp(k, 0.0, 1.0));
              float wash = exp(-abs(q.y - lineY) / (18.0 * uDp)) * inside * uScan * 0.12;
              float chk = checkMark(q, 26.0 * uDp, 3.0 * uDp) * smoothstep(0.45, 0.9, k);
              float3 col = mix(uC1.rgb, uC2.rgb, clamp(k * 1.6, 0.0, 1.0));
              float3 e = col * (br * (0.75 + 0.25 * uScan) + wash) + float3(1.0) * (line * 0.8 + chk);
              return glow(e * uFade);
            }
            """

    /** ring_sweep: a comet arc circles the camera while scanning; success closes and bursts it. */
    const val FACE_RING_SWEEP =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float k = clamp(uP, 0.0, 1.0);
              float R = uSize + 11.0 * uDp + 46.0 * uDp * uP;
              float t = clock01(d);
              float lag = fract(fract(uAux) - t);
              float comet = exp(-lag * 5.5) * uScan * (1.0 - k);
              float ringM = smoothstep(2.4 * uDp, 0.9 * uDp, abs(r - R));
              float full = smoothstep(0.0, 0.35, k) * (1.0 - smoothstep(0.55, 1.0, k));
              float3 col = mix(uC1.rgb, uC2.rgb, clamp(k * 2.0, 0.0, 1.0));
              float halo = band(r, R, 9.0 * uDp) * 0.35 * (comet + full);
              float3 e = col * (ringM * (comet + 0.12 * uScan + full) + halo);
              return glow(e * uFade);
            }
            """

    /** glow_pulse: the camera breathes light while scanning; success washes down the top edge. */
    const val FACE_GLOW_PULSE =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float k = clamp(uP, 0.0, 1.0);
              float breath = 0.5 + 0.5 * sin(uAux * TAU);
              float hr = uSize + (16.0 + 8.0 * breath) * uDp;
              float halo = exp(-r * r / (hr * hr)) * uScan * (0.35 + 0.45 * breath);
              float ring = band(r, hr * 0.9, 1.6 * uDp) * uScan * 0.5;
              float spreadY = 24.0 * uDp + 300.0 * uDp * k;
              float spreadX = 60.0 * uDp + uRes.x * k;
              float wash = exp(-(p.y * p.y) / (spreadY * spreadY)) * exp(-(d.x * d.x) / (spreadX * spreadX))
                  * smoothstep(0.0, 0.2, k) * (1.0 - k * 0.6);
              float3 e = uC1.rgb * (halo + ring) + mix(uC1.rgb, float3(1.0), 0.35) * wash * 0.7;
              return glow(e * uFade);
            }
            """

    /** particles: light motes stream into the camera while scanning and burst out on success. */
    const val FACE_PARTICLES =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float a = atan(d.y, d.x);
              float k = clamp(uP, 0.0, 1.2);
              float3 e = float3(0.0);
              for (int i = 0; i < 2; i++) {
                float fi = float(i);
                float n = 20.0 + fi * 10.0;
                float sct = floor((a / TAU + 0.5) * n);
                float h = hash1(float2(sct, fi * 5.0 + 2.0));
                float ang = (sct + 0.5 + (h - 0.5) * 0.6) / n * TAU - PI;
                float inR = uSize + 70.0 * uDp * (1.0 - fract(uAux * (0.8 + 0.4 * h) + h));
                float outR = uSize + (40.0 + 260.0 * h) * uDp * k;
                float pr = mix(inR, outR, smoothstep(0.0, 0.25, k));
                float2 pp = uOrigin + float2(cos(ang), sin(ang)) * pr;
                float sz = (1.0 + 1.6 * h) * uDp;
                float dd = length(p - pp);
                float vis = mix(uScan, 1.0 - clamp(k, 0.0, 1.0), smoothstep(0.0, 0.25, k));
                float pd = (smoothstep(sz, sz * 0.2, dd) + 0.3 * exp(-dd * dd / (sz * sz * 8.0))) * vis;
                e += mix(uC1.rgb, uC2.rgb, h) * pd;
              }
              float core = exp(-dot(d, d) / ((uSize + 6.0 * uDp) * (uSize + 6.0 * uDp))) * uScan * 0.4;
              e += uC1.rgb * core;
              return glow(e * uFade);
            }
            """

    /** lock_morph: a padlock under the camera; its shackle springs open on success. */
    const val FACE_LOCK_MORPH =
        PRELUDE +
            """
            half4 main(float2 p) {
              float k = clamp(uP, 0.0, 1.2);
              float2 c = uOrigin + float2(0.0, 62.0 * uDp);
              float2 q = p - c;
              float body = sdBox(q - float2(0.0, 6.0 * uDp), float2(12.0, 9.5) * uDp, 3.5 * uDp);
              // shackle: a U outline, lifted and turned open around its left leg
              float lift = 5.0 * uDp * k;
              float2 pivot = float2(-6.5 * uDp, -2.0 * uDp);
              float ang = -0.55 * smoothstep(0.25, 1.0, k);
              float2 s = q - pivot - float2(0.0, -lift);
              float cs = cos(ang);
              float sn = sin(ang);
              s = float2(cs * s.x + sn * s.y, -sn * s.x + cs * s.y) + pivot;
              float u = abs(sdBox(s - float2(0.0, -6.0 * uDp), float2(6.5, 8.0) * uDp, 6.5 * uDp)) - 1.3 * uDp;
              u = max(u, s.y - 1.0 * uDp);
              float bodyM = smoothstep(uDp, 0.0, body);
              float shM = smoothstep(uDp, 0.0, u);
              float hole = smoothstep(1.6 * uDp, 0.6 * uDp, length(q - float2(0.0, 5.0 * uDp)));
              float breath = 0.5 + 0.5 * sin(uAux * TAU);
              float halo = exp(-dot(q, q) / (900.0 * uDp * uDp)) * (0.15 + 0.2 * breath) * uScan;
              float3 col = mix(float3(1.0), uC2.rgb, clamp(k * 1.5, 0.0, 1.0));
              float lockA = max(bodyM * (1.0 - hole * 0.9), shM);
              float3 e = col * lockA + uC1.rgb * halo + uC2.rgb * band(length(q), 26.0 * uDp * (1.0 + k), 3.0 * uDp) * 0.4 * k;
              return glow(e * uFade);
            }
            """

    /** iris: an iris of fine fibres around the camera breathes while scanning, dilates on success. */
    const val FACE_IRIS =
        PRELUDE +
            """
            half4 main(float2 p) {
              float2 d = p - uOrigin;
              float r = length(d);
              float a = atan(d.y, d.x);
              float k = clamp(uP, 0.0, 1.0);
              float breath = 0.5 + 0.5 * sin(uAux * TAU);
              float R2 = uSize + 30.0 * uDp + 16.0 * uDp * k;
              float R1 = mix(uSize + 4.0 * uDp + 3.0 * uDp * breath, R2 - 2.0 * uDp, k * k);
              float m = smoothstep(R1 - uDp, R1 + uDp, r) * smoothstep(R2 + uDp, R2 - uDp, r);
              float fib = 0.5 + 0.5 * cos(a * 56.0 + vnoise(float2(a * 9.0, r / (3.0 * uDp))) * 5.0);
              float t = (r - R1) / max(R2 - R1, 1.0);
              float3 col = mix(uC2.rgb, uC1.rgb, clamp(t, 0.0, 1.0));
              float lvl = max(uScan, 1.0 - k) * (0.35 + 0.65 * fib) * m;
              float limbal = band(r, R2, 1.6 * uDp) * max(uScan, k) * 0.8;
              float flash = band(r, R2 + 40.0 * uDp * k, 6.0 * uDp) * k * (1.0 - k) * 2.0;
              float3 e = col * lvl * 0.75 + float3(1.0) * (limbal * 0.5 + flash * 0.6);
              return glow(e * uFade);
            }
            """

    /** island_check: the camera hole grows into a black pill with a green check, iOS style. */
    const val FACE_ISLAND_CHECK =
        PRELUDE +
            """
            half4 main(float2 p) {
              float k = clamp(uP, 0.0, 1.2);
              float hw = uSize + 26.0 * uDp * uScan + 44.0 * uDp * k;
              float hh = max(uSize, 15.0 * uDp + 3.0 * uDp * k);
              float2 q = p - uOrigin;
              float sd = sdBox(q, float2(hw, hh), hh);
              float fill = smoothstep(uDp, -uDp, sd);
              float rim = band(sd, -1.0 * uDp, 1.2 * uDp) * 0.18;
              float2 cq = q - float2(hw - hh, 0.0);
              float chk = checkMark(cq, 9.0 * uDp, 2.2 * uDp) * smoothstep(0.5, 0.9, k);
              float breath = 0.5 + 0.5 * sin(uAux * TAU);
              float dots = 0.0;
              for (int i = 0; i < 3; i++) {
                float fi = float(i);
                float2 dc = q - float2(-hw + hh + fi * 9.0 * uDp, 0.0);
                float on = 0.35 + 0.65 * (0.5 + 0.5 * sin(uAux * TAU - fi * 1.2));
                dots += smoothstep(2.4 * uDp, 1.2 * uDp, length(dc)) * on;
              }
              dots *= uScan * (1.0 - clamp(k * 2.0, 0.0, 1.0)) * step(uSize * 2.2, hw);
              float3 col = uC2.rgb * chk + uC1.rgb * dots + float3(rim);
              return paint(col, max(fill, rim) * uFade);
            }
            """

    // ================================================================ buttons (BUTTON_ANIM)
    // uOrigin: centre of the key on the screen edge, uDir: inward normal, uSize: half key length.

    /** Edge coordinates helper body: u = along the edge, v = inwards from the edge. */
    private const val EDGE =
        """
        float2 edgeUV(float2 p) {
          float2 d = p - uOrigin;
          float2 t = float2(-uDir.y, uDir.x);
          return float2(dot(d, t), dot(d, uDir));
        }
        """

    /** edge_glow: light hugs the edge beside the key and spreads along it. */
    const val BTN_EDGE_GLOW =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = clamp(uP, 0.0, 1.2);
              float len = uSize * (0.6 + 1.1 * k);
              float along = exp(-(uv.x * uv.x) / (len * len));
              float depth = (6.0 + 22.0 * k) * uDp;
              float inw = exp(-max(uv.y, 0.0) / depth) * step(-2.0 * uDp, uv.y);
              float core = exp(-max(uv.y, 0.0) / (2.0 * uDp)) * exp(-(uv.x * uv.x) / (uSize * uSize));
              float3 e = uC1.rgb * along * inw * 0.8 + mix(uC1.rgb, float3(1.0), 0.6) * core * 0.9;
              return glow(e * uFade);
            }
            """

    /** ripple: half rings run into the screen from the key. */
    const val BTN_RIPPLE =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float2 q = float2(uv.x * 0.8, uv.y);
              float r = length(q);
              float k = clamp(uP, 0.0, 1.0);
              float e1 = band(r, mix(uSize * 0.4, uSize * 4.5, uP), (2.0 + 8.0 * k) * uDp) * (1.0 - k);
              float k2 = clamp(uAux, 0.0, 1.0);
              float e2 = band(r, mix(uSize * 0.4, uSize * 4.5, uAux), (2.0 + 8.0 * k2) * uDp) * (1.0 - k2) * step(0.002, uAux);
              float side = step(-1.0 * uDp, uv.y);
              float3 e = uC1.rgb * (e1 + 0.7 * e2) * side;
              return glow(e * uFade);
            }
            """

    /** liquid_drop: a drop of liquid glass swells out of the edge, wobbles and is pulled back. */
    const val BTN_LIQUID_DROP =
        PRELUDE + EDGE +
            """
            float smin(float a, float b, float k) {
              float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
              return mix(b, a, h) - k * h * (1.0 - h);
            }
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = uP;
              float rr = uSize * 0.55 * clamp(k, 0.0, 1.3);
              float cy = rr * 0.9;
              float drop = length(float2(uv.x * (1.0 - 0.12 * uAux), uv.y - cy)) - rr;
              float wall = uv.y + 0.5 * uDp;
              float d = smin(drop, wall, 14.0 * uDp);
              float fill = smoothstep(uDp, -uDp, d) * step(-0.5 * uDp, uv.y);
              float rim = band(d, -1.2 * uDp, 1.4 * uDp);
              float2 hl = float2(-rr * 0.35, cy - rr * 0.4);
              float spec = exp(-dot(uv - hl, uv - hl) / max(rr * rr * 0.05, 1.0)) * fill;
              float hi = clamp(rim * 0.7 + spec, 0.0, 1.0);
              float3 col = mix(uC1.rgb * 0.8, float3(1.0), hi);
              float a = clamp(fill * 0.55 + rim * 0.6 + spec * 0.7, 0.0, 1.0) * uFade;
              return paint(col, a);
            }
            """

    /** line_sweep: a bright hairline runs along the edge in both directions from the key. */
    const val BTN_LINE_SWEEP =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = clamp(uP, 0.0, 1.2);
              float reach = uSize + uRes.y * 0.45 * k;
              float u = abs(uv.x);
              float head = band(u, reach, 22.0 * uDp);
              float trail = smoothstep(reach, 0.0, u) * (1.0 - k) * 0.5;
              float line = exp(-max(uv.y, 0.0) / (1.6 * uDp)) * step(-1.0 * uDp, uv.y);
              float halo = exp(-max(uv.y, 0.0) / (10.0 * uDp)) * step(-1.0 * uDp, uv.y) * 0.35;
              float3 e = mix(uC1.rgb, float3(1.0), 0.55) * (head + trail) * line + uC1.rgb * (head + trail) * halo;
              return glow(e * uFade);
            }
            """

    /** pulse: a key shaped pill echoes on screen beside the key and pulses once. */
    const val BTN_PULSE =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = clamp(uP, 0.0, 1.2);
              float grow = 1.0 + 0.25 * k;
              float2 c = float2(0.0, 7.0 * uDp + 6.0 * uDp * k);
              float sd = sdBox(uv - c, float2(uSize * grow, 3.0 * uDp * grow), 3.0 * uDp * grow);
              float fill = smoothstep(uDp, -uDp, sd);
              float ring = band(sd, 8.0 * uDp * uAux, (1.5 + 3.0 * uAux) * uDp) * (1.0 - clamp(uAux, 0.0, 1.0));
              float3 e = mix(uC1.rgb, float3(1.0), 0.3) * fill * 0.85 + uC1.rgb * ring * 0.8;
              return glow(e * uFade);
            }
            """

    /** spark: a fan of sparks flies inwards from the key and fades. */
    const val BTN_SPARK =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = clamp(uP, 0.0, 1.2);
              float a = atan(uv.x, max(uv.y, 0.0001));
              float r = length(uv);
              float n = 13.0;
              float sct = floor((a / PI + 0.5) * n);
              float h = hash1(float2(sct, 9.0));
              float ang = ((sct + 0.5) / n - 0.5) * PI;
              float len = (20.0 + 70.0 * h) * uDp * k;
              float head = len;
              float tail = max(0.0, len - (14.0 + 10.0 * h) * uDp);
              float perp = abs(sin(a - ang)) * r;
              float streak = smoothstep(1.3 * uDp, 0.2 * uDp, perp) * smoothstep(tail, head, r) * step(r, head)
                  * step(0.0, uv.y);
              float tipD = length(uv - float2(sin(ang), cos(ang)) * head);
              float tip = smoothstep(3.0 * uDp, 0.8 * uDp, tipD);
              float flash = exp(-dot(uv, uv) / (uSize * uSize * 0.25)) * (1.0 - clamp(k, 0.0, 1.0));
              float3 e = mix(uC1.rgb, float3(1.0, 0.95, 0.8), h) * (streak * 0.8 + tip) * (1.0 - clamp(k - 0.4, 0.0, 1.0))
                  + float3(1.0) * flash * 0.8;
              return glow(e * uFade);
            }
            """

    /** glass: a frosted glass capsule mirrors the key on screen with a moving specular glint. */
    const val BTN_GLASS =
        PRELUDE + EDGE +
            """
            half4 main(float2 p) {
              float2 uv = edgeUV(p);
              float k = clamp(uP, 0.0, 1.2);
              float hw = uSize * (0.8 + 0.3 * k);
              float hh = 9.0 * uDp * (0.6 + 0.4 * k);
              float2 c = float2(0.0, 6.0 * uDp + hh * k);
              float sd = sdBox(uv - c, float2(hw, hh), hh);
              float fill = smoothstep(uDp, -uDp, sd);
              float rim = band(sd, -0.8 * uDp, 1.0 * uDp);
              float gx = mix(-hw, hw, clamp(uAux, 0.0, 1.0));
              float glint = exp(-((uv.x - gx) * (uv.x - gx)) / (36.0 * uDp * uDp)) * fill;
              float3 col = mix(mix(float3(1.0), uC1.rgb, 0.22), float3(1.0), clamp(glint + rim * 0.5, 0.0, 1.0));
              float a = clamp(fill * 0.32 + rim * 0.55 + glint * 0.35, 0.0, 1.0) * uFade;
              return paint(col, a);
            }
            """
}
