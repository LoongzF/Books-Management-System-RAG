package com.book.rag.vector;

import org.testng.Assert;
import org.testng.annotations.Test;

public class CosineSimilarityTest {

    @Test
    public void 相同向量相似度为1() {
        double[] a = {1.0, 2.0, 3.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, a), 1.0, 1e-9);
    }

    @Test
    public void 正交向量相似度为0() {
        double[] a = {1.0, 0.0};
        double[] b = {0.0, 1.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), 0.0, 1e-9);
    }

    @Test
    public void 相反向量相似度为负1() {
        double[] a = {1.0, 2.0};
        double[] b = {-1.0, -2.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), -1.0, 1e-9);
    }

    @Test
    public void 零向量返回0而不是NaN() {
        double[] a = {0.0, 0.0};
        double[] b = {1.0, 2.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, b), 0.0, 1e-9);
    }

    @Test
    public void 都是零向量也返回0() {
        double[] a = {0.0, 0.0};
        Assert.assertEquals(CosineSimilarity.cosine(a, a), 0.0, 1e-9);
    }

    @Test
    public void 维度不等时抛异常() {
        try {
            CosineSimilarity.cosine(new double[]{1.0}, new double[]{1.0, 2.0});
            Assert.fail("应当抛出 IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // 符合预期
        }
    }
}
