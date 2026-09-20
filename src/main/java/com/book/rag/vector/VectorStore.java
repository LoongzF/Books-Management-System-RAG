package com.book.rag.vector;

import com.book.rag.model.RagDocument;

import java.util.List;

/**
 * 向量文档存储的接缝。生产实现为 {@link JdbcVectorStore}（MySQL），
 * 测试替身为 {@code InMemoryVectorStore}。
 */
public interface VectorStore {

    /** 按 {@code docId} 插入或整行覆盖。 */
    void upsert(RagDocument doc);

    /** 删除指定文档；docId 不存在时静默返回（幂等）。 */
    void delete(String docId);

    /** 按主键查一篇；不存在返回 {@code null}。 */
    RagDocument findByDocId(String docId);

    /** 载入全部文档（含向量），用于内存中计算相似度并排序。 */
    List<RagDocument> loadAll();

    /** 当前文档总数。 */
    int count();

    /** 清空整张表，仅用于索引全量重建与测试。 */
    void deleteAll();
}
