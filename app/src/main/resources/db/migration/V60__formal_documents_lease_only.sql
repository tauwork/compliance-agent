-- 专项单据只保留资产租赁。原先挂在资产处置、对外担保、未归集上的正式单据改回通用单据。

UPDATE biz_document d
SET stage = 'process'
WHERE d.stage = 'formal'
  AND NOT EXISTS (
    SELECT 1 FROM document_library l
    WHERE l.id = d.library_id AND l.type_code = 'lease'
  );
