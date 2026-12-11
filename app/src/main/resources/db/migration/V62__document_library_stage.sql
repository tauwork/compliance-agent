-- 正式单据和临时单据的单据库分开。资产租赁只属于正式单据，其余库属于临时单据。

ALTER TABLE document_library ADD COLUMN IF NOT EXISTS stage VARCHAR(16) NOT NULL DEFAULT 'process';

UPDATE document_library SET stage = 'formal' WHERE type_code = 'lease';
UPDATE document_library SET stage = 'process' WHERE stage IS NULL OR stage = '' OR type_code IS DISTINCT FROM 'lease';
