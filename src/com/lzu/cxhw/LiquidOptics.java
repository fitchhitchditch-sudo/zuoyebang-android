package com.lzu.cxhw;

import android.view.animation.Interpolator;

/**
 * 对标 iOS 26 与 GitHub Kyant0/AndroidLiquidGlass（Backdrop）的物理光学着色器与流体弹簧：
 * 1. 水晶级清透中心（零灰雾/零泛白）+ 强半球倒角折射（circleMap, 18dp 厚玻璃倒角）；
 * 2. 真实 6 波段物理光谱色散（红/橙/黄绿/青/蓝/紫 6 路波长错位采样，边缘色散清脆锐利如真水晶）；
 * 3. 双角度锐利玻璃高光（左上 -45° + 右下 +135°）；
 * 4. 支持「透明透镜」「底部毛玻璃折射坞」「彩色液态玻璃按钮（立即同步）」三套专用 AGSL 着色器。
 */
public final class LiquidOptics {

    private LiquidOptics() {
    }

    /** iOS 26 优雅 Q 弹果冻弹簧（舒缓有张力，约 7.5% 优雅过冲）。 */
    public static final Interpolator IOS_BOUNCY_SPRING = new Interpolator() {
        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) {
                return 0f;
            }
            if (t >= 1f) {
                return 1f;
            }
            return (float) (1.0 - Math.exp(-6.2 * t) * Math.cos(8.4 * t));
        }
    };

    /** iOS 26 柔滑阻尼弹簧（约 2.8% 轻微过冲）。 */
    public static final Interpolator IOS_SMOOTH_SPRING = new Interpolator() {
        @Override
        public float getInterpolation(float t) {
            if (t <= 0f) {
                return 0f;
            }
            if (t >= 1f) {
                return 1f;
            }
            return (float) (1.0 - Math.exp(-7.6 * t) * Math.cos(6.0 * t));
        }
    };

    /**
     * 水晶级液态玻璃滑钮 AGSL 着色器（精确复刻参考视频的强曲边折射 + 清晰 6 波段棱镜色散）：
     * - 中心如清水般晶莹通透（绝不发白发灰），微放大 1.04x；
     * - 边缘厚玻璃倒角（17.5dp）以 circleMap 强力折射弯曲底层文字、图标与轨道边线；
     * - 6 波段物理光谱色散在曲边高对比处自然迸发红/橙/青/蓝紫清晰折射色散；
     * - 双角度锐利白光反射边勾勒立体玻璃厚度。
     */
    public static final String SHADER_LENS_CLEAR =
            "uniform shader content;\n" +
            "uniform float2 lensCenter;\n" +
            "uniform float2 lensHalf;\n" +
            "uniform float cornerR;\n" +
            "uniform float glassness;\n" +
            "uniform float density;\n" +
            "\n" +
            "float sdRoundBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - (b - float2(r));\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "\n" +
            "half3 safeEval(float2 uv) {\n" +
            "    half4 s = content.eval(uv);\n" +
            "    if (s.a >= half(0.995)) {\n" +
            "        return s.rgb;\n" +
            "    }\n" +
            "    half3 bg = half3(0.960, 0.948, 0.996);\n" +
            "    return s.rgb + bg * (half(1.0) - s.a);\n" +
            "}\n" +
            "\n" +
            "float circleMap(float t) {\n" +
            "    float c = clamp(t, 0.0, 1.0);\n" +
            "    return 1.0 - sqrt(max(0.0, 1.0 - c * c));\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 p = coord - lensCenter;\n" +
            "    float d = sdRoundBox(p, lensHalf, cornerR);\n" +
            "    if (d > 1.5 * density) {\n" +
            "        return half4(0.0);\n" +
            "    }\n" +
            "    float aa = smoothstep(1.1 * density, -0.6 * density, d);\n" +
            "\n" +
            "    float eps = 0.85;\n" +
            "    float dx = sdRoundBox(p + float2(eps, 0.0), lensHalf, cornerR) - sdRoundBox(p - float2(eps, 0.0), lensHalf, cornerR);\n" +
            "    float dy = sdRoundBox(p + float2(0.0, eps), lensHalf, cornerR) - sdRoundBox(p - float2(0.0, eps), lensHalf, cornerR);\n" +
            "    float2 n = normalize(float2(dx, dy) + float2(0.0001));\n" +
            "\n" +
            "    // 立体厚玻璃倒角：外圈约 17.5dp 曲边产生强烈鱼眼/弯月面折射，中心保持绝对清晰\n" +
            "    float bevelH = min(cornerR * 0.78, 17.5 * density);\n" +
            "    float bevelT = clamp(1.0 - (-d) / max(bevelH, 1.0), 0.0, 1.0);\n" +
            "    float curve = circleMap(bevelT);\n" +
            "\n" +
            "    // 1. 中心清晰微放大 (0.955) + 曲边强力物理折射 (24dp)\n" +
            "    float2 basePos = lensCenter + p * mix(1.0, 0.955, glassness);\n" +
            "    float2 refractVec = -n * (curve * 24.0 * density * glassness);\n" +
            "\n" +
            "    // 2. 6 波段高清晰物理光谱色散（红/橙/黄绿/青/蓝/紫，高对比边缘呈现真棱镜彩虹折射）\n" +
            "    float disp = 0.56 * glassness;\n" +
            "    half3 c0 = safeEval(basePos + refractVec * (1.0 - 1.50 * disp)); // 红\n" +
            "    half3 c1 = safeEval(basePos + refractVec * (1.0 - 0.90 * disp)); // 橙\n" +
            "    half3 c2 = safeEval(basePos + refractVec * (1.0 - 0.30 * disp)); // 黄绿\n" +
            "    half3 c3 = safeEval(basePos + refractVec * (1.0 + 0.30 * disp)); // 青绿\n" +
            "    half3 c4 = safeEval(basePos + refractVec * (1.0 + 0.90 * disp)); // 蓝\n" +
            "    half3 c5 = safeEval(basePos + refractVec * (1.0 + 1.50 * disp)); // 紫\n" +
            "    half3 rgb = half3(\n" +
            "        c0.r * half(0.50) + c1.r * half(0.35) + c5.r * half(0.15),\n" +
            "        c1.g * half(0.18) + c2.g * half(0.34) + c3.g * half(0.34) + c4.g * half(0.14),\n" +
            "        c3.b * half(0.16) + c4.b * half(0.42) + c5.b * half(0.42)\n" +
            "    );\n" +
            "\n" +
            "    // 3. 清水级通透度 + 色彩鲜活度提升（1.20x 饱和度，绝不发白发糊）\n" +
            "    half luma = dot(rgb, half3(0.299, 0.587, 0.114));\n" +
            "    rgb = mix(half3(luma), rgb, half(1.20));\n" +
            "\n" +
            "    // 4. 立体玻璃曲面高光与极细倒角内影\n" +
            "    float rimMask = smoothstep(2.4 * density, 0.0, abs(d + 0.7 * density));\n" +
            "    float mainSpec = pow(clamp(-n.x * 0.55 - n.y * 0.84, 0.0, 1.0), 1.5);\n" +
            "    float subSpec  = pow(clamp( n.x * 0.55 + n.y * 0.84, 0.0, 1.0), 2.0) * 0.65;\n" +
            "    float fresnel  = pow(bevelT, 2.8) * 0.24;\n" +
            "    rgb += half3((rimMask * (0.28 + 0.92 * mainSpec + 0.72 * subSpec) + fresnel) * glassness);\n" +
            "\n" +
            "    // 外缘 1dp 玻璃厚度暗折射边，让水滴边缘与浅色背景清晰分离\n" +
            "    float edgeContrast = smoothstep(2.0 * density, 0.0, abs(d + 2.2 * density)) * (1.0 - mainSpec) * 0.085 * glassness;\n" +
            "    rgb -= half3(edgeContrast * 0.9, edgeContrast * 0.85, edgeContrast * 0.5);\n" +
            "\n" +
            "    half outA = half(aa * glassness);\n" +
            "    return half4(clamp(rgb, half3(0.0), half3(1.0)) * outA, outA);\n" +
            "}\n";

    /**
     * 底部悬浮液态玻璃操作坞 AGSL 着色器（v2.13 GPU RenderEffect 1:1 链式毛玻璃）：
     * backdrop 已被系统级 RenderEffect.createBlurEffect 做过真实 GPU 高斯模糊（1:1 原生分辨率），
     * 着色器只需 3 次 RGB 采样完成 circleMap 强曲边折射 + 物理边缘色散 + 双角度镜面高光，输出严格预乘 Alpha。
     */
    public static final String SHADER_DOCK_FROSTED =
            "uniform shader backdrop;\n" +
            "uniform float2 size;\n" +
            "uniform float density;\n" +
            "\n" +
            "float sdRoundBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - (b - float2(r));\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "\n" +
            "float circleMap(float t) {\n" +
            "    float c = clamp(t, 0.0, 1.0);\n" +
            "    return 1.0 - sqrt(max(0.0, 1.0 - c * c));\n" +
            "}\n" +
            "\n" +
            "half3 safeBackdrop(float2 pos) {\n" +
            "    float2 p = clamp(pos, float2(1.0), max(size - float2(1.0), float2(1.0)));\n" +
            "    half4 s = backdrop.eval(p);\n" +
            "    if (s.a >= half(0.995)) {\n" +
            "        return s.rgb;\n" +
            "    }\n" +
            "    if (s.a <= half(0.004)) {\n" +
            "        return half3(0.965, 0.950, 1.0);\n" +
            "    }\n" +
            "    return clamp(s.rgb / s.a, half3(0.0), half3(1.0));\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 halfS = size * 0.5;\n" +
            "    float r = halfS.y;\n" +
            "    float2 p = coord - halfS;\n" +
            "    float d = sdRoundBox(p, halfS, r);\n" +
            "    if (d > 1.2 * density) {\n" +
            "        return half4(0.0);\n" +
            "    }\n" +
            "    float aa = smoothstep(1.0 * density, -0.6 * density, d);\n" +
            "\n" +
            "    float eps = 1.0;\n" +
            "    float dx = sdRoundBox(p + float2(eps, 0.0), halfS, r) - sdRoundBox(p - float2(eps, 0.0), halfS, r);\n" +
            "    float dy = sdRoundBox(p + float2(0.0, eps), halfS, r) - sdRoundBox(p - float2(0.0, eps), halfS, r);\n" +
            "    float2 n = normalize(float2(dx, dy) + float2(0.0001));\n" +
            "\n" +
            "    float bevelH = min(r * 0.68, 16.0 * density);\n" +
            "    float bevelT = clamp(1.0 - (-d) / max(bevelH, 1.0), 0.0, 1.0);\n" +
            "    float curve = circleMap(bevelT);\n" +
            "    float2 refractVec = -n * (curve * 18.0 * density);\n" +
            "\n" +
            "    // 真实物理 RGB 色散 + GPU 原生高斯毛玻璃（仅 3 次纹理采样）\n" +
            "    float2 disp = refractVec * 0.44;\n" +
            "    half rr = safeBackdrop(coord + refractVec - disp).r;\n" +
            "    half gg = safeBackdrop(coord + refractVec).g;\n" +
            "    half bb = safeBackdrop(coord + refractVec + disp).b;\n" +
            "    half3 rgb = half3(rr, gg, bb);\n" +
            "\n" +
            "    // iOS 26 晶莹柔白毛玻璃体（鲜活度微提 + 顶部柔光 + 底部微厚玻璃倒角影）\n" +
            "    half luma = dot(rgb, half3(0.299, 0.587, 0.114));\n" +
            "    rgb = mix(half3(luma), rgb, half(1.22));\n" +
            "    float topGlow = smoothstep(0.55, -0.95, p.y / max(halfS.y, 1.0));\n" +
            "    rgb = mix(rgb, half3(1.0, 0.996, 1.0), half(0.36 + 0.14 * topGlow));\n" +
            "\n" +
            "    // 双角度锐利玻璃高光切边 + 极细外缘玻璃厚度对比\n" +
            "    float rimMask = smoothstep(2.3 * density, 0.0, abs(d + 0.7 * density));\n" +
            "    float mainSpec = pow(clamp(-n.x * 0.58 - n.y * 0.81, 0.0, 1.0), 1.6);\n" +
            "    float subSpec  = pow(clamp( n.x * 0.58 + n.y * 0.81, 0.0, 1.0), 2.2) * 0.65;\n" +
            "    rgb += half3(rimMask * (0.28 + 0.88 * mainSpec + 0.66 * subSpec));\n" +
            "    float innerEdge = smoothstep(2.2 * density, 0.0, abs(d + 2.1 * density)) * (1.0 - mainSpec) * 0.05;\n" +
            "    rgb -= half3(innerEdge * 0.9, innerEdge * 0.85, innerEdge * 0.6);\n" +
            "\n" +
            "    half outA = half(aa);\n" +
            "    return half4(clamp(rgb, half3(0.0), half3(1.0)) * outA, outA);\n" +
            "}\n";

    /**
     * 彩色液态玻璃主按钮 AGSL 着色器（用于「⚡ 立即同步」，v2.13 GPU RenderEffect 1:1 链式毛玻璃）：
     * backdrop 已被 GPU RenderEffect.createBlurEffect 真实高斯模糊且坐标与按钮本地 1:1 对齐，
     * 通过 3 次物理 RGB 曲边色散采样 + 宝石感三段紫粉染色层 + 顶部穹顶反光 + 底部焦散 + 双角度高光，输出严格预乘 Alpha。
     */
    public static final String SHADER_TINTED_BUTTON =
            "uniform shader backdrop;\n" +
            "uniform float2 size;\n" +
            "uniform float press;\n" +
            "uniform float density;\n" +
            "\n" +
            "float sdRoundBox(float2 p, float2 b, float r) {\n" +
            "    float2 q = abs(p) - (b - float2(r));\n" +
            "    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
            "}\n" +
            "\n" +
            "float circleMap(float t) {\n" +
            "    float c = clamp(t, 0.0, 1.0);\n" +
            "    return 1.0 - sqrt(max(0.0, 1.0 - c * c));\n" +
            "}\n" +
            "\n" +
            "half3 safeBackdrop(float2 pos) {\n" +
            "    float2 p = clamp(pos, float2(1.0), max(size - float2(1.0), float2(1.0)));\n" +
            "    half4 s = backdrop.eval(p);\n" +
            "    if (s.a >= half(0.995)) {\n" +
            "        return s.rgb;\n" +
            "    }\n" +
            "    if (s.a <= half(0.004)) {\n" +
            "        return half3(0.965, 0.950, 1.0);\n" +
            "    }\n" +
            "    return clamp(s.rgb / s.a, half3(0.0), half3(1.0));\n" +
            "}\n" +
            "\n" +
            "half4 main(float2 coord) {\n" +
            "    float2 halfS = size * 0.5;\n" +
            "    float r = halfS.y;\n" +
            "    float2 p = coord - halfS;\n" +
            "    float d = sdRoundBox(p, halfS, r);\n" +
            "    if (d > 1.2 * density) {\n" +
            "        return half4(0.0);\n" +
            "    }\n" +
            "    float aa = smoothstep(1.0 * density, -0.6 * density, d);\n" +
            "\n" +
            "    float eps = 0.9;\n" +
            "    float dx = sdRoundBox(p + float2(eps, 0.0), halfS, r) - sdRoundBox(p - float2(eps, 0.0), halfS, r);\n" +
            "    float dy = sdRoundBox(p + float2(0.0, eps), halfS, r) - sdRoundBox(p - float2(0.0, eps), halfS, r);\n" +
            "    float2 n = normalize(float2(dx, dy) + float2(0.0001));\n" +
            "\n" +
            "    float bevelH = min(r * 0.72, 15.5 * density);\n" +
            "    float bevelT = clamp(1.0 - (-d) / max(bevelH, 1.0), 0.0, 1.0);\n" +
            "    float curve = circleMap(bevelT);\n" +
            "    float2 refractVec = -n * (curve * (18.0 + 8.0 * press) * density);\n" +
            "\n" +
            "    // 对 GPU 高斯模糊后的底层背景做真实物理 RGB 曲边色散折射（仅 3 次纹理采样）\n" +
            "    float2 disp = refractVec * (0.52 + 0.18 * press);\n" +
            "    half rr = safeBackdrop(coord + refractVec - disp).r;\n" +
            "    half gg = safeBackdrop(coord + refractVec).g;\n" +
            "    half bb = safeBackdrop(coord + refractVec + disp).b;\n" +
            "    half3 bgRgb = half3(rr, gg, bb);\n" +
            "    half bgLuma = dot(bgRgb, half3(0.299, 0.587, 0.114));\n" +
            "    bgRgb = mix(half3(bgLuma), bgRgb, half(1.30));\n" +
            "\n" +
            "    // 宝石感半透明三段紫粉水晶玻璃渐变（中心饱满高级、边缘微透柔焦折射，按压时更晶莹通透）\n" +
            "    float gx = clamp(coord.x / max(size.x, 1.0), 0.0, 1.0);\n" +
            "    half3 pinkViolet = mix(half3(0.98, 0.49, 0.74), half3(0.67, 0.48, 0.99), half(smoothstep(0.0, 0.56, gx)));\n" +
            "    half3 tint = mix(pinkViolet, half3(0.43, 0.36, 0.98), half(smoothstep(0.44, 1.0, gx)));\n" +
            "    float tintAlpha = mix(0.76, 0.60, press) * (1.0 - curve * 0.22);\n" +
            "    half3 rgb = mix(bgRgb, tint, half(tintAlpha));\n" +
            "\n" +
            "    // 物理级菲涅尔曲边微虹彩（仅随倒角与光线掠射角柔和显现，绝不做生硬霓虹贴边）\n" +
            "    float fresnel = pow(bevelT, 2.5);\n" +
            "    float specAngle = clamp(-n.x * 0.6 + n.y * 0.4 + 0.5, 0.0, 1.0);\n" +
            "    half3 subtleDisp = mix(half3(0.86, 0.96, 1.0), half3(1.0, 0.84, 0.95), half(specAngle));\n" +
            "    rgb = mix(rgb, subtleDisp, half(fresnel * (0.20 + 0.12 * press)));\n" +
            "\n" +
            "    // 顶部水滴穹顶反光 + 底部内部焦散透亮（iOS 26 有色液态玻璃标志性立体厚度）\n" +
            "    float ny = p.y / max(halfS.y, 1.0);\n" +
            "    float topDome = smoothstep(0.18, -0.96, ny) * (1.0 - bevelT * 0.35);\n" +
            "    float botCaustic = smoothstep(0.25, 0.92, ny) * smoothstep(0.0, 0.75, bevelT) * 0.16;\n" +
            "    rgb += half3(topDome * 0.22) + tint * half(botCaustic) + half3(botCaustic * 0.45);\n" +
            "\n" +
            "    // 双角度锐利镜面玻璃切边（左上 -45° 主高光 + 右下 +135° 回光）\n" +
            "    float rimMask = smoothstep(2.2 * density, 0.0, abs(d + 0.75 * density));\n" +
            "    float mainSpec = pow(clamp(-n.x * 0.55 - n.y * 0.84, 0.0, 1.0), 1.6);\n" +
            "    float subSpec  = pow(clamp( n.x * 0.55 + n.y * 0.84, 0.0, 1.0), 2.2) * 0.60;\n" +
            "    rgb += half3(rimMask * (0.22 + 0.82 * mainSpec + 0.56 * subSpec) + press * 0.07);\n" +
            "\n" +
            "    // 极细外轮廓深紫收边，让水晶按钮干净浮在浅色毛玻璃底栏之上\n" +
            "    float outerContrast = smoothstep(1.8 * density, 0.0, abs(d + 0.4 * density)) * (1.0 - mainSpec) * 0.14;\n" +
            "    rgb -= half3(outerContrast * 0.7, outerContrast * 0.9, outerContrast * 0.25);\n" +
            "\n" +
            "    half outA = half(aa);\n" +
            "    return half4(clamp(rgb, half3(0.0), half3(1.0)) * outA, outA);\n" +
            "}\n";
}
