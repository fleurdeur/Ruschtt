//! Volumetric clouds SkSL shaders, ported from effects.cpp (kVolumetricClouds/kVolumetricComposite).
pub const KVOLUMETRICCLOUDS: &str = r####"
uniform float2 size;
uniform float time;
uniform float coverage;
uniform float density;
uniform float height;
uniform float thickness;
uniform float scale;
uniform float2 wind;
uniform float evolution;
uniform float3 camPos;
uniform float2 camAngles;
uniform float3 sunDir;
uniform half4 sunColor;
uniform half4 lightColor;
uniform half4 shadowColor;
uniform half4 skyTop;
uniform half4 skyHorizon;
uniform float sky;
uniform float seed;
uniform float quality;

float hash31(float3 p) {
    p = fract(p * float3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.x + p.y) * p.z);
}

float vnoise3(float3 p) {
    float3 i = floor(p);
    float3 f = fract(p);
    float3 u = f * f * (3.0 - 2.0 * f);
    float a = mix(hash31(i), hash31(i + float3(1.0, 0.0, 0.0)), u.x);
    float b = mix(hash31(i + float3(0.0, 1.0, 0.0)), hash31(i + float3(1.0, 1.0, 0.0)), u.x);
    float c = mix(hash31(i + float3(0.0, 0.0, 1.0)), hash31(i + float3(1.0, 0.0, 1.0)), u.x);
    float d = mix(hash31(i + float3(0.0, 1.0, 1.0)), hash31(i + float3(1.0, 1.0, 1.0)), u.x);
    return mix(mix(a, b, u.y), mix(c, d, u.y), u.z);
}

float baseCloud(float3 at, float3 ro, float hMin, float hThick, float invScale, float3 drift, float thr) {
    float2 rel = at.xz - ro.xz;
    float droop = dot(rel, rel) * 0.0012;
    float h = clamp((at.y + droop - hMin) / hThick, 0.0, 1.0);
    float profile = smoothstep(0.0, 0.15, h) * smoothstep(1.0, 0.22, h);
    if (profile <= 0.001) return 0.0;
    float3 q = (at + drift) * (0.68 * invScale);
    float n0 = vnoise3(q);
    float n1 = vnoise3(q * 2.13 + float3(13.7, 7.3, 19.1));
    float raw = clamp((n0 * 0.62 + n1 * 0.38 - 0.25) / 0.50, 0.0, 1.0);
    float shaped = raw * (0.32 + 0.68 * profile);
    float d = clamp((shaped - thr * (0.44 + 0.56 * h)) / max(1.0 - thr * 0.72, 0.16), 0.0, 1.0);
    return d * profile;
}

float sampleCloud(float3 at, float3 ro, float hMin, float hThick, float invScale, float3 drift, float thr, float octaves) {
    float d = baseCloud(at, ro, hMin, hThick, invScale, drift, thr);
    if (d <= 0.0 || octaves < 2.5) return d;
    float3 q = (at + drift) * (0.68 * invScale);
    float detail = vnoise3(q * 4.21 + float3(29.3, 11.9, 5.7));
    float w = 0.30;
    if (octaves > 3.5) {
        detail = detail * 0.64 + vnoise3(q * 8.37 + float3(41.1, 23.7, 37.3)) * 0.36;
        w = 0.36;
    }
    if (octaves > 4.5) {
        detail = detail * 0.78 + vnoise3(q * 16.7 + float3(7.9, 53.3, 17.7)) * 0.22;
        w = 0.40;
    }
    float erode = clamp((detail - 0.24) / 0.52, 0.0, 1.0);
    d -= (1.0 - erode) * w * (0.35 + 0.65 * (1.0 - d));
    return max(d, 0.0);
}

half4 main(float2 p) {
    float2 sz = max(size, float2(1.0));
    float2 uv = (p / sz) * 2.0 - 1.0;
    uv.x *= sz.x / sz.y;
    float3 rd = normalize(float3(uv.x, -uv.y, 1.45));
    float cy = cos(camAngles.x), sy = sin(camAngles.x);
    float cx = cos(camAngles.y), sx = sin(camAngles.y);
    rd = float3(rd.x, rd.y * cx + rd.z * sx, -rd.y * sx + rd.z * cx);
    rd = float3(rd.x * cy + rd.z * sy, rd.y, -rd.x * sy + rd.z * cy);
    float3 ro = float3(camPos.x * 0.02, 0.15 + camPos.y * 0.01, camPos.z * 0.02);

    float up = clamp(rd.y, 0.0, 1.0);
    float3 skyCol = mix(float3(skyHorizon.rgb), float3(skyTop.rgb), pow(up, 0.52));
    if (rd.y < 0.0) {
        skyCol = mix(float3(skyHorizon.rgb), float3(skyHorizon.rgb) * 0.72, clamp(-rd.y * 2.2, 0.0, 1.0));
    }
    float cosT = dot(rd, sunDir);
    float sunDot = max(cosT, 0.0);
    float sunDisc = smoothstep(0.9978, 0.9994, cosT);
    skyCol += float3(sunColor.rgb) * (pow(sunDot, 12.0) * 0.18 + pow(sunDot, 140.0) * 0.48 + sunDisc * 1.15);

    float hMin = max(height, 0.15);
    float hThick = max(thickness, 0.15);
    float hMax = hMin + hThick;
    float tCap = 22.0;
    float t0 = 1.0;
    float t1 = 0.0;
    bool inSlab = ro.y >= hMin && ro.y <= hMax;
    if (abs(rd.y) > 0.02) {
        float ta = (hMin - ro.y) / rd.y;
        float tb = (hMax - ro.y) / rd.y;
        t0 = max(min(ta, tb), 0.0);
        t1 = min(max(ta, tb), tCap);
        t1 = min(t1, t0 + 9.5);
    } else if (inSlab) {
        t0 = 0.0;
        t1 = 9.5;
    }

    int maxSteps = quality < 0.5 ? 8 : (quality < 1.5 ? 12 : (quality < 2.5 ? 20 : 32));
    float octaves = quality < 0.5 ? 2.0 : (quality < 1.5 ? 3.0 : (quality < 2.5 ? 4.0 : 5.0));
    int sunTaps = quality < 0.5 ? 0 : (quality < 2.5 ? 1 : 2);

    float3 accum = float3(0.0);
    float trans = 1.0;
    float horFade = inSlab ? 1.0 : smoothstep(0.025, 0.15, abs(rd.y));
    if (t1 > t0 + 0.001 && horFade > 0.001 && coverage > 0.001 && density > 0.001) {
        float invScale = 1.0 / max(scale, 0.05);
        float3 drift = float3(-wind.x * time + seed * 17.31, evolution * 0.35 + seed * 9.17, -wind.y * time + seed * 29.43);
        float cov = clamp(coverage, 0.0, 1.0);
        float thr = mix(0.84, 0.14, cov);
        float gStep = 1.08;
        float span = t1 - t0;
        float dt = span * (gStep - 1.0) / max(pow(gStep, float(maxSteps)) - 1.0, 0.0001);
        float ign = fract(52.9829189 * fract(dot(p, float2(0.06711056, 0.00583715))));
        float t = t0 + dt * ign;
        float g = 0.6;
        float hg = (1.0 - g * g) / (4.0 * 3.14159265 * pow(max(1.0 + g * g - 2.0 * g * cosT, 0.08), 1.5));
        float phase = mix(0.45, clamp(hg * 1.40, 0.0, 2.2), 0.60);
        for (int i = 0; i < 32; i++) {
            if (i >= maxSteps || t >= t1 || trans < 0.05) break;
            float3 at = ro + rd * t;
            float edgeFade = smoothstep(tCap, tCap * 0.35, t) * horFade;
            float dens = sampleCloud(at, ro, hMin, hThick, invScale, drift, thr, octaves) * edgeFade;
            if (dens > 0.002) {
                float2 rel = at.xz - ro.xz;
                float h = clamp((at.y + dot(rel, rel) * 0.0012 - hMin) / hThick, 0.0, 1.0);
                float sunAtten = mix(0.28, 0.98, h);
                if (sunTaps >= 1) {
                    float sd1 = baseCloud(at + sunDir * (hThick * 0.25), ro, hMin, hThick, invScale, drift, thr);
                    float od = sd1 * density * hThick * 0.70;
                    if (sunTaps >= 2) {
                        float sd2 = baseCloud(at + sunDir * (hThick * 0.60), ro, hMin, hThick, invScale, drift, thr);
                        od = (sd1 * 0.42 + sd2 * 0.58) * density * hThick * 0.92;
                    }
                    float beer = max(exp(-od * 1.65), 0.26 * exp(-od * 0.35));
                    float powder = 1.0 - exp(-dens * density * 3.4);
                    sunAtten = beer * mix(1.0, powder * 1.70, 0.45);
                }
                float3 amb = mix(float3(shadowColor.rgb), mix(float3(lightColor.rgb), float3(skyTop.rgb), 0.25), 0.18 + 0.68 * h);
                float3 direct = float3(lightColor.rgb) * mix(float3(1.0), float3(sunColor.rgb), 0.42) * (sunAtten * phase * 1.55);
                float3 stepCol = amb * (0.54 + 0.30 * (1.0 - sunAtten)) + direct;
                if (sky > 0.5) {
                    float distFade = exp(-max(t - 5.0, 0.0) * 0.06);
                    stepCol = mix(float3(skyHorizon.rgb), stepCol, distFade);
                }
                float stepTrans = exp(-dens * density * dt * 2.15);
                accum += trans * (1.0 - stepTrans) * stepCol;
                trans *= stepTrans;
            }
            t += dt;
            dt *= gStep;
        }
    }
    if (sky > 0.5) {
        float3 col = clamp(accum + trans * skyCol, 0.0, 1.0);
        return half4(half3(col), 1.0);
    }
    float ca = clamp(1.0 - trans, 0.0, 1.0);
    float3 col = clamp(accum, 0.0, ca);
    return half4(half3(col), half(ca));
}
"####;

pub const KVOLUMETRICCOMPOSITE: &str = r####"
uniform shader image;
uniform shader clouds;
uniform float sky;
half4 main(float2 p) {
    half4 src = image.eval(p);
    if (src.a <= 0.0001) return half4(0.0);
    half4 cl = clouds.eval(p);
    if (sky > 0.5) return half4(cl.rgb * src.a, src.a);
    return half4(cl.rgb * src.a + src.rgb * (1.0 - cl.a), src.a);
}
"####;

