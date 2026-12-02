-- B 阶段检索层：向量扩展。
-- 必须排在所有引用 vector 类型的迁移之前。
-- 扩展文件缺失时这里会直接失败（could not open extension control file），
-- 这是期望的失败方式：迁移阶段暴露，而不是运行期才暴露。
CREATE EXTENSION IF NOT EXISTS vector;
