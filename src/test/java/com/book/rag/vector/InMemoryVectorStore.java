package com.book.rag.vector;

import com.book.rag.model.RagDocument;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@link VectorStore} 的内存测试替身，<b>不连数据库</b>。
 *
 * <p>供 Task 4 测试 RagAnswerService 使用：那里关心的是"检索结果怎么组装成上下文"，
 * 不需要真实 MySQL。数据库行为本身由 {@code JdbcVectorStoreTest} 对真实库验证。
 *
 * <p>语义与 {@link JdbcVectorStore} 保持一致：按 docId 主键覆盖、
 * 删除不存在的 id 静默返回、写入时校验 dim 与向量长度相符。
 * 与生产实现的唯一有意差异是<b>不做深拷贝</b> —— 存入后修改原对象会穿透到存储里，
 * 这是替身用来保持廉价的取舍，测试中请勿复用同一对象。
 */
public class InMemoryVectorStore implements VectorStore {

    private final Map<String, RagDocument> docs = new HashMap<String, RagDocument>();

    @Override
    public void upsert(RagDocument doc) {
        if (doc == null) {
            throw new IllegalArgumentException("doc 不能为 null");
        }
        if (doc.getDocId() == null || doc.getDocId().trim().isEmpty()) {
            throw new IllegalArgumentException("docId 不能为空");
        }
        double[] embedding = doc.getEmbedding();
        if (embedding == null) {
            throw new IllegalArgumentException("embedding 不能为 null，docId=" + doc.getDocId());
        }
        if (embedding.length == 0) {
            throw new IllegalArgumentException("embedding 不能为空数组，docId=" + doc.getDocId());
        }
        if (doc.getDim() != embedding.length) {
            throw new IllegalArgumentException("dim(" + doc.getDim() + ") 与向量长度("
                    + embedding.length + ") 不一致，docId=" + doc.getDocId());
        }
        docs.put(doc.getDocId(), doc);
    }

    @Override
    public void delete(String docId) {
        docs.remove(docId);
    }

    @Override
    public RagDocument findByDocId(String docId) {
        return docs.get(docId);
    }

    @Override
    public List<RagDocument> loadAll() {
        return new ArrayList<RagDocument>(docs.values());
    }

    @Override
    public int count() {
        return docs.size();
    }

    @Override
    public void deleteAll() {
        docs.clear();
    }
}
