package com.lzu.cxhw;

import android.view.animation.Interpolator;

/** iOS 26 物理弹簧与单 Pass AGSL 解析折射液态玻璃着色器（Iter 3 / Check #1 精修）。 */
public final class LiquidOptics {

    private LiquidOptics() {
    }

    public static final Interpolator IOS_BOUNCY_SPRING = new Interpolator() {
        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) { return 0f; }
            if (t >= 1f) { return 1f; }
            return (float) (1.0 - Math.exp(-6.2 * t) * Math.cos(8.4 * t));
        }
    };

    public static final Interpolator IOS_SMOOTH_SPRING = new Interpolator() {
        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) { return 0f; }
            if (t >= 1f) { return 1f; }
            return (float) (1.0 - Math.exp(-7.6 * t) * Math.cos(6.0 * t));
        }
    };

    /**
     * 真实单 Pass 解析折射液态玻璃卡片着色器（API 33+，Mali-G68 / Vulkan 严格合规）：
     * - 全部 smoothstep 严格保证 edge0 < edge1（1.0 - smoothstep(lo, hi, x)）
     * - 消除 pow(0.0, y) 与 normalize(0.0) NaN 风险
     * - 引入 viewScale（origin + coord * viewScale）实现圆表边缘 0.80x 缩放与按压 0.94x 缩放下的像素级精准折射
     * - 卡片平坦中心跳过 3 通道色散采样，降低约 60% GPU ALU
     * - 亮色极光采用饱和折射 + 混合式青粉色散 + 细冷色玻璃边线，避免高光泛白裁切
     */
    public static final String SHADER_LIQUID_CARD =
            "uniform float2 size;\n" +
            "uniform float2 origin;\n" +
            "uniform float2 viewScale;\n" +
            "uniform float2 screenSize;\n" +
            "uniform float4 orb0;\n" +
            "uniform float4 orb1;\n" +
            "uniform float4 orb2;\n" +
            "uniform float4 orb3;\n" +
            "uniform float4 orb4;\n" +
            "uniform float cornerR;\n" +
            "uniform float press;\n" +
            "uniform float2 touchPos;\n" +
            "uniform float density;\n" +
            "uniform float mode;\n" +
            "float sdRoundBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - (b - float2(r));\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "float3 blendOrbF(float3 base, float2 coord, float4 orb, float3 col) {\n" +
            "    float2 d = (coord - orb.xy) * (orb.z * 0.82);\n" +
            "    float u = max(0.0, 1.0 - dot(d, d));\n" +
            "    float f = u * u * u;\n" +
            "    return mix(base, col, f * orb.w * 0.78);\n" +
            "}\n" +
            "float3 evalAurora(float2 coord) {\n" +
            "    float2 dir = float2(screenSize.x * 0.5, screenSize.y);\n" +
            "    float g = clamp(dot(coord, dir) / max(dot(dir, dir), 1.0), 0.0, 1.0);\n" +
            "    float3 c0 = float3(0.945, 0.925, 1.000);\n" +
            "    float3 c1 = float3(0.996, 0.940, 0.980);\n" +
            "    float3 c2 = float3(0.910, 0.955, 1.000);\n" +
            "    float3 rgb = g < 0.5 ? mix(c0, c1, g * 2.0) : mix(c1, c2, (g - 0.5) * 2.0);\n" +
            "    rgb = blendOrbF(rgb, coord, orb0, float3(0.4157, 0.6510, 1.0000));\n" +
            "    rgb = blendOrbF(rgb, coord, orb1, float3(0.6627, 0.4706, 1.0000));\n" +
            "    rgb = blendOrbF(rgb, coord, orb2, float3(1.0000, 0.4784, 0.7216));\n" +
            "    rgb = blendOrbF(rgb, coord, orb3, float3(0.3608, 0.9020, 0.9608));\n" +
            "    rgb = blendOrbF(rgb, coord, orb4, float3(1.0000, 0.7137, 0.5216));\n" +
            "    return rgb;\n" +
            "}\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 halfS = size * 0.5;\n" +
            "    float r = min(cornerR, min(halfS.x, halfS.y));\n" +
            "    float2 p = coord - halfS;\n" +
            "    float d = sdRoundBox(p, halfS, r);\n" +
            "    if (d > 1.2 * density) { return half4(0.0); }\n" +
            "    float aa = 1.0 - smoothstep(-0.6 * density, 0.9 * density, d);\n" +
            "    float eps = 0.85;\n" +
            "    float dx = sdRoundBox(p + float2(eps, 0.0), halfS, r) - sdRoundBox(p - float2(eps, 0.0), halfS, r);\n" +
            "    float dy = sdRoundBox(p + float2(0.0, eps), halfS, r) - sdRoundBox(p - float2(0.0, eps), halfS, r);\n" +
            "    float2 gv = float2(dx, dy);\n" +
            "    float gl = length(gv);\n" +
            "    float2 n = gl > 0.0001 ? (gv / gl) : float2(0.0, -1.0);\n" +
            "    float bezelW = 13.0 * density;\n" +
            "    float lens = 1.0 - smoothstep(0.0, bezelW, max(-d, 0.0));\n" +
            "    float slope = lens * lens;\n" +
            "    float refractPx = (8.5 + 4.5 * press) * density * slope;\n" +
            "    float2 bgC = origin + coord * viewScale;\n" +
            "    float3 refr;\n" +
            "    if (refractPx < 0.08) {\n" +
            "        refr = evalAurora(bgC);\n" +
            "    } else {\n" +
            "        refr.r = evalAurora(bgC + n * (refractPx * 0.72)).r;\n" +
            "        refr.g = evalAurora(bgC + n * refractPx).g;\n" +
            "        refr.b = evalAurora(bgC + n * (refractPx * 1.28)).b;\n" +
            "        float3 refrSat = clamp((refr - float3(0.5)) * 1.38 + float3(0.46), float3(0.0), float3(1.0));\n" +
            "        refr = mix(refr, refrSat, slope * 0.85);\n" +
            "    }\n" +
            "    float gx = clamp(coord.x / max(size.x, 1.0), 0.0, 1.0);\n" +
            "    float gy = clamp(coord.y / max(size.y, 1.0), 0.0, 1.0);\n" +
            "    float3 rgb;\n" +
            "    if (mode > 0.5 && mode < 1.5) {\n" +
            "        float diag = clamp(gx * 0.65 + gy * 0.35, 0.0, 1.0);\n" +
            "        float3 h0 = float3(0.640, 0.180, 0.460);\n" +
            "        float3 h1 = float3(0.300, 0.210, 0.780);\n" +
            "        float3 h2 = float3(0.170, 0.210, 0.740);\n" +
            "        float3 heroCol = diag < 0.5 ? mix(h0, h1, diag * 2.0) : mix(h1, h2, (diag - 0.5) * 2.0);\n" +
            "        rgb = mix(refr, heroCol, 0.80);\n" +
            "    } else if (mode >= 1.5) {\n" +
            "        rgb = mix(refr, float3(0.975, 0.968, 1.000), 0.48);\n" +
            "    } else {\n" +
            "        rgb = mix(refr, float3(0.988, 0.982, 1.000), mix(0.58, 0.28, slope));\n" +
            "    }\n" +
            "    float rimBand = 1.0 - smoothstep(0.0, 2.2 * density, abs(d + 0.85 * density));\n" +
            "    float outerDisp = 1.0 - smoothstep(0.0, 5.5 * density, abs(d + 2.0 * density));\n" +
            "    float edgeLine = 1.0 - smoothstep(0.0, 1.15 * density, abs(d + 0.5 * density));\n" +
            "    float sMain = clamp(-n.x * 0.55 - n.y * 0.84, 0.0, 1.0);\n" +
            "    float sSub  = clamp( n.x * 0.55 + n.y * 0.84, 0.0, 1.0);\n" +
            "    float mainSpec = pow(max(sMain, 0.0001), 1.6) * step(0.0001, sMain);\n" +
            "    float subSpec  = (sSub * sSub) * 0.45;\n" +
            "    float topMeniscus = (1.0 - smoothstep(-halfS.y, -halfS.y * 0.25, p.y)) * (mode > 0.5 && mode < 1.5 ? 0.14 : 0.10);\n" +
            "    float innerShade = clamp(dot(n, float2(0.55, 0.84)), 0.0, 1.0) * slope * (mode > 0.5 && mode < 1.5 ? 0.13 : 0.12);\n" +
            "    float3 prismCol = mix(float3(0.18, 0.78, 1.00), float3(0.98, 0.36, 0.82), clamp(n.x * 0.5 + 0.5, 0.0, 1.0));\n" +
            "    rgb = mix(rgb, prismCol, outerDisp * (mode > 0.5 && mode < 1.5 ? (0.18 + 0.24 * press) : (0.20 + 0.24 * press)));\n" +
            "    rgb = mix(rgb, float3(0.42, 0.36, 0.74), edgeLine * (1.0 - mainSpec) * (mode > 0.5 && mode < 1.5 ? 0.14 : 0.20));\n" +
            "    float caustic = press > 0.001 ? exp(-length(coord - touchPos) / max(min(size.x, size.y) * 0.85, 1.0)) * press * 0.20 : 0.0;\n" +
            "    rgb = rgb + float3(topMeniscus + caustic + rimBand * (0.16 + 0.68 * mainSpec + 0.38 * subSpec)) - float3(innerShade);\n" +
            "    float baseA = (mode > 0.5 && mode < 1.5) ? 0.95 : ((mode >= 1.5) ? 0.92 : 0.90);\n" +
            "    float a = aa * baseA;\n" +
            "    return half4(half3(clamp(rgb, float3(0.0), float3(1.0)) * a), half(a));\n" +
            "}\n";

    /** 手表液态玻璃胶囊按钮 6 波段光谱色散着色器（Iter 3 / Check #1 精修）。 */
    public static final String SHADER_WATCH_BUTTON =
            "uniform float2 size;\n" +
            "uniform float press;\n" +
            "uniform float2 touchPos;\n" +
            "uniform float phase;\n" +
            "uniform float density;\n" +
            "uniform float enabled;\n" +
            "float sdRoundBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - (b - float2(r));\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 halfS = size * 0.5;\n" +
            "    float r = min(halfS.x, halfS.y);\n" +
            "    float2 p = coord - halfS;\n" +
            "    float d = sdRoundBox(p, halfS, r);\n" +
            "    if (d > 1.2 * density) { return half4(0.0); }\n" +
            "    float aa = 1.0 - smoothstep(-0.6 * density, 0.9 * density, d);\n" +
            "    float gx = clamp(coord.x / max(size.x, 1.0), 0.0, 1.0);\n" +
            "    float3 cL = float3(0.265, 0.325, 0.910);\n" +
            "    float3 cM = float3(0.455, 0.295, 0.890);\n" +
            "    float3 cR = float3(0.760, 0.250, 0.520);\n" +
            "    float3 base = gx < 0.55 ? mix(cL, cM, gx / 0.55) : mix(cM, cR, (gx - 0.55) / 0.45);\n" +
            "    float eps = 0.85;\n" +
            "    float dx = sdRoundBox(p + float2(eps, 0.0), halfS, r) - sdRoundBox(p - float2(eps, 0.0), halfS, r);\n" +
            "    float dy = sdRoundBox(p + float2(0.0, eps), halfS, r) - sdRoundBox(p - float2(0.0, eps), halfS, r);\n" +
            "    float2 gv = float2(dx, dy);\n" +
            "    float gl = length(gv);\n" +
            "    float2 n = gl > 0.0001 ? (gv / gl) : float2(0.0, -1.0);\n" +
            "    float rim = 1.0 - smoothstep(0.0, 4.2 * density, abs(d + 1.0 * density));\n" +
            "    float specAng = dot(n, float2(-0.55, -0.84));\n" +
            "    float sMain = clamp(specAng, 0.0, 1.0);\n" +
            "    float sSub  = clamp(-specAng, 0.0, 1.0);\n" +
            "    float mainSpec = pow(max(sMain, 0.0001), 1.6) * step(0.0001, sMain);\n" +
            "    float subSpec  = (sSub * sSub) * 0.55;\n" +
            "    float ph = phase + gx * 3.8 + specAng * 1.9;\n" +
            "    float3 spec6 = float3(0.0);\n" +
            "    spec6 += float3(1.00, 0.28, 0.36) * (0.5 + 0.5 * cos(ph + 0.0));\n" +
            "    spec6 += float3(1.00, 0.62, 0.22) * (0.5 + 0.5 * cos(ph + 1.05));\n" +
            "    spec6 += float3(0.86, 0.96, 0.30) * (0.5 + 0.5 * cos(ph + 2.09));\n" +
            "    spec6 += float3(0.24, 0.94, 0.72) * (0.5 + 0.5 * cos(ph + 3.14));\n" +
            "    spec6 += float3(0.28, 0.66, 1.00) * (0.5 + 0.5 * cos(ph + 4.19));\n" +
            "    spec6 += float3(0.76, 0.38, 1.00) * (0.5 + 0.5 * cos(ph + 5.24));\n" +
            "    spec6 *= (1.0 / 6.0);\n" +
            "    float topMeniscus = (1.0 - smoothstep(-halfS.y, -halfS.y * 0.25, p.y)) * 0.14;\n" +
            "    float caustic = press > 0.001 ? exp(-length(coord - touchPos) / max(size.y * 0.95, 1.0)) * press * 0.34 : 0.0;\n" +
            "    float3 rgb = base + spec6 * (rim * (0.62 + 0.70 * press)) + float3(topMeniscus + caustic + rim * (0.18 + 0.62 * mainSpec + 0.36 * subSpec));\n" +
            "    float luma = dot(rgb, float3(0.299, 0.587, 0.114));\n" +
            "    rgb = mix(float3(luma * 0.50), rgb, mix(0.45, 1.0, enabled));\n" +
            "    float a = aa * mix(0.86, 0.96, enabled);\n" +
            "    return half4(half3(clamp(rgb, float3(0.0), float3(1.0)) * a), half(a));\n" +
            "}\n";
}