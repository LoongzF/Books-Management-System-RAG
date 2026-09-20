package com.book.rag.vector;

/** 纯函数式的余弦相似度计算。无状态，全部为静态方法。 */
public final class CosineSimilarity {

    private CosineSimilarity() {
    }

    /**
     * 计算两个向量的余弦相似度，取值范围 {@code [-1, 1]}。
     *
     * <p>任一向量为零向量时返回 {@code 0.0} 而非 {@code NaN} —— 零向量没有方向，
     * 与任何向量都不相似。这正好与 {@code LlmClient.embed} 契约中空白文本对应零向量
     * 的约定衔接：空白文档永远不会被检索命中。
     *
     * @throws IllegalArgumentException 两向量维度不一致（说明索引与查询用了不同的模型/维度）
     */
    public static double cosine(double[] a, double[] b) {
        if (a.length != b.length) {
            throw new IllegalArgumentException(
                    "向量维度不一致: " + a.length + " vs " + b.length);
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;     // 零向量无方向，返回 0 而非 NaN
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
