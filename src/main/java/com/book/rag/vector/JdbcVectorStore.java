package com.book.rag.vector;

import com.book.rag.model.RagDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Date;
import java.util.List;

/**
 * MySQL 实现的向量存储，表 {@code rag_document}（建表脚本 {@code rag-schema.sql}）。
 *
 * <p>向量以 JSON 数组字符串存于 {@code embedding} 列 —— MySQL 无原生向量类型，
 * 而语料仅数十条，整表载入内存后逐条算余弦足够快；省去了向量索引这一层复杂度（YAGNI）。
 *
 * <p><b>维度一致性（三层防线）</b>：维度错配是本模块最容易出现的静默错误 ——
 * 一旦 doc 的 {@code dim} 与向量实际长度不符，余弦计算要么抛异常要么对齐错位。
 * <ul>
 *   <li>写侧：{@code dim} 必须等于 {@code embedding.length}，否则拒绝写入；</li>
 *   <li>读侧：库中 {@code embedding} 反序列化后的长度必须等于 {@code dim}，
 *       否则抛 {@link IllegalStateException}（捕获手工改库/迁移造成的脏行）；</li>
 *   <li>{@link CosineSimilarity#cosine} 自身还会校验两向量维度相等。</li>
 * </ul>
 * 本类<b>不</b>拿 {@code dim} 去比对 {@code RagProperties.getEmbeddingDim()}：
 * "索引维度与当前配置不符"属于索引重建的判定，由持有配置的 IndexService 负责
 * （见 spec §4.2③「model + dim 落库」），存储层只保证库内数据自洽。
 *
 * <p>所有 SQL 均使用 {@code ?} 占位符。
 */
@Repository
public class JdbcVectorStore implements VectorStore {

    private static final String UPSERT_SQL =
            "INSERT INTO rag_document (doc_id, doc_type, source_id, title, content, payload,"
                    + " embedding, dim, model, content_hash, updated_at)"
                    + " VALUES (?,?,?,?,?,?,?,?,?,?,?)"
                    + " ON DUPLICATE KEY UPDATE"
                    + " doc_type=VALUES(doc_type), source_id=VALUES(source_id), title=VALUES(title),"
                    + " content=VALUES(content), payload=VALUES(payload), embedding=VALUES(embedding),"
                    + " dim=VALUES(dim), model=VALUES(model), content_hash=VALUES(content_hash),"
                    + " updated_at=VALUES(updated_at)";

    private static final String SELECT_BY_ID_SQL = "SELECT * FROM rag_document WHERE doc_id = ?";

    private static final String SELECT_ALL_SQL = "SELECT * FROM rag_document";

    private static final String DELETE_SQL = "DELETE FROM rag_document WHERE doc_id = ?";

    private static final String DELETE_ALL_SQL = "DELETE FROM rag_document";

    private static final String COUNT_SQL = "SELECT COUNT(*) FROM rag_document";

    /** ObjectMapper 配置完成后线程安全，全类共用一个实例即可。 */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private JdbcTemplate jdbcTemplate;

    /** Spring 注入；测试里也可直接 {@code new JdbcVectorStore()} 后手动设置。 */
    @Autowired
    public void setJdbcTemplate(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void upsert(RagDocument doc) {
        validateWritable(doc);

        Timestamp updatedAt = new Timestamp(
                (doc.getUpdatedAt() == null ? new Date() : doc.getUpdatedAt()).getTime());

        jdbcTemplate.update(UPSERT_SQL, new Object[]{
                doc.getDocId(),
                doc.getDocType(),
                Long.valueOf(doc.getSourceId()),
                doc.getTitle(),
                doc.getContent(),
                doc.getPayload(),
                toJson(doc.getEmbedding()),
                Integer.valueOf(doc.getDim()),
                doc.getModel(),
                doc.getContentHash(),
                updatedAt});
    }

    @Override
    public void delete(String docId) {
        jdbcTemplate.update(DELETE_SQL, docId);
    }

    @Override
    public RagDocument findByDocId(String docId) {
        List<RagDocument> found = jdbcTemplate.query(SELECT_BY_ID_SQL, new Object[]{docId}, ROW_MAPPER);
        return found.isEmpty() ? null : found.get(0);
    }

    @Override
    public List<RagDocument> loadAll() {
        return jdbcTemplate.query(SELECT_ALL_SQL, ROW_MAPPER);
    }

    @Override
    public int count() {
        Integer total = jdbcTemplate.queryForObject(COUNT_SQL, Integer.class);
        return total == null ? 0 : total.intValue();
    }

    @Override
    public void deleteAll() {
        jdbcTemplate.update(DELETE_ALL_SQL);
    }

    // ---------------- 内部实现 ----------------

    /**
     * 只校验「错了会静默给出错误检索结果」的字段。
     * 其余 NOT NULL 列（title/content/payload/model/content_hash）由表约束把关，
     * 违反时抛出的是明确的 DataAccessException，比在这里重复一遍更有说服力。
     */
    private static void validateWritable(RagDocument doc) {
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
    }

    private static String toJson(double[] embedding) {
        try {
            return OBJECT_MAPPER.writeValueAsString(embedding);
        } catch (Exception e) {
            // double[] 的序列化不可能失败；真失败说明环境异常，直接暴露
            throw new IllegalStateException("向量序列化失败: " + e.getMessage(), e);
        }
    }

    private static double[] fromJson(String docId, String json) {
        double[] embedding;
        try {
            embedding = OBJECT_MAPPER.readValue(json, double[].class);
        } catch (Exception e) {
            throw new IllegalStateException("docId=" + docId + " 的 embedding 不是合法 JSON 数组: "
                    + e.getMessage(), e);
        }
        if (embedding == null) {
            throw new IllegalStateException("docId=" + docId + " 的 embedding 反序列化结果为 null");
        }
        return embedding;
    }

    private static final RowMapper<RagDocument> ROW_MAPPER = new RowMapper<RagDocument>() {
        @Override
        public RagDocument mapRow(ResultSet rs, int rowNum) throws SQLException {
            RagDocument doc = new RagDocument();
            doc.setDocId(rs.getString("doc_id"));
            doc.setDocType(rs.getString("doc_type"));
            doc.setSourceId(rs.getLong("source_id"));
            doc.setTitle(rs.getString("title"));
            doc.setContent(rs.getString("content"));
            doc.setPayload(rs.getString("payload"));
            doc.setDim(rs.getInt("dim"));
            doc.setModel(rs.getString("model"));
            doc.setContentHash(rs.getString("content_hash"));
            Timestamp updatedAt = rs.getTimestamp("updated_at");
            doc.setUpdatedAt(updatedAt == null ? null : new Date(updatedAt.getTime()));

            double[] embedding = fromJson(doc.getDocId(), rs.getString("embedding"));
            if (embedding.length != doc.getDim()) {
                // 脏行会让余弦计算要么炸、要么错位；此处立刻暴露，且带上 docId 便于定位
                throw new IllegalStateException("docId=" + doc.getDocId() + " 的 dim=" + doc.getDim()
                        + " 与 embedding 长度=" + embedding.length + " 不一致，请重建索引");
            }
            doc.setEmbedding(embedding);
            return doc;
        }
    };
}
