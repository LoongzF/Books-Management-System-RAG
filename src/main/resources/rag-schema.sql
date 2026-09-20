-- RAG 模块建表脚本（唯一的 schema 变更）
--
-- 手动执行方式（MySQL 客户端不在 PATH 上，必须写全路径）：
--   "D:/MySQL/MySQL Server 8.0/bin/mysql.exe" -uroot -p123456 \
--       --default-character-set=utf8mb4 library < src/main/resources/rag-schema.sql
--
-- 注意：--default-character-set=utf8mb4 不可省略，否则中文会以 latin1 写入而乱码。
-- 验证：
--   "D:/MySQL/MySQL Server 8.0/bin/mysql.exe" -uroot -p123456 -e "USE library; DESC rag_document;"
--
-- 幂等：重复执行不会报错，也不会清空已有数据。

CREATE TABLE IF NOT EXISTS `rag_document` (
  `doc_id`       VARCHAR(64)  NOT NULL COMMENT 'book:{id} / class:{id}',
  `doc_type`     VARCHAR(16)  NOT NULL COMMENT 'book | class',
  `source_id`    BIGINT       NOT NULL COMMENT '来源表主键',
  `title`        VARCHAR(128) NOT NULL COMMENT '书名/分类名，用于引用展示',
  `content`      TEXT         NOT NULL COMMENT '送 embedding 的语义正文',
  `payload`      MEDIUMTEXT   NOT NULL COMMENT '结构化字段 JSON',
  `embedding`    MEDIUMTEXT   NOT NULL COMMENT '向量 JSON 数组',
  `dim`          INT          NOT NULL COMMENT '向量维度',
  `model`        VARCHAR(32)  NOT NULL COMMENT 'embedding-3',
  `content_hash` CHAR(32)     NOT NULL COMMENT 'MD5(content+payload)',
  `updated_at`   DATETIME     NOT NULL,
  PRIMARY KEY (`doc_id`),
  KEY `idx_type` (`doc_type`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
