-- 政策多格式摄取：原始文件、解析草稿、原文定位锚点
-- 设计依据见 docs/政策库多格式摄取落地方案.md（v2）
-- 要点：
--   1) 哈希与解析状态只落在 policy_source_file 一处，policy 只留两个指针，避免双写不一致
--   2) 唯一键是 (file_hash, parser_version)，解析器升级后可重解析同一文件
--   3) text_content 与 blocks_json 必须成对保存：确认入库可能跨请求甚至跨重启

ALTER TABLE policy
  ADD COLUMN source_type VARCHAR(16) NOT NULL DEFAULT 'paste' COMMENT 'paste/md/txt/docx/pdf/ocr',
  ADD COLUMN source_file_id BIGINT NULL COMMENT 'policy_source_file.id，粘贴政策为空';

CREATE TABLE policy_source_file (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  policy_id BIGINT NULL COMMENT '确认入库后回填',
  library_id BIGINT NULL COMMENT '草稿期选择的子库',
  file_hash CHAR(64) NOT NULL COMMENT 'SHA-256',
  parser_version VARCHAR(32) NOT NULL COMMENT '解析器版本，参与去重键',
  original_name VARCHAR(255),
  mime_type VARCHAR(64),
  size_bytes BIGINT,
  storage_path VARCHAR(512) NOT NULL COMMENT '相对存储根目录的路径',
  source_type VARCHAR(16) NOT NULL,
  parse_status VARCHAR(20) NOT NULL DEFAULT 'parsing'
    COMMENT 'parsing/ready/needs_review/failed/confirmed',
  page_count INT NULL,
  char_count INT NULL,
  clause_hint_ratio DECIMAL(5,2) NULL COMMENT '条款号命中率，解析质量指标',
  ocr_confidence DECIMAL(5,2) NULL COMMENT 'P1 OCR 用',
  draft_title VARCHAR(255),
  draft_doc_no VARCHAR(64),
  draft_issuer VARCHAR(128),
  draft_effect_date DATE NULL,
  draft_expire_date DATE NULL,
  text_content LONGTEXT NULL COMMENT '归一化或校对后的全文',
  blocks_json LONGTEXT NULL COMMENT '块序列，对位与校对用',
  error_message VARCHAR(512) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_hash_parser (file_hash, parser_version),
  KEY idx_policy (policy_id),
  KEY idx_library (library_id)
) COMMENT '政策原始文件与解析草稿';

ALTER TABLE policy_chunk
  ADD COLUMN page_no INT NULL COMMENT 'PDF 页码，仅 pdf/ocr 有值',
  ADD COLUMN locator VARCHAR(255) NULL COMMENT 'JSON 定位：kind/page/line/charStart/charEnd';

ALTER TABLE clause
  ADD COLUMN page_no INT NULL COMMENT '条款起点所在页，问答与规则溯源用',
  ADD COLUMN locator VARCHAR(255) NULL COMMENT 'JSON 定位：kind/page/line/charStart/charEnd';
