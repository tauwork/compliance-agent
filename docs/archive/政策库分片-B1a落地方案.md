# 政策库分片 B1a 落地方案：统一结构层，双写 clause / chunk

> 版本：v1.0 ｜ 日期：2026-11-26 ｜ 范围：`policy-module` 分片与条款切分链路
> 目标读者：实施者、评审者、测试执行人
> 前置文档：`docs/政策库分片-疼痛用例包与验收基线.md`（v1.1）
> 一句话：**一篇文档只切一次，`clause` 与 `policy_chunk` 由同一个结构层派生；问答链路本阶段不动。**

---

## 0. 结论与边界

### 0.1 B1a 做什么

```
解析文本 / blocks_json
        │
        ▼
PolicyStructureService（纯解析，不写库）
        │
        ├── List<ClauseUnit>  ──写──→ clause（引用单位）
        └── List<ChunkUnit>   ──写──→ policy_chunk（检索单位）
                                      └─ clause_id 指回 clause
```

- `clause` 仍是引用真相：规则、义务、预审、审计、评测都继续用它。
- `policy_chunk` 是检索投影：每片通过 `clause_id` 归属一个条款。
- `ChatService` **本阶段不改**，仍然读 `clause`。这样“切分变了”和“检索变了”不会混在一起，基线可归因。
- 重建改为 upsert + 软失效，不再 delete-all；分片 ID 稳定，历史引用不断链。

### 0.2 B1a 不做什么

| 不做 | 放到哪 |
|---|---|
| 把 `clause` 变成视图 | B2 / P1 |
| 删除 `clause` 表 | P2，且大概率没必要 |
| 问答改读 `chunk` | **B1b**，单独一批 |
| embedding / BM25 / rerank | 检索改造，单独一批 |
| 多版本 / 废止链 / supersedes | P2 |
| OCR / 版面 / 表格单元格还原 | 独立课题；B1a 只做到“表格不混进条款正文” |
| 完整人工修订版本层 | P1；B1a 只做“人工修订不被静默覆盖” |

### 0.3 验收口径

B1a 以 **L1 分片层 + L2 条款层** 通过为准：

- L1/L2 用例通过；
- `clause` 与 `chunk` 数量、归属、边界一致；
- 重建幂等（跑两次 ID 与数量不变）；
- 检索基线 `recall_any` / `top1_accuracy` 不低于改造前。

**CHUNK-07（改/禁用分片影响问答）在 B1a 仍会 FAIL，这是预期**。它要等 B1b 把 `ChatService` 切到 chunk 才会 PASS。不要在 B1a 验收里把它算作回归。

---

## 1. 当前代码事实（实施前核对）

| 位置 | 事实 |
|---|---|
| `PolicyDocService.rebuild()` | 先 `delete` 所有 chunk，再按 `sourceText` 调 `split()`；只写 `policy_chunk`，不写 `clause` |
| `PolicyDocService.split()` | 只认 `第[一二三四五六七八九十百零]+条`；匹配失败按空行切段；章节标题会粘在上一条末尾 |
| `PolicyDocService.limitPiece()` | 按 6000 字上限切子片，切点优先句号/分号/换行；不继承条号/父块 |
| `DecomposeService.structuring()` | 用 `CLAUSE_P = 第[...]+条` **再次切分** `sourceText`，与 `PolicyDocService` 两套边界 |
| `PolicyIngestService.confirm()` | 只调 `policyService.rebuildChunks()`；不生成 `clause`，所以不点“发起拆解”问答永远空 |
| `PolicyService.create()` | 插入后调 `docService.rebuild()`；同样只生成 chunk |
| `ChatService.recall()` | 只查 `clause.content` + `policy_qa`，不读 `policy_chunk` |
| `PolicyDocService.generateQas()` | 按 chunk 生成问答；`rebuild` 会把 `policy_qa.chunk_id` 置空 |
| `policy_source_file.blocks_json` | 文件摄取时保存了 `List<DocBlock>`，含 `page/line/charStart/charEnd`；粘贴政策没有来源文件 |
| `PolicyDocService` 无单测目录 | `policy-module/pom.xml` 目前没有 `spring-boot-starter-test`，需要补 test 依赖 |

结论：**问题不是两张表，而是两个切分器。** B1a 只解决“一个切分器”。

---

## 2. 数据模型（Flyway V14）

新增文件：`app/src/main/resources/db/migration/V14__policy_structure.sql`

```sql
-- 条款：补稳定业务键、标题、章节路径、内容哈希、失效状态
ALTER TABLE clause
  ADD COLUMN clause_key VARCHAR(160) NULL COMMENT 'policyId:normalizedClauseNo:occurrence',
  ADD COLUMN title VARCHAR(255) NULL COMMENT '条标题，如“豁免情形”',
  ADD COLUMN path VARCHAR(512) NULL COMMENT '第一章 总则 > 第一节 一般规定',
  ADD COLUMN content_hash CHAR(64) NULL,
  ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'active' COMMENT 'active/obsolete',
  ADD UNIQUE KEY uk_policy_clause_key (policy_id, clause_key),
  ADD KEY idx_policy_status (policy_id, status);

-- 分片：补归属条款、块类型、子片序号、人工修订标记
ALTER TABLE policy_chunk
  ADD COLUMN chunk_key VARCHAR(160) NULL COMMENT 'clauseKey:partN 或 unitType:order',
  ADD COLUMN clause_id BIGINT NULL COMMENT '所属条款；非条款块为空',
  ADD COLUMN unit_type VARCHAR(16) NOT NULL DEFAULT 'clause'
    COMMENT 'clause/chapter/section/table/preamble/paragraph',
  ADD COLUMN part_no INT NOT NULL DEFAULT 1 COMMENT '长条款子片序号，从 1 开始',
  ADD COLUMN path VARCHAR(512) NULL,
  ADD COLUMN revised_by VARCHAR(16) NOT NULL DEFAULT 'ai' COMMENT 'ai/human',
  ADD COLUMN content_hash CHAR(64) NULL,
  ADD UNIQUE KEY uk_policy_chunk_key (policy_id, chunk_key),
  ADD KEY idx_clause (clause_id),
  ADD KEY idx_policy_unit (policy_id, unit_type);
```

设计说明：

1. **`clause_key` 是稳定业务键**，不是主键。格式：`policyId:normalizedClauseNo:occurrence`，例如 `1:第五条:1`、`5:第五条:2`。
   - `normalizedClauseNo` 去掉空白、全角空格，保留中文/阿拉伯数字原样；
   - `occurrence` 解决同一政策内重复“第五条”（现有 P5 已知有两条“第五条”）。
2. **`chunk_key` 是分片稳定键**：
   - 条款片：`clauseKey:p1`、`clauseKey:p2`；
   - 非条款块：`chapter:3`、`table:7`、`preamble:1`。
3. **`clause.status`**：`active/obsolete`。新结构里消失的条款标 `obsolete`，不物理删除，避免 `rule.clause_id`、`obligation.clause_id`、历史审计引用断裂。
4. **`policy_chunk.enabled`** 继续承担“是否参与生成问答/后续检索”；新结构里消失的分片置 `enabled=0`，不物理删除。
5. **不建数据库外键**：现有 schema 大量逻辑关联但无 FK，保持一致；用索引 + 一致性检查保证。
6. 所有新列先允许 NULL，回填完成后再按需收紧（本方案不强制 NOT NULL，避免历史数据阻塞迁移）。

---

## 3. 结构解析器设计

### 3.1 新增类

包：`policy-module/src/main/java/com/pcmvp/policy/structure/`

```java
public record ClauseUnit(
    String clauseKey,
    String clauseNo,
    String title,
    String content,
    String path,
    int order,
    int charStart,
    int charEnd,
    Integer page,
    Integer line,
    String locator,
    String contentHash
) {}

public record ChunkUnit(
    String chunkKey,
    String clauseKey,
    String clauseNo,
    String unitType,      // clause/chapter/section/table/preamble/paragraph
    int partNo,
    String heading,
    String content,
    int charCount,
    String path,
    int charStart,
    int charEnd,
    Integer page,
    Integer line,
    String locator,
    String contentHash,
    boolean citable
) {}

public record StructuredDocument(
    String structureMode,   // ARTICLE / ITEM / PARAGRAPH / FALLBACK
    List<ClauseUnit> clauses,
    List<ChunkUnit> chunks,
    List<String> warnings
) {}
```

```java
@Service
public class PolicyStructureService {

    /** 纯解析，不写库；dry-run 与正式重建共用 */
    public StructuredDocument build(Long policyId);

    /**
     * 摄取预览用：还没有 policy 时，用文件草稿的 text + blocks 直接构建结构。
     * tempPolicyId 只用于生成 clauseKey/chunkKey，不落库。
     */
    public StructuredDocument buildPreview(String text, List<DocBlock> blocks, Long tempPolicyId);

    /** 事务内 upsert；返回统计与冲突，供接口/日志使用 */
    @Transactional
    public PersistResult persist(Long policyId, StructuredDocument doc, boolean dryRun);
}

public record PersistResult(
    int clausesInserted,
    int clausesUpdated,
    int clausesObsolete,
    int chunksInserted,
    int chunksUpdated,
    int chunksDisabled,
    int protectedChunks,
    int aiQasDeleted,
    List<String> warnings
) {
    public static PersistResult dryRun(StructuredDocument doc) {
        return new PersistResult(0, 0, 0, 0, 0, 0, 0, 0,
                List.of("dry-run: clauses=" + doc.clauses().size()
                        + ", chunks=" + doc.chunks().size()
                        + ", mode=" + doc.structureMode()));
    }
}
```

`PolicyStructureService` 依赖：

- `PolicyMapper`
- `PolicySourceFileMapper`
- `BlockCodec`
- `AnchorService`
- `ClauseMapper`
- `PolicyChunkMapper`
- `PolicyQaMapper`
- `IngestProperties`（取 `maxChunkChars`）

### 3.2 输入：blocks 还是纯文本

```java
Policy p = policyMapper.selectById(policyId);
PolicySourceFile file = p.getSourceFileId() == null ? null : fileMapper.selectById(p.getSourceFileId());

List<DocBlock> blocks;
String text = p.getSourceText();
if (file != null
        && text != null
        && text.equals(file.getTextContent())
        && file.getBlocksJson() != null) {
    blocks = codec.decode(file.getBlocksJson());
} else {
    // 粘贴政策，或人工改过正文导致 blocks 偏移失效：按行重建
    blocks = PlainTextBlockBuilder.build(text);
}
```

`PlainTextBlockBuilder` 规则：

- 按 `\n` 切行，每行一个 `DocBlock(kind=line, line=n, charStart, charEnd)`；
- 空行保留为 `kind=line, text=""`，用它在 `split` 回退时保留段落边界；
- 控制字符清理复用 `BlockCollector.clean()`；
- 不改变 `sourceText`，保证 `clause.content` 是原文连续子串。

### 3.3 预处理

按顺序执行：

1. **合并断行条号**：块结尾匹配 `第[\d一二三四五六七八九十百零〇]+$`，下一块开头匹配 `^条`，合并两块并重算偏移。
2. **识别目录行**：满足任一条件标记 `toc`，不参与条款扫描：
   - 行内出现 `……` / `...` / `···` 且行尾是页码；
   - 行形如 `第X章 ... 12` 且中间有 3 个以上点号/空格。
3. **清理不可见字符**：`\u0000`、`\uFEFF`、`\u000B`、`\u000C`（复用 `BlockCollector.clean`）。
4. **附件/附录**：`^附件\s*\d*`、`^附录\s*[A-Z一二三四五六七八九十]?` 作为 heading，后续条款 `path` 带附件前缀，避免与正文条号冲突。

### 3.4 编号体系识别

先扫描全部行，统计：

| 体系 | 正则 | 计数 |
|---|---|---|
| 章 | `^第\s*[一二三四五六七八九十百零〇\d]+\s*[章编]` | `chapterHits` |
| 节 | `^第\s*[一二三四五六七八九十百零〇\d]+\s*节` | `sectionHits` |
| 条 | `^第\s*[一二三四五六七八九十百零〇\d]+\s*条(?:\s*之\s*[一二三四五六七八九十]+)?` | `articleHits` |
| 项 | `^[一二三四五六七八九十]+、` 或 `^[（(][一二三四五六七八九十]+[）)]` | `itemHits` |
| 数字项 | `^\d+(?:\.\d+)*[、.．]` | `numberItemHits` |

判定：

```text
if articleHits >= 2          → ARTICLE
else if itemHits >= 2        → ITEM
else if numberItemHits >= 2  → ITEM
else if articleHits == 1     → ARTICLE
else                         → PARAGRAPH
```

- `ARTICLE`：只把“第X条”作为 clause；`一、（一）` 作为条款内部结构，拼进 content，不单独成 clause。
- `ITEM`：把顶层 `一、` 或 `（一）` 作为 clause；`clauseNo` 保留“一、”“（一）”。
- `PARAGRAPH`：按空行/段落切 chunk，`unit_type=paragraph`，`clause_id=null`；`decompose` 仍返回 `skipped`。
- 任何体系都不要静默返回 0 条：`StructuredDocument.warnings` 记录 `structureMode=PARAGRAPH, no clause recognized`。

### 3.5 扫描算法

伪代码：

```java
List<LineSlice> lines = flatten(blocks);   // 表格不展开，单独作为 TableSlice
Deque<Heading> headingStack = new ArrayDeque<>();
ClauseBuilder current = null;
List<StructureNode> nodes = new ArrayList<>();
int order = 1;

for (LineSlice line : lines) {
    if (line.isBlank()) { appendBlank(current); continue; }
    if (line.isToc()) continue;

    if (isChapter(line) || isSection(line) || isAppendix(line)) {
        closeClause(current, nodes);
        Heading h = new Heading(line.type, line.text, line.page, line.line, line.charStart);
        headingStack = updateStack(headingStack, h);   // 章清空节，节压栈
        nodes.add(h);
        continue;
    }

    if (mode == ARTICLE && isArticle(line)) {
        closeClause(current, nodes);
        current = startClause(line, pathOf(headingStack));
        continue;
    }

    if (mode == ITEM && isItem(line)) {
        closeClause(current, nodes);
        current = startClause(line, pathOf(headingStack));
        continue;
    }

    if (isTable(line)) {
        // 表格不关闭当前条款：作为条款的子块；无当前条款则独立
        nodes.add(tableNode(line, current, pathOf(headingStack)));
        continue;
    }

    appendTo(current, line);
}

closeClause(current, nodes);
```

关键规则：

1. **章节标题必须先关闭当前条款**，再作为独立节点。这样“第二章 决策”不会粘在上一条正文末尾。
2. **条款正文不包含条号本身**，从条号之后开始，保留“（标题）…”原文。这与现有 `DecomposeService.structuring()` 的 `clause.content` 口径一致，避免问答引用出现“第八条第八条”。
3. **表格不关闭当前条款**：
   - 当前有 clause → table 节点的 `clauseKey` 指向当前条款；
   - 当前无 clause → `clauseKey=null`，`unit_type=table`，独立可检索。
4. **前言**：第一条之前的非章节文本作为 `preamble` 节点，`unit_type=preamble`，不参与条款引用。
5. **附件**：进入附件后，`path` 增加“附件1”前缀；附件内条款的 `clauseKey` 继续使用 occurrence 计数，避免重复。

### 3.6 条款边界与内容

对每个 `第X条`：

- `clauseNo`：原文条号，如“第八条”“第 8 条”“第8条”（保留原写法，用于引用展示）。
- `normalizedNo`：去掉空白后的条号，用于 `clause_key`。
- `title`：条号后紧跟的 `（...）` / `(...)` 内容；没有则取正文首句前 30 字（仅展示，不修改 content）。
- `content`：从条号匹配结束位置开始，到下一个“条/章/节/附件”开始位置之前；去掉尾部空白，保留内部换行/空格。
- `charStart/charEnd`：按原文偏移；`content` 必须是 `sourceText.substring(charStart, charEnd)`。
- `path`：`headingStack` 拼接，如 `第一章 总则 > 第一节 一般规定`；无章节则为空。
- `locator`：取 content 起始行所属 block 的 `page/line`，用 `DocLocator` 序列化：
  - PDF/OCR：`kind=page, page=n, line=line, charStart, charEnd`；
  - docx：`kind=paragraph, line=段落号`；
  - md/txt/paste：`kind=line, line=行号`。
- 如果 content 为空（只有条号）：
  - 仍然生成 clause，`content=""`；
  - 生成 warning `empty clause: <clauseNo>`；
  - 不生成 clause chunk（避免空片），但保留 clause 供人工补录。

### 3.7 长条款切分

复用现有 `PolicyDocService.limitPiece()` 的切点逻辑，但需要带偏移：

```java
List<Slice> parts = splitWithOffsets(clause.content, props.getMaxChunkChars());
```

- 切点优先 `。`、`；`、`\n`，其次硬切；
- 每个 part 的 `charStart = clause.charStart + part.offset`；
- `partNo` 从 1 开始；
- `chunkKey = clauseKey + ":p" + partNo`；
- `heading`：
  - part 1：`clauseNo + (title == null ? "" : "（" + title + "）")`；
  - part > 1：`clauseNo + "（续" + (partNo - 1) + "）"`；
- 每片 `clause_id` 相同，`unit_type=clause`，`citable=true`；
- 引用始终指向 clause，不指向 part；B1b 检索命中 part 后，join clause 出引用。

### 3.8 非条款块

| 块 | unit_type | clause_id | enabled | 说明 |
|---|---|---|---|---|
| 章/节/附件标题 | `chapter`/`section` | null | `0` | 只做路径与上下文，不单独检索/生成 QA |
| 前言 | `preamble` | null | `1` | 可检索，引用回落到政策+页码 |
| 表格 | `table` | 当前 clause 或 null | `1` | 正文保留 `a | b | c`，B1a 不还原单元格；后续 P1 做结构化 |
| 无条款段落 | `paragraph` | null | `1` | 可检索；`decompose` 不会把它当条款 |

---

## 4. 写入策略：upsert + 软失效 + 人工保护

### 4.1 事务边界

`PolicyDocService.rebuild(policyId)` 整体一个事务：

```java
@Transactional
public List<PolicyChunk> rebuild(Long policyId) {
    Policy policy = requirePolicy(policyId);
    StructuredDocument doc = structureService.build(policyId);
    PersistResult r = structureService.persist(policyId, doc, false);
    log.info("structure rebuilt policyId={} mode={} clauses={} chunks={} inserted={}/{} updated={}/{} obsolete={} disabled={} protected={}",
            policyId, doc.structureMode(), doc.clauses().size(), doc.chunks().size(),
            r.clausesInserted(), r.chunksInserted(), r.clausesUpdated(), r.chunksUpdated(),
            r.clausesObsolete(), r.chunksDisabled(), r.protectedChunks());
    return listChunks(policyId);
}
```

`dryRun=true` 时只 build，不写库；`persist` 直接返回统计。

### 4.2 clause upsert

```text
existing = clauseMapper.selectList(policy_id=policyId)  // 含 obsolete
byKey = existing.groupBy(clauseKey 或 legacy 匹配键)

for each ClauseUnit u:
    Clause c = byKey.get(u.clauseKey())
    if c == null:
        insert(c: clauseKey=u.clauseKey, clauseNo=u.clauseNo, title=u.title,
                 content=u.content, path=u.path, pageNo=u.page, locator=u.locator,
                 contentHash=u.contentHash, status='active', revisedBy='ai')
        clausesInserted++
    else:
        // 不覆盖人工修订内容
        if "human".equals(c.revisedBy):
            protected++ ; warning("clause human revised, keep content: " + c.clauseNo)
        else:
            update content/title/path/page/locator/contentHash/status='active'
        clausesUpdated++

for each existing c not in new keys:
    update status='obsolete'   // 不删除
    clausesObsolete++
```

### 4.3 chunk upsert

```text
existing = chunkMapper.selectList(policy_id=policyId)
byKey = existing.groupBy(chunkKey)

for each ChunkUnit u:
    PolicyChunk k = byKey.get(u.chunkKey())
    if k == null:
        insert(k: chunkKey, policyId, clauseId=resolve(u.clauseKey), unitType,
                 partNo, heading, content, charCount, path, pageNo, locator,
                 contentHash, revisedBy='ai', enabled=true)
        chunksInserted++
    else:
        if "human".equals(k.revisedBy) && !k.content.equals(u.content):
            protected++ ; warning("chunk human revised, keep content: " + k.heading)
            // 只更新归属/页码/哈希元数据，不覆盖 content
        else:
            update content/heading/partNo/path/page/locator/clauseId/contentHash; enabled=true
        chunksUpdated++

for each existing k not in new keys:
    update enabled=0, revisedBy=coalesce(revisedBy,'ai')   // 软失效，不删除
    chunksDisabled++
```

### 4.4 人工修订保护

`PolicyDocService.saveChunk()` 改动：

```java
chunk.setRevisedBy("human");
if (content != null && chunk.getClauseId() != null && chunk.getPartNo() == 1) {
    // 条款级分片被人工修改：同步 clause，保证“检索内容”和“引用内容”一致
    Clause c = clauseMapper.selectById(chunk.getClauseId());
    if (c != null) {
        c.setContent(content);
        c.setRevisedBy("human");
        c.setContentHash(sha256(content));
        clauseMapper.updateById(c);
    }
}
```

- 如果人工改的是 `partNo>1` 的长条款子片：只改 chunk，clause 内容不变；日志 warning，B1b 检索命中该片时仍引用父条款，可能内容不完全一致——这是 P1 版本层要解决的问题，B1a 先明确记录。
- `rebuild` 遇到 `revisedBy=human` 的 chunk/clause：默认保留内容，只更新元数据；返回 `protectedChunks`，前端提示“有 N 处人工修订被保留”。

### 4.5 QA 处理

`rebuild` 不再简单把 `policy_qa.chunk_id` 全置空，改为：

1. 对 `source='ai'` 的 QA：
   - 如果其 `chunk_id` 对应的 chunk 内容哈希变化、或 chunk 被 `enabled=0`，删除该 QA；
   - 如果内容未变，保留；
2. 对 `source='human'` 的 QA：保留；如果 chunk 被软失效，`chunk_id` 置空但保留问答正文；
3. 统计 `aiQasDeleted`，日志记录。

这样避免“改完原文后旧 QA 仍被召回”的僵尸知识。

### 4.6 删除与禁用

- `deleteChunk` 改为软删除：`enabled=0, revisedBy=human`，不物理删除；保留 QA/审计引用。
- `generateQas` 只处理 `enabled=1` 且 `clauseId != null` 或 `unitType='table'` 的分片，跳过 chapter/section/preamble/paragraph。
- `chunks()` 查询默认返回 `enabled=1` 的分片；详情页不展示已禁用分片；如需审计，另开接口。

---

## 5. 代码改造清单

### 5.1 新增文件

| 文件 | 内容 |
|---|---|
| `policy-module/.../structure/PolicyStructureService.java` | build + persist |
| `policy-module/.../structure/model/ClauseUnit.java` | record |
| `policy-module/.../structure/model/ChunkUnit.java` | record |
| `policy-module/.../structure/model/StructuredDocument.java` | record |
| `policy-module/.../structure/model/PersistResult.java` | record |
| `policy-module/.../structure/PlainTextBlockBuilder.java` | 粘贴文本 → `List<DocBlock>` |
| `policy-module/.../structure/StructurePatterns.java` | 章/节/条/项/目录/附件的正则常量与判定方法 |
| `app/src/main/resources/db/migration/V14__policy_structure.sql` | 表结构 |
| `policy-module/src/test/java/.../PolicyStructureServiceTest.java` | 纯解析单测 |

### 5.2 修改文件

| 文件 | 改法 |
|---|---|
| `Clause.java` | 增加 `clauseKey/title/path/contentHash/status` 字段 |
| `PolicyChunk.java` | 增加 `chunkKey/clauseId/unitType/partNo/path/revisedBy/contentHash` 字段 |
| `PolicyDocService.rebuild()` | 改为调用 `structureService.build` + `persist`；保留旧实现为 `rebuildLegacy()`，由开关控制 |
| `PolicyDocService.split()` | 标记 `@Deprecated`，只给 `rebuildLegacy` 使用；摄取预览与正式重建都改用结构层 |
| `PolicyIngestService.preview()` | 改用 `structureService.buildPreview(text, blocks, fileId)`；返回 `previewTotal`，正文仍只展示前 8 片。**这是“预览=入库”的关键，不能漏** |
| `PolicyDocService.saveChunk()` | 设置 `revisedBy=human`；条款级分片同步 clause |
| `PolicyDocService.deleteChunk()` | 改为软删除 |
| `PolicyDocService.generateQas()` | 过滤 `enabled=1` 且 `clauseId!=null` / `unitType=table` |
| `DecomposeService.structuring()` | 改为 `clauseMapper.selectList(policyId, status='active')`；无 clause 时调一次 `policyDocService.rebuild(policyId)` 后重查；删除 `CLAUSE_P` |
| `DecomposeService.clearDecomposeProducts()` | 不再删除 clause；按本政策 clauseIds 查 obligationIds，再按 obligationIds 删 control_point；修掉 `controlPointMapper.delete(null)` 的全局删除 |
| `DecomposeService.findByNo()` | 保留兼容；重复条号时按出现顺序/`clause_key` 匹配，至少打 warning |
| `ChatService.recall()` | B1a 只加 `status='active'` 过滤；不改 chunk 查询 |
| `PolicyService.detail()` | clauses 只查 `status='active'`；规则/义务查询不变 |
| `PolicyService.rulesOf()` | clauseIds 只取 active |
| `PolicyController` | 新增 `GET /{id}/structure/preview`、`POST /{id}/structure/rebuild`、`POST /structure/backfill` |
| `PolicyDoc.vue` | 分片头显示 `第X条 · 第n部分`；禁用分片不显示；人工修订标签 |
| `policy-module/pom.xml` | 增加 `spring-boot-starter-test`（test scope） |

### 5.3 关键类签名

`PolicyStructureService`：

```java
@Service
public class PolicyStructureService {

    public StructuredDocument build(Long policyId) {
        Policy p = requirePolicy(policyId);
        List<DocBlock> blocks = loadBlocks(p);
        ScanResult scan = new StructureScanner(blocks, props.getMaxChunkChars()).scan();
        return new StructuredDocument(scan.mode(), scan.clauses(), scan.chunks(), scan.warnings());
    }

    public StructuredDocument buildPreview(String text, List<DocBlock> blocks, Long tempPolicyId) {
        // 与 build 共用 StructureScanner；tempPolicyId 只用于生成 key，不落库
        ScanResult scan = new StructureScanner(blocks, props.getMaxChunkChars(), tempPolicyId).scan();
        return new StructuredDocument(scan.mode(), scan.clauses(), scan.chunks(), scan.warnings());
    }

    @Transactional
    public PersistResult persist(Long policyId, StructuredDocument doc, boolean dryRun) {
        if (dryRun) return PersistResult.dryRun(doc);
        // 1. clause upsert
        // 2. chunk upsert
        // 3. obsolete / disable
        // 4. QA cleanup
        // 5. 一致性断言
    }
}
```

`StructureScanner`（内部类或独立类）：

```java
final class StructureScanner {
    private final List<DocBlock> blocks;
    private final int maxChunkChars;
    private final List<String> warnings = new ArrayList<>();

    ScanResult scan() {
        List<LineSlice> lines = flatten(blocks);
        String mode = detectMode(lines);
        List<StructureNode> nodes = scanNodes(lines, mode);
        List<ClauseUnit> clauses = toClauses(nodes);
        List<ChunkUnit> chunks = toChunks(nodes, clauses, maxChunkChars);
        return new ScanResult(mode, clauses, chunks, warnings);
    }
}
```

`PolicyController` 新接口：

```java
@GetMapping("/{id}/structure/preview")
public Map<String,Object> structurePreview(@PathVariable Long id) {
    StructuredDocument doc = structureService.build(id);
    return Map.of(
        "mode", doc.structureMode(),
        "clauses", doc.clauses(),
        "chunks", doc.chunks(),
        "warnings", doc.warnings()
    );
}

@PostMapping("/{id}/structure/rebuild")
public PersistResult structureRebuild(@PathVariable Long id,
                                      @RequestParam(defaultValue = "false") boolean dryRun) {
    StructuredDocument doc = structureService.build(id);
    return structureService.persist(id, doc, dryRun);
}

@PostMapping("/structure/backfill")
public List<Map<String,Object>> backfill(@RequestParam(defaultValue = "true") boolean dryRun,
                                         @RequestParam(required = false) List<Long> policyIds) {
    // 遍历政策，逐条 build/persist；返回每条统计
}
```

> `backfill` 仅内网使用；如果后续接入鉴权，限定管理员。当前项目 `PolicyController` 无鉴权，至少不要暴露到公网。

### 5.4 摄取预览必须与正式重建同源

这是 CHUNK-03 的关键，不能漏：

- `PolicyIngestService.preview()` 现在调 `PolicyDocService.split()`；
- B1a 的 `rebuild` 走 `PolicyStructureService`；
- 如果预览不切，用户会看到“预览 X 片、入库 Y 片”，疼痛用例重新出现。

改法：

```java
record PreviewResult(
    List<Map<String, Object>> items,
    int total,
    String structureMode,
    List<String> warnings
) {}

private PreviewResult preview(PolicySourceFile row) {
    String text = row.getTextContent();
    if (text == null || text.isBlank()) {
        return new PreviewResult(List.of(), 0, "EMPTY", List.of());
    }

    List<DocBlock> blocks = codec.decode(row.getBlocksJson());
    StructuredDocument doc = structureService.buildPreview(text, blocks, row.getId());

    List<Map<String, Object>> out = new ArrayList<>();
    int limit = Math.min(8, doc.chunks().size());
    for (int i = 0; i < limit; i++) {
        ChunkUnit u = doc.chunks().get(i);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("seq", i + 1);
        item.put("heading", u.heading());
        item.put("page", u.page() == null ? "" : u.page());
        item.put("chars", u.charCount());
        item.put("unitType", u.unitType());
        out.add(item);
    }
    return new PreviewResult(out, doc.chunks().size(), doc.structureMode(), doc.warnings());
}
```

`view()` 里：

```java
PreviewResult preview = preview(row);
m.put("preview", preview.items());
m.put("previewTotal", preview.total());   // 关键：总数带出去
m.put("structureMode", preview.structureMode());
m.put("previewWarnings", preview.warnings());
```

接口返回增加：

```json
{
  "preview": [ ... ],
  "previewTotal": 37,
  "structureMode": "ARTICLE",
  "previewWarnings": []
}
```

前端 `Policies.vue` 在预览区显示“共 37 片，展示前 8 片”。这样：

- 预览与入库共用同一个 `StructureScanner`；
- 预览不再受 `split()` 影响；
- `previewTotal` 让“预览-入库一致率”可测。

---

## 6. 迁移与回填

### 6.1 上线顺序

1. 执行 V14（只加列，不删不改，旧代码可继续运行）。
2. 部署含 `PolicyStructureService` 的应用，`app.structure.v2.enabled=false`。
3. 调 `GET /api/policies/{id}/structure/preview` 对 1~2 份政策做 dry-run，核对：
   - clause 数、条号、path、页码；
   - chunk 数、partNo、clauseKey；
   - 与现有 `clause`/`policy_chunk` 的差异。
4. 在隔离库（`pcm_baseline` 或新建 schema）执行全量 backfill `dryRun=true`，保存报告。
5. 隔离库执行 `dryRun=false`，跑疼痛用例包 + 检索基线。
6. 生产库备份后执行 `dryRun=false`；先单政策，再全量。
7. 确认无误后把 `app.structure.v2.enabled=true`，新政策走 v2；旧政策已回填。

### 6.2 回填算法（处理历史数据）

对每个政策：

```text
1. 读取现有 clauses（clause_key 为 null 的历史数据）
2. 按 id 顺序为每个 clause 计算 normalizedNo 与 occurrence，回填 clause_key
   - 若 clause_key 冲突，追加 occurrence
3. 读取现有 chunks
4. build() 生成新结构
5. 按 clause_key 匹配：
   - 命中：更新 content/title/path/page/locator/hash，保留 id
   - 未命中：插入
6. 现有 clause 未匹配：status=obsolete
7. chunk 匹配：
   - 优先按 (clause_id, part_no) 匹配；
   - 其次按 content_hash 匹配现有 chunk，命中则回填 chunk_key/clause_id，保留 id；
   - 仍无法匹配：旧 chunk enabled=0，插入新 chunk
8. 清理 AI QA：内容变化/分片禁用的 AI QA 删除
9. 返回统计：inserted/updated/obsolete/disabled/protected
```

回填必须幂等：第二次执行时，`clause_key`/`chunk_key` 已存在，只做更新，不新增。

### 6.3 历史数据注意事项

- 现有 P5 有两条“第五条”：按 occurrence 生成 `5:第五条:1`、`5:第五条:2`；不要用唯一 `clause_no`。
- 现有 V1/V3 种子 clause 的 `content` 可能没有条号；builder 生成的 `content` 也从条号后开始，匹配后更新即可。
- 现有 `policy_chunk` 的 `chunk_key` 为空：回填时尽量按 `content_hash` 匹配；匹配不到就软失效，避免误把旧片挂到新条款。
- `policy_qa` 的 `chunk_id` 指向旧片：旧片软失效后，AI QA 删除；人工 QA 保留但 `chunk_id` 置空。
- 已发布规则/义务引用 `clause_id`：clause 不删除，只标 obsolete；如果条款内容变化，规则可能过期，B1a 只记录 warning，不自动改规则。

### 6.4 回填命令

Linux/Git Bash：

```bash
# 1) dry-run 单政策
curl -s -X POST "http://127.0.0.1:8080/api/policies/1/structure/rebuild?dryRun=true" | python -m json.tool

# 2) dry-run 全量
curl -s -X POST "http://127.0.0.1:8080/api/policies/structure/backfill?dryRun=true" | python -m json.tool

# 3) 正式回填（先备份）
docker exec pcm-mysql mysqldump -upcm -ppcm123456 --single-transaction pcm > backups/pcm-before-b1a-$(date +%Y%m%d).sql
curl -s -X POST "http://127.0.0.1:8080/api/policies/structure/backfill?dryRun=false" | python -m json.tool
```

PowerShell：

```powershell
Invoke-RestMethod -Method Post "http://127.0.0.1:8080/api/policies/1/structure/rebuild?dryRun=true" | ConvertTo-Json -Depth 8
Invoke-RestMethod -Method Post "http://127.0.0.1:8080/api/policies/structure/backfill?dryRun=true" | ConvertTo-Json -Depth 8
```

---

## 7. 测试计划

> 7.1–7.5 是测试设计总览；真正执行请直接跳到 **7.6 傻瓜式执行手册**。
> 7.6 按“复制哪段文本、点哪个按钮、看哪个字段、命令怎么敲”写成，不需要懂代码。

### 7.1 单元测试（纯解析，不连库）

在 `policy-module` 增加 `spring-boot-starter-test`，写 `PolicyStructureServiceTest`（或把 `StructureScanner` 做成可独立 new 的类，避免 Spring 上下文）。

必须覆盖：

| 用例 | 输入 | 断言 |
|---|---|---|
| 阿拉伯数字 | `第1条 ... 第5条 ...` | 5 个 clause，clauseNo 为 `第1条`..`第5条` |
| 中文数字 | `第一条 ... 第五条 ...` | 5 个 clause |
| 带空格 | `第 1 条`、`第 一 条` | 与无空格结果一致 |
| 章节不粘连 | `第一章 总则` + 第一条 + `第二章 决策` + 第二条 | 第一章/第二章是独立节点；第一条 content 不含“第二章” |
| 一条多片 | 7000 字单条 | 1 个 clause，N 个 chunk；每个 chunk `clauseId` 相同，`partNo` 连续 |
| 表格 | docx table block | `unit_type=table`，不混入 clause.content；有当前条款时 `clauseId` 指向它 |
| 一、（一） | 3 组一、/（一） | 3 个 clause（ITEM 模式） |
| 目录 | 前 10 行目录 + 正文 | 目录行不生成 clause |
| 附件 | 正文 + 附件1 + 第一条 | 附件条款 path 带“附件1”，不与正文条号冲突 |
| 重复条号 | 两个“第五条” | 生成 `:1`、`:2` 两个 clauseKey |
| 空文本/只有标题 | 空 / 仅标题 | 0 clause，warnings 非空，不抛异常 |

### 7.2 集成测试（连隔离库）

| 用例 | 步骤 | 断言 |
|---|---|---|
| 重建幂等 | 对同一政策 rebuild 两次 | clause/chunk 数量相同，ID 相同，无重复 key |
| 条款归属 | rebuild 后 SQL 检查 | 每个 active clause 至少 1 个 enabled chunk；每个 `unit_type=clause` 的 chunk 有 clause_id |
| 人工修订 | 改 clause 级 chunk → rebuild | 修改仍在；`protectedChunks>=1`；clause 内容同步 |
| 长条款 | 7000 字单条 → rebuild | 1 clause，2 chunk；第 2 片 `partNo=2`、`clauseId` 相同 |
| QA 清理 | 生成 AI QA → 改原文 → rebuild | 旧 AI QA 被删或不再指向旧片；人工 QA 保留 |
| 旧数据回填 | 对 V1/V3 种子政策 backfill | clause 数量不翻倍；rule/obligation 的 clause_id 仍有效 |
| 拆解兼容 | confirm 后不点拆解，直接问 | `clause` 已生成，助手能召回（B1a 的额外收益） |

### 7.3 疼痛用例包预期

按 `docs/政策库分片-疼痛用例包与验收基线.md` 执行，B1a 后的预期：

| 用例 | B1a 预期 | 说明 |
|---|---|---|
| CHUNK-01A | PASS | 阿拉伯数字切出 5 条 |
| CHUNK-01B | PASS | 中文数字 5 条 |
| CHUNK-01C | PASS | 带空格条号 3 条 |
| CHUNK-02 | PASS | 章节独立，不粘上一条 |
| CHUNK-03 | PASS（L1/L2） | 预览=入库；续片有 `clause_id`/`partNo` |
| CHUNK-04 | L1 PASS，L3 仍 FAIL | 表格作为 `unit_type=table` 保留；问答仍读 clause，金额问题要等 B1b |
| CHUNK-05 | PASS | 人工修订保留，有 protected 提示 |
| CHUNK-06 | PASS | 一、（一）切出 3 条 |
| CHUNK-07 | L3 仍 FAIL（预期） | Chat 仍读 clause；B1b 才修 |

> 不要用 CHUNK-04/07 的 L3 结果判断 B1a 成败；B1a 的验收是 L1/L2 + 幂等 + 无回归。

### 7.4 检索基线

B1a 会改变 `clause` 的边界和内容，必须重跑检索基线：

```bash
# 1) 切到降级模式（无 API Key，零成本）
# 2) 跑同一份 golden-set
python docs/eval/run_eval.py --base http://127.0.0.1:8080 \
  --out docs/eval/run-b1a-fallback.json

# 3) 与改造前基线对比（口径必须一致）
python docs/eval/run_eval.py --compare \
  docs/eval/run-baseline-fallback-20261126.json \
  docs/eval/run-b1a-fallback.json
```

通过条件：

- `recall_any`、`recall_all`、`top1_accuracy` 不低于基线（允许 ±1~2 个百分点的噪声，但不能系统性下降）；
- `cross_domain_leaks` 不增加；
- 失败样本中不出现“原本能答、改后不能答”的条款。

### 7.5 SQL 一致性检查

```sql
-- 1) 活跃条款没有可用分片
SELECT c.id, c.policy_id, c.clause_no
FROM clause c
LEFT JOIN policy_chunk k ON k.clause_id = c.id AND k.enabled = 1
WHERE c.status = 'active' AND k.id IS NULL;

-- 2) clause 类型分片没有归属
SELECT k.id, k.policy_id, k.heading
FROM policy_chunk k
WHERE k.unit_type = 'clause' AND (k.clause_id IS NULL OR k.clause_id = 0);

-- 3) clause_key / chunk_key 重复
SELECT policy_id, clause_key, COUNT(*) AS n
FROM clause GROUP BY policy_id, clause_key HAVING n > 1;

SELECT policy_id, chunk_key, COUNT(*) AS n
FROM policy_chunk GROUP BY policy_id, chunk_key HAVING n > 1;

-- 4) QA 孤儿
SELECT q.id, q.policy_id, q.chunk_id
FROM policy_qa q
LEFT JOIN policy_chunk k ON k.id = q.chunk_id
WHERE q.chunk_id IS NOT NULL AND k.id IS NULL;

-- 5) 分片内容不是条款内容的子串（条款级分片）
SELECT k.id, k.policy_id, k.clause_id
FROM policy_chunk k
JOIN clause c ON c.id = k.clause_id
WHERE k.unit_type = 'clause'
  AND LOCATE(k.content, c.content) = 0;
```

---

### 7.6 傻瓜式执行手册（按顺序做）

> 这一节是给执行人的。默认环境：
>
> - Windows PowerShell
> - 后端：`http://127.0.0.1:18082`（如果你只有 8080，就把下面所有 18082 换成 8080）
> - 数据库：`pcm_b1a`（隔离库；**绝对不要在生产库 `pcm` 上造数**）
> - 前端：`http://localhost:5173` 或 `http://localhost:5174`
>
> 每一步都有“预期”。**不符合预期就停下，按 7.6.10 记录，不要继续下一步。**
> 下面命令会用到 `$BASE`、`$id` 变量，请尽量在**同一个 PowerShell 窗口**里执行；新开窗口要先重新定义。
>
> **执行顺序**：7.6.2 准备 → 7.6.3 冒烟 → 7.6.4 单测 → 7.6.5 dry-run → 7.6.6 页面用例 → 7.6.7 集成 → 7.6.8 回填 → 7.6.9 基线 → 7.6.12 清单。

#### 7.6.1 先记住三个判断

| 你要判断 | 看哪里 | 怎么算通过 |
|---|---|---|
| 切出了几条**条款** | `GET /api/policies/{id}/decompose` 返回的 `clauses` 数组；条号在每项的 `clause.clauseNo` | 条数、`clauseNo` 对得上 |
| 切出了几片**分片** | `GET /api/policies/{id}/chunks` 返回的数组 | 片数对得上，`clauseId` 不为空（条款片） |
| 分片归属对不对 | `policy_chunk.clause_id` | 每个条款片都指向正确的 `clause.id` |

> 页面只展示“分片”和“规则”，**不展示 clause 数量**。所以条款数一律用上面的 API 或 SQL 查，不要靠页面猜。

---

#### 7.6.2 准备环境（约 10 分钟）

**A. 确认服务活着**

```powershell
docker ps --format "table {{.Names}}\t{{.Status}}\t{{.Ports}}"
Invoke-RestMethod "http://127.0.0.1:18082/api/policies/tree" | ConvertTo-Json -Depth 6
```

预期：

- 能看到 `pcm-app` 或 `pcm-b1a` 容器是 `Up`；
- 第二条命令返回政策树 JSON，不是报错。

如果 18082 连不上，先确认你的 B1a 实例端口；后面命令统一用它。

再确认它连的是隔离库：

```powershell
docker inspect pcm-b1a --format "{{json .Config.Env}}" | Select-String "MYSQL_DB"
```

预期能看到 `MYSQL_DB=pcm_b1a`。如果显示 `pcm`，**立刻停止**，你正在连生产库。

> 把 `pcm-b1a` 换成 `docker ps` 里实际的容器名；下面日志命令同理。

**B. 确认 V14 已执行**

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT version, description FROM flyway_schema_history ORDER BY installed_rank DESC LIMIT 3;"
```

预期：最新一行是 `14`，描述包含 `policy structure` 或类似含义。

如果还是 13：说明 V14 没跑，先不要测试。

**C. 关闭大模型（本轮强制降级）**

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "UPDATE sys_model_provider SET enabled=0, is_default=0;"
```

再发一个测试问题，确认 `mode` 是 `demo-fallback`：

```powershell
Invoke-RestMethod -Method Post "http://127.0.0.1:18082/api/agent/chat" `
  -ContentType "application/json; charset=utf-8" `
  -Headers @{"X-User-Id"="9001"} `
  -Body '{"question":"砂石料需要履行什么程序？"}' | ConvertTo-Json -Depth 10
```

预期：返回体里 `"mode": "demo-fallback"`。

> 如果还是 `deepseek`，说明环境变量 `DEEPSEEK_API_KEY` 还在，或者界面配置没关。到「系统管理 → 模型配置」里把默认模型取消/禁用后再试。

**D. 准备测试数据**

把下面几段文本分别复制到记事本，命名清楚，后面直接粘贴。

**样例 A（阿拉伯数字，期望 5 条）**

```text
第1条（目的）为规范砂石料资产处置行为制定本办法。
第2条（范围）本办法适用于市属企业砂石料转让。
第3条（程序）砂石料处置应当履行董事会决策程序并形成书面决议。
第4条（进场）砂石料账面价值达到50万元的应当公开交易。
第5条（监督）砂石料处置应当接受监督检查。
```

**样例 B（中文数字，期望 5 条）**

```text
第一条（目的）为规范砂石料资产处置行为制定本办法。
第二条（范围）本办法适用于市属企业砂石料转让。
第三条（程序）砂石料处置应当履行董事会决策程序并形成书面决议。
第四条（进场）砂石料账面价值达到50万元的应当公开交易。
第五条（监督）砂石料处置应当接受监督检查。
```

**样例 C（带空格，期望 3 条）**

```text
第 1 条（目的）为规范砂石料资产处置行为制定本办法。
第 2 条（范围）本办法适用于市属企业砂石料转让。
第 3 条（程序）砂石料处置应当履行董事会决策程序。
```

**样例 D（章节，期望 3 条 + 3 个章节块）**

```text
第一章 总则
第一条（目的）为规范砂石料资产处置行为制定本办法。
第二章 决策
第二条（程序）砂石料处置应当履行董事会决策程序。
第三章 交易
第三条（进场）砂石料账面价值达到50万元的应当公开交易。
```

**样例 E（一、（一），期望 3 条）**

```text
一、总则
（一）为规范砂石料资产处置行为制定本办法。
二、决策程序
（一）砂石料处置应当履行董事会决策程序。
三、进场交易
（一）砂石料账面价值达到50万元的应当公开交易。
```

**样例 F（重复条号，期望 3 条，其中两个“第五条”）**

```text
第五条（甲）砂石料处置应当履行董事会决策程序。
第六条（乙）砂石料处置应当接受监督检查。
第五条（丙）砂石料处置应当留存书面材料。
```

**长条款文件（期望 1 条 clause、2 片 chunk）**

在项目根目录执行：

```powershell
python -c "open('docs/testdata/15-长条款.txt','w',encoding='utf-8').write('第五条（特别规定）' + '公司应当严格执行审批程序并留存书面材料。' * 380)"
```

预期：生成 `docs/testdata/15-长条款.txt`，约 7600 字。

**表格 docx（期望 3 条 clause + 1 个 table chunk）**

如果没有现成的表格 docx，先安装 `python-docx`：

```powershell
python -m pip install python-docx
```

在项目根目录新建 `scripts/make_table_docx.py`，内容如下，然后运行：

```python
from docx import Document

doc = Document()
doc.add_heading("砂石料处置办法（表格测试）", level=1)
doc.add_paragraph("第一条（目的）为规范砂石料资产处置行为制定本办法。")
doc.add_paragraph("第二条（范围）本办法适用于市属企业砂石料转让。")
doc.add_paragraph("第三条（进场）砂石料账面价值达到50万元的，应当进入产权交易机构公开交易。具体分档如下：")

rows = [
    ["资产类型", "账面价值", "处置方式"],
    ["石英砂", "60万元", "公开交易"],
    ["石英砂设备", "30万元", "协议转让"],
]
t = doc.add_table(rows=len(rows), cols=3)
t.style = "Table Grid"
for i, row in enumerate(rows):
    for j, value in enumerate(row):
        t.cell(i, j).text = value

doc.save("docs/testdata/14-表格条款.docx")
print("saved docs/testdata/14-表格条款.docx")
```

```powershell
python scripts/make_table_docx.py
```

预期：生成 `docs/testdata/14-表格条款.docx`。

---

#### 7.6.3 阶段 0：冒烟（约 3 分钟）

1. 打开前端，进入 **政策管理 → 政策法规库**。
2. 左栏随便点一个子库。
3. 点开任意一份政策，确认详情页能打开，能看到「分片」「问答」「规则」三个 Tab。

预期：不白屏、不报 500。

如果这一步就失败，不要继续；先看后端日志：

```powershell
docker logs --tail 100 pcm-b1a
```

---

#### 7.6.4 阶段 1：单元测试（约 2 分钟）

在项目根目录执行：

```powershell
docker run --rm -v D:/project/complicance-agent:/build -v C:/Users/xumm1/.m2:/root/.m2 -w /build maven:3.9-eclipse-temurin-21 mvn -q -pl policy-module -am test
```

预期最后几行：

```text
Tests run: XX, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

如果：

- `No tests to run`：说明 B1a 单测没写，先不要做后面的页面验收；
- `Failures > 0`：把失败用例名和第一段报错贴出来，不要继续。

---

#### 7.6.5 阶段 2：dry-run 看结构（不写库）

**先拿一个政策 ID：**

```powershell
$BASE = "http://127.0.0.1:18082"
Invoke-RestMethod "$BASE/api/policies" | Select-Object -First 5 -Property id,title
```

记下你准备测的 `id`，例如 `$id = 12`。

**看结构预览（不写库）：**

```powershell
$id = 12
Invoke-RestMethod "$BASE/api/policies/$id/structure/preview" | ConvertTo-Json -Depth 20
```

返回体至少要有：

```json
{
  "mode": "ARTICLE",
  "clauses": [ ... ],
  "chunks": [ ... ],
  "warnings": []
}
```

看三件事：

1. `clauses` 的条数；
2. 每个 clause 的 `clauseNo`、`path`；
3. 每个 chunk 的 `unitType`、`partNo`、`clauseKey`。

**判定：**

- 条款数符合样例预期 → 继续；
- `clauses` 为空 → 先看 `mode` 是不是 `PARAGRAPH`。如果文档里确实有“第X条”，那是解析 bug，记录并停止；
- `warnings` 里出现 `empty clause` → 记录，继续但要核对是否原文本身是空条。

---

#### 7.6.6 阶段 3：页面 L1/L2 用例（约 30 分钟）

**通用上传步骤（每个样例都这样做）**

1. 进入 **政策管理 → 政策法规库**；
2. 左栏选中你的测试子库（建议先新建 `B1A测试`；没有权限就选 `未归类`）；
3. 点 **上传政策**；
4. 选 **粘贴全文** Tab；
5. **政策标题**填唯一名字，例如 `B1A-A-20261126-01`；
6. **政策全文**粘贴样例 A；
7. 点 **上传并入库** / **解析并预览**（以页面实际按钮为准）；
8. 预览页记录：
   - 是否显示 `共 N 片，展示前 8 片`（或 `previewTotal`）；
   - 前 3 片的 `heading`；
   - `structureMode`（如页面没显示，用 7.6.5 的 API 查）；
9. 点 **确认入库**；
10. 进入详情页，浏览器地址栏 `#/policies/123` 里的 `123` 就是 `policyId`。

如果地址栏看不到 ID，用 SQL 查最新政策：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,title,created_at FROM policy ORDER BY id DESC LIMIT 5;"
```

> 如果预览页没有显示总数，记一条 FAIL：`B1a 前端未展示 previewTotal`，但后端结构可以继续用 API 验证。

**每个样例的预期**

| 用例 | 输入 | 条款数 | 分片数 | 重点看什么 |
|---|---|---:|---:|---|
| CHUNK-01A | 样例 A | 5 | ≥5 | `clauseNo` = 第1条…第5条 |
| CHUNK-01B | 样例 B | 5 | ≥5 | 与 A 结果一致 |
| CHUNK-01C | 样例 C | 3 | ≥3 | 带空格也能切 |
| CHUNK-02 | 样例 D | 3 | ≥6 | 章节是独立块，第一条 content 不含“第二章” |
| CHUNK-03 | `15-长条款.txt` | 1 | 2 | 两片 `clauseId` 相同，`partNo` 1/2 |
| CHUNK-04 | `14-表格条款.docx` | 3 | ≥4 | 有一个 `unitType=table`，`clauseId` 指向第三条 |
| CHUNK-05 | 样例 B + 人工改分片 | 5 | ≥5 | 重新分片后人工修改还在 |
| CHUNK-06 | 样例 E | 3 | ≥3 | `clauseNo` 是一、二、三（ITEM 模式） |
| CHUNK-01F | 样例 F | 3 | ≥3 | 两个“第五条”的 `clauseKey` 分别是 `:1`、`:2` |

**怎么查条款数（复制就能用）：**

```powershell
$id = 123   # 换成你的 policyId
Invoke-RestMethod "$BASE/api/policies/$id/decompose" | ConvertTo-Json -Depth 20
```

看返回体里的 `"clauses"` 数组长度；每条条款的条号在 `clauses[i].clause.clauseNo`。

**怎么查分片数：**

```powershell
Invoke-RestMethod "$BASE/api/policies/$id/chunks" | ConvertTo-Json -Depth 20
```

看返回数组长度，以及每项里的 `clauseId`、`unitType`、`partNo`。

**怎么用 SQL 看（更直观）：**

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,clause_key,clause_no,title,status FROM clause WHERE policy_id=$id ORDER BY id;"
```

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,chunk_key,clause_id,unit_type,part_no,enabled,LEFT(content,40) AS content FROM policy_chunk WHERE policy_id=$id ORDER BY unit_type,part_no,id;"
```

**判定规则：**

- 条款数 = 预期 → 该项 PASS；
- 分片数 ≥ 条款数 → 正常（章节、表格、长条款都会多片）；
- `unitType=clause` 的片，`clause_id` 必须非空 → 否则 FAIL；
- `unitType=chapter` 的片，`clause_id` 应为空，`enabled` 应为 0 → 否则记录；
- 同一政策内 `clause_key` 不能重复 → 重复即 FAIL。

---

#### 7.6.7 阶段 4：集成用例（约 20 分钟）

##### A. 重建幂等（必做）

1. 用样例 B 入库，记下 `policyId`；
2. 查一次 ID 列表：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT GROUP_CONCAT(id ORDER BY id) AS clause_ids FROM clause WHERE policy_id=$id;"
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT GROUP_CONCAT(id ORDER BY id) AS chunk_ids FROM policy_chunk WHERE policy_id=$id;"
```

3. 调两次重建：

```powershell
Invoke-RestMethod -Method Post "$BASE/api/policies/$id/structure/rebuild?dryRun=false" | ConvertTo-Json -Depth 10
Invoke-RestMethod -Method Post "$BASE/api/policies/$id/structure/rebuild?dryRun=false" | ConvertTo-Json -Depth 10
```

4. 再查一次两个 `GROUP_CONCAT`。

预期：两次 ID 列表完全一样；`clausesInserted=0`、`chunksInserted=0`（第二次）。

##### B. 人工修订保护（必做）

1. 打开详情页 → 分片 Tab；
2. 找一条条款片，点编辑，在末尾加：`（人工补充：须报市国资委备案）`；
3. 保存；
4. 调 `structure/rebuild`；
5. 再看这条分片。

预期：

- 人工补充还在；
- `revised_by` 变成 `human`；
- 重建返回里 `protectedChunks >= 1`；
- 如果是条款级分片（`partNo=1`），`clause.content` 也包含这句话。

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,revised_by,LEFT(content,80) FROM policy_chunk WHERE policy_id=$id AND revised_by='human';"
```

##### C. 长条款（必做）

1. 上传 `15-长条款.txt`；
2. 确认入库；
3. 查 clause/chunk：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,clause_no,CHAR_LENGTH(content) AS chars FROM clause WHERE policy_id=$id;"
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,clause_id,part_no,CHAR_LENGTH(content) AS chars FROM policy_chunk WHERE policy_id=$id AND unit_type='clause' ORDER BY part_no;"
```

预期：

- clause 只有 1 行，`chars > 6000`；
- chunk 有 2 行，`clause_id` 相同，`part_no` 是 1 和 2。

##### D. 表格（必做）

1. 上传 `14-表格条款.docx`；
2. 确认入库；
3. 查 table 片：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT id,clause_id,unit_type,LEFT(content,100) AS content FROM policy_chunk WHERE policy_id=$id AND unit_type='table';"
```

预期：

- 至少 1 行 `unit_type=table`；
- `clause_id` 等于第三条的 clause id；
- `content` 里能看到 `60万元`。

4. 问助手：`石英砂的金额门槛是多少？`

记录它能不能答。**B1a 不把这条当验收门槛**，因为问答还没切到 chunk；只记录现象。

##### E. 拆解兼容（必做）

1. 详情页点 **发起拆解**；
2. 等完成；
3. 查 clause 数是否变化：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT COUNT(*) AS n FROM clause WHERE policy_id=$id AND status='active';"
```

预期：clause 数不变；规则/义务能正常生成；没有重复 clause。

##### F. QA 清理（可选，但建议做）

1. 详情页 → 问答 Tab → 生成问答对；
2. 记下 QA 条数；
3. 重新分片；
4. 再查：

```powershell
docker exec pcm-mysql mysql -upcm -ppcm123456 --default-character-set=utf8mb4 pcm_b1a -e "SELECT COUNT(*) AS n FROM policy_qa WHERE policy_id=$id;"
```

预期：内容没变的分片，AI QA 保留；内容变了的分片，旧 AI QA 被删；人工 QA 保留。

---

#### 7.6.8 阶段 5：回填（先在隔离库）

**A. 先 dry-run 全量**

```powershell
Invoke-RestMethod -Method Post "$BASE/api/policies/structure/backfill?dryRun=true" | ConvertTo-Json -Depth 10
```

预期：返回每个政策的 `clausesInserted/Updated/Obsolete`、`chunksInserted/Updated/Disabled`；没有写库。

**B. 备份**

> 不要用 PowerShell 的 `>` 直接接 `docker exec`：Windows PowerShell 5.1 会写成 UTF-16，恢复时容易乱码。
> 用“容器内导出 → docker cp 拷出来”最稳。

```powershell
New-Item -ItemType Directory -Force backups | Out-Null
docker exec pcm-mysql sh -c "mysqldump -upcm -ppcm123456 --single-transaction pcm_b1a > /tmp/pcm_b1a_backfill.sql"
docker cp pcm-mysql:/tmp/pcm_b1a_backfill.sql backups/pcm_b1a_before_backfill.sql
```

检查文件大小 > 0：

```powershell
Get-Item backups/pcm_b1a_before_backfill.sql | Select-Object Length
```

**C. 正式回填**

```powershell
Invoke-RestMethod -Method Post "$BASE/api/policies/structure/backfill?dryRun=false" | ConvertTo-Json -Depth 10
```

**D. 回填后跑 7.5 的 5 条 SQL**

每条预期都是 **0 行**。只要有一条返回数据，就记 FAIL，先不要继续。

**E. 再跑一次回填**

预期：第二次 `clausesInserted=0`、`chunksInserted=0`；说明幂等。

---

#### 7.6.9 阶段 6：检索基线

确认模型仍是 `demo-fallback`，然后：

```powershell
python docs/eval/run_eval.py --base http://127.0.0.1:18082 --out docs/eval/run-b1a-fallback.json
```

预期：命令正常结束，生成 JSON，`provenance.mode` 是 `demo-fallback`。

对比：

```powershell
python docs/eval/run_eval.py --compare docs/eval/run-baseline-fallback-20261126.json docs/eval/run-b1a-fallback.json
```

记录四个数：

- `recall_any`
- `recall_all`
- `top1_accuracy`
- `cross_domain_leaks`

判定：

- 不出现 `REFUSED TO COMPARE`；
- `recall_any`、`top1_accuracy` 不低于基线（允许 ±1~2 个百分点噪声）；
- `cross_domain_leaks` 不增加。

---

#### 7.6.10 失败怎么查（照着查，不要猜）

| 现象 | 先查什么 | 常见原因 |
|---|---|---|
| `structure/preview` 返回 `clauses=[]` | 看 `mode` 和 `warnings` | 文档没有“第X条”；或条号格式不在正则里 |
| `previewTotal=0` | 看粘贴的文本是否为空、是否只有标题 | 空文本/只有标题，属正常 |
| 确认入库后 `clauses=0` | 看 `STRUCTURE_V2_ENABLED`；看日志 `structure rebuilt` | 开关没开，或 rebuild 没走 v2 |
| 条款数比预期多 | 看 `clause_key` 和 `clause_no` | 目录/附件被当成条款；或重复条号没按 occurrence 处理 |
| 条款数比预期少 | 看 `warnings` 和原文 | 条号被断行；或“第X条”写法不在正则 |
| `unitType=clause` 的片 `clause_id` 为空 | 看 SQL | parser 没把片挂到 clause，属 bug |
| `clause_key` 重复 | 看 SQL 第 3 条 | occurrence 没生效 |
| `409` | 看响应里的 `protectedChunks` | 有人工修订，属预期保护 |
| 页面 500 | `docker logs --tail 200 pcm-b1a` | 先看第一段异常栈，不要只看最后一行 |
| 助手还是“未检索到” | 看 `mode`、clause 的 `status/content` | B1a 仍是关键词检索；也可能是 clause 为空 |

查日志：

```powershell
docker logs --tail 200 pcm-b1a
```

如果你在本地跑 jar：

```powershell
Get-Content logs/policy-compliance-mvp.log -Tail 200
```

报 bug 时请带：

1. 用例编号（如 CHUNK-01A）；
2. `policyId`；
3. 输入的原文（或文件名）；
4. `structure/preview` 的 JSON；
5. 相关 SQL 输出；
6. 日志里 `policyId=...` 的那几行。

---

#### 7.6.11 测试记录模板

每个用例复制一行：

| 用例 | 层 | 输入 | 预期 | 实际 | 判定 | 证据 |
|---|---|---|---|---|---|---|
| CHUNK-01A | L2 | 样例 A | 5 clause / ≥5 chunk |  | ☐ PASS ☐ FAIL |  |
| CHUNK-01B | L2 | 样例 B | 5 / ≥5 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-01C | L2 | 样例 C | 3 / ≥3 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-02 | L1 | 样例 D | 3 / ≥6，章节独立 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-03 | L1+L2 | 长条款 | 1 / 2，partNo 1/2 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-04 | L1+L2 | 表格 docx | 3 / ≥4，table 片挂第三条 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-05 | L1 | 样例 B + 人工改 | 修改保留 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-06 | L2 | 样例 E | 3 / ≥3 |  | ☐ PASS ☐ FAIL |  |
| CHUNK-01F | L2 | 样例 F | 3，两个第五条 |  | ☐ PASS ☐ FAIL |  |
| 幂等 | 集成 | 连续 rebuild 两次 | ID/数量不变 |  | ☐ PASS ☐ FAIL |  |
| 回填 | 集成 | 全量 backfill | 5 条 SQL 全 0 行 |  | ☐ PASS ☐ FAIL |  |
| 检索基线 | 回归 | 60 题 | 不下降 |  | ☐ PASS ☐ FAIL |  |

环境记录：

```text
日期：
执行人：
后端地址：
数据库：
git commit：
V14 是否执行：
LLM 是否关闭：
```

---

#### 7.6.12 最终验收清单

全部打勾才算 B1a 通过：

- [ ] V14 已执行，`flyway_schema_history` 最新版本是 14
- [ ] 单元测试 `BUILD SUCCESS`，`Failures=0`
- [ ] 样例 A/B/C 条款数分别 5/5/3
- [ ] 样例 D 章节独立，第一条 content 不含“第二章”
- [ ] 长条款 1 条 clause、2 片 chunk，`partNo` 1/2
- [ ] 表格 docx 有 `unit_type=table` 且 `clause_id` 指向第三条
- [ ] 样例 E 切出 3 条
- [ ] 样例 F 两个“第五条”的 `clause_key` 不重复
- [ ] 重建两次 ID/数量不变
- [ ] 人工修订保留，`revised_by=human`
- [ ] 回填后 7.5 的 5 条 SQL 全 0 行
- [ ] 检索基线 `recall_any/top1` 不下降
- [ ] 测试记录已填完

> **再次强调**：B1a 不要求 CHUNK-04/07 的 L3 通过。问答真正读 chunk 是 B1b 的事，不要因为“改了分片问答没变”判 B1a 失败。

#### 7.6.13 测试后清理

最省事的方式：**整个隔离库删掉重建**。

```powershell
# 确认你连的是 pcm_b1a，不是 pcm
docker exec pcm-mysql mysql -upcm -ppcm123456 -e "DROP DATABASE IF EXISTS pcm_b1a;"
```

> 不要在生产库 `pcm` 上执行任何 `DROP`。
> 如果测试数据留在共享库，只能靠标题前缀（如 `B1A-`）人工识别；当前 `PolicyController` 没有政策删除接口，不要手工 `DELETE` 业务表。

---

## 8. 上线、开关与回滚

### 8.1 开关

`application.yml`：

```yaml
app:
  structure:
    v2:
      enabled: ${STRUCTURE_V2_ENABLED:false}
```

- `false`：`PolicyDocService.rebuild` 走旧实现 `rebuildLegacy`，行为完全不变。
- `true`：走 `PolicyStructureService`，双写 clause/chunk。
- `DecomposeService.structuring` 不需要开关：如果 `clause` 已存在（v2 回填或新政策），直接读；否则回退旧正则。这样旧政策在未回填前仍可拆解。

### 8.2 灰度

1. 部署默认 `false`，只加表，不改变行为。
2. 单政策：`POST /api/policies/1/structure/rebuild?dryRun=true` → 检查 → `dryRun=false`。
3. 验证详情页、问答、规则、预审。
4. 打开 `STRUCTURE_V2_ENABLED=true`，新政策走 v2。
5. 全量回填旧政策；回填后即使关闭开关，`DecomposeService` 也会读已有 clause，不会回退到旧切分。
6. 跑疼痛用例 + 检索基线；通过后保持开启。
7. 一个版本后删除 `rebuildLegacy` 与 `split()` 的旧调用。

### 8.3 回滚

- 代码回滚：V14 只加列，旧代码忽略新列；`rebuildLegacy` 仍可用。
- 数据回滚：回填前必须备份；回填后旧 chunk 被软失效，必要时用备份恢复 `policy_chunk/clause/policy_qa`。
- **不要**在 v2 回填后直接运行旧 `rebuildLegacy`：它会 delete-all chunk 且不更新 clause，造成新的双轨。回滚时同时把开关关掉，并避免触发 rebuild。

---

## 9. 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 条款边界与旧数据不一致 | 问答引用内容变化，评测分数波动 | 先 dry-run 对比；B1a 重跑基线；失败样本逐条看 |
| 重复条号 | `clause_key` 冲突、LLM 回填错条 | occurrence 计数；`findByNo` 打 warning；评测 `by_clause` 核对 |
| 目录/附件误识别 | 多出空条款/短条款 | 目录行跳过；附件单独 path；单测覆盖 |
| PDF 断行条号 | 条款识别失败 | 预处理合并“第X”+“条”；沿用 `PdfPageScanner.repairBrokenClauseNo` 的思路 |
| 人工修订被覆盖 | 治理成果丢失 | `revised_by=human` 保护；rebuild 返回 protected；前端提示 |
| 已发布规则引用失效 | 预审依据错 | clause 不删除，只标 obsolete；内容变化写 warning；P1 做影响分析 |
| 旧 chunk/QA 断链 | 问答引用旧片 | 软失效；AI QA 删除；人工 QA 保正文 |
| 回填把 clause 数量翻倍 | 规则/义务重复 | 按 clause_key/occurrence 匹配；回填前后 SQL 计数对比 |
| 性能 | 全量 rebuild 慢 | 按政策事务；分页回填；dry-run 先估时 |
| `controlPointMapper.delete(null)` | 重拆一个政策清空所有控制点 | B1a 顺手改成按 obligationId 删除 |

---

## 10. 实施顺序（建议 PR 拆分）

| PR | 内容 | 可独立验证 |
|---|---|---|
| **PR1** | V14 迁移 + `Clause`/`PolicyChunk` 字段 + `PlainTextBlockBuilder` + `StructurePatterns` + 单元测试 | `mvn test` 通过，行为不变 |
| **PR2** | `PolicyStructureService.build` + `persist` + dry-run endpoint；`PolicyDocService.rebuild` 开关分支 | 单政策 dry-run 报告正确；隔离库 rebuild 幂等 |
| **PR3** | `PolicyDocService` 正式切换 v2；`saveChunk`/`deleteChunk`/`generateQas` 适配；人工修订保护 | 疼痛用例 L1/L2 通过 |
| **PR4** | `DecomposeService` 改为读 clause；移除 `CLAUSE_P` 切分；修 control_point 全局删除；`findByNo` 兼容重复条号 | 拆解产物不重复；规则/义务仍挂对条款 |
| **PR5** | 回填脚本/接口 + SQL 一致性检查 + 检索基线 + 文档更新 | 全量回填幂等；基线不下降 |
| **PR6**（B1b，另开） | `ChatService` 改读 chunk，按 clause_id 去重引用 | CHUNK-04/07 L3 通过 |

每个 PR 的验收都必须包含：`docker` 容器内编译通过 + 隔离库验证 + 不碰生产库。

---

## 11. 交付物清单

- [ ] `V14__policy_structure.sql`
- [ ] `PolicyStructureService` + records + `PlainTextBlockBuilder` + `StructurePatterns`
- [ ] `PolicyDocService` 新 rebuild / saveChunk / deleteChunk / generateQas
- [ ] `DecomposeService` 读 clause + scoped clear + findByNo 兼容
- [ ] `PolicyController` preview / rebuild / backfill
- [ ] `PolicyDoc.vue` 分片头 `第X条 · 第n部分`
- [ ] `policy-module/pom.xml` test 依赖 + 单测
- [ ] 回填 dry-run 报告（JSON）
- [ ] 疼痛用例包 L1/L2 执行记录
- [ ] `docs/eval/run-b1a-fallback.json` + `--compare` 结果
- [ ] 本文档更新实施记录（日期、commit、实际数字）

---

## 12. 一句话验收

> **同一份政策，`clause` 和 `policy_chunk` 的条号、边界、页码能一一对上；重建两次 ID 不变；人工改过的内容不会静默消失；问答基线不下降。**

做到这四条，B1a 就算完成。B1b 再让问答真正读 chunk。

---

## 附录 A：`StructurePatterns` 正则建议

```java
// 章/编
static final Pattern CHAPTER = Pattern.compile(
    "^\\s*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*[章编]\\s*(.*)$");

// 节
static final Pattern SECTION = Pattern.compile(
    "^\\s*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*节\\s*(.*)$");

// 条：中文/阿拉伯/空格/“之X”
static final Pattern ARTICLE = Pattern.compile(
    "^\\s*第\\s*([一二三四五六七八九十百零〇两\\d０-９]+)\\s*条"
  + "(?:\\s*之\\s*([一二三四五六七八九十]+))?"
  + "\\s*(?:[（(]([^）)]{1,60})[）)])?");

// 一、
static final Pattern ITEM_CN = Pattern.compile(
    "^\\s*([一二三四五六七八九十]+)\\s*、\\s*(.*)$");

// （一）
static final Pattern ITEM_PAREN = Pattern.compile(
    "^\\s*[（(]([一二三四五六七八九十]+)[）)]\\s*(.*)$");

// 1. / 1.1
static final Pattern ITEM_NUM = Pattern.compile(
    "^\\s*(\\d+(?:\\.\\d+)*)\\s*[、.．]\\s*(.*)$");

// 目录：点线 + 页码
static final Pattern TOC = Pattern.compile(
    ".*(?:\\.{3,}|…{2,}|·{3,})\\s*\\d+\\s*$");

// 附件/附录
static final Pattern APPENDIX = Pattern.compile(
    "^\\s*(附件|附录)\\s*[A-Za-z一二三四五六七八九十\\d]*\\s*(.*)$");
```

注意：

- 条号匹配后，`matcher.end()` 是 content 起点；`content` 从该位置到下一个边界；
- `normalizedNo` 去掉所有空白，必要时把全角数字转半角；
- 不要在扫描阶段改写 `sourceText`，只记录偏移。

---

## 附录 B：一致性断言代码位置

建议放在 `PolicyStructureService.persist()` 末尾，失败只记 warning 不抛异常（避免一条脏数据阻塞整个重建）：

```java
private List<String> assertConsistency(Long policyId) {
    List<String> warnings = new ArrayList<>();
    // 1. active clause 无 enabled chunk
    // 2. unit_type=clause 的 chunk 无 clause_id
    // 3. clause_key/chunk_key 重复
    // 4. chunk.content 不是 clause.content 子串
    // 5. QA 孤儿
    // 结果写入 warnings，并在日志中输出 policyId + 数量
    return warnings;
}
```

---

## 附录 C：与疼痛用例包的对应关系

| 疼痛用例 | B1a 覆盖 | 说明 |
|---|---|---|
| CHUNK-01A/B/C | ✅ | 三种条号写法统一 |
| CHUNK-02 | ✅ | 章节独立、path 完整 |
| CHUNK-03 | ✅ L1/L2 | 预览=入库；续片有 clause_id/partNo |
| CHUNK-04 | ✅ L1/L2，❌ L3 | 表格作为 table 块保留；问答仍读 clause |
| CHUNK-05 | ✅ | 人工修订保护 |
| CHUNK-06 | ✅ | 一、（一）切分 |
| CHUNK-07 | ❌ L3 | 预期，B1b 修复 |

---

> 实施记录（待填）：
> - 日期：
> - commit：
> - 回填政策数：
> - 疼痛用例结果：
> - 检索基线对比：
> - 遗留问题：
