package com.lzu.cxhw;

/**
 * 内置密钥占位（开源版本已移除个人 DeepSeek API Key）。
 *
 * <p>如需启用内置 AI 摘要与评分功能，请将自己的 Key 按下方掩码异或后填入 {@code D}，
 * 或在 {@link Summarizer} 中改走自建中转服务。</p>
 */
public final class Secrets {

    /** 填入与 MASK 异或后的密钥字节；留空则不内置 Key。 */
    private static final int[] D = {};

    private static final String MASK = "cxhw#2026$lzu@helper";

    private static String cached;

    private Secrets() {
    }

    /** 还原内置 Key；开源默认未配置时返回空串（调用方按「没有 key」处理）。 */
    public static synchronized String llmKey() {
        if (cached != null) {
            return cached;
        }
        if (D.length == 0) {
            cached = "";
            return cached;
        }
        try {
            StringBuilder sb = new StringBuilder(D.length);
            for (int i = 0; i < D.length; i++) {
                int m = MASK.charAt(i % MASK.length());
                int v = (D[i] ^ m ^ ((i * 37 + 11) & 0xFF)) & 0xFF;
                sb.append((char) v);
            }
            cached = sb.toString();
        } catch (Exception e) {
            Logx.w("secrets: " + e);
            cached = "";
        }
        return cached;
    }
}