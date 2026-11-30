-- P1：OCR 异步链路状态
-- 设计要点：
--   1) OCR 是分钟级操作，HTTP 请求不能等它；状态与进度落在 policy_source_file，前端轮询
--   2) ocr_state 与 parse_status 分离：parse_status 仍表达"能否确认"，ocr_state 表达"识别到哪一步"
--   3) 进程重启后 queued/running 的草稿由启动补偿重新入队，不依赖内存队列

ALTER TABLE policy_source_file
  ADD COLUMN ocr_state VARCHAR(16) NOT NULL DEFAULT 'none',
  ADD COLUMN ocr_engine VARCHAR(64),
  ADD COLUMN ocr_pages_total INT NOT NULL DEFAULT 0,
  ADD COLUMN ocr_pages_done INT NOT NULL DEFAULT 0,
  ADD COLUMN ocr_message VARCHAR(512),
  ADD COLUMN ocr_started_at TIMESTAMP,
  ADD COLUMN ocr_finished_at TIMESTAMP;

-- 启动补偿与列表查询都要扫这个组合
CREATE INDEX idx_source_file_ocr_state ON policy_source_file (ocr_state, policy_id);
