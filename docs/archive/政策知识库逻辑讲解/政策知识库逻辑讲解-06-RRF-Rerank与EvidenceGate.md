# 政策知识库逻辑讲解 06：RRF、Rerank 与 EvidenceGate

> 用途：本地学习与讲解稿。  
> 范围：三路候选召回之后，如何融合、精排、拒答，并收敛成最终引用。  
> 讲解原则：以当前代码事实为准，不把设计文档中的目标形态当作已实现功能。

---

## 本讲目标

这一讲回答：

> **候选捞回来之后，怎么收敛成最终那几条依据，以及系统凭什么敢拒答？**

主线：

```text
三路 Candidate
  → RRF 融合成一个有序候选池（按名次，不看分数）
  → 截断到 topK=60，回表补正文
  → 算 5 个可解释特征
  → Rerank 只精排前 15 条
  → 重新排序（rerank 分优先）
  → EvidenceGate 只看第 1 条，决定要不要拒答
  → toHits 去重、截断成最多 5 条引用
```

对应代码集中在 `HybridRecallService.recall()`，约 65 行，但串起整条链路。

---

## 1. RRF：只比名次，不比分数

### 1.1 为什么必须融合

三路分数尺度完全不同：

| 通道 | 分数含义 | 典型范围 |
|---|---|---|
| structured | 精确命中，固定 1.0 | 恒等于 1 |
| lexical | `ts_rank_cd` 覆盖密度 | 0 到几 |
| semantic | 余弦相似度 | -1 到 1 |

直接相加没有意义：

```text
0.83（ts_rank_cd） + 0.91（余弦） = 1.74
```

这个 1.74 不代表任何业务含义。

**RRF（Reciprocal Rank Fusion，倒数排名融合）** 的做法是：

> 完全丢弃原始分数，只看“在本通道排第几”。

专业术语：

- **Rank Fusion，排名融合**：用名次做融合；
- **Scale-free，无量纲**：不依赖分数绝对值；
- **Heterogeneous Sources，异构来源**：打分机制不同的多个检索器。

### 1.2 公式与代码

类注释：

```java
/** RRF：score(chunk) = Σ_channels 1 / (k + rank_channel(chunk))，不比分数尺度。 */
```

实际累加：

```java
a.score += 1.0 / (Math.max(1, k) + c.rank());
```

展开：

```text
score(chunk) = Σ  1 / (k + rank_i(chunk))
               i ∈ 命中该 chunk 的通道
```

默认 `k = 60`（`rrf-k`）。

k 的作用：

- k 越大，第 1 名和第 10 名差距越小，融合越平滑；
- k 越小，头部名次越强势，融合越尖锐；
- 60 是 RRF 原论文经验值。

具体数值（k=60）：

| 名次 | 1/(60+rank) |
|---|---|
| 1 | 0.016393 |
| 2 | 0.016129 |
| 3 | 0.015873 |
| 10 | 0.014286 |
| 50 | 0.009091 |

关键性质：

> 单个通道的名次贡献上限是 `1/61 ≈ 0.0164`。

所以：

```text
三路都排第 5：3 × 1/65 ≈ 0.0462
只有一路排第 1：1/61 ≈ 0.0164
```

**多路共识 > 单路第一**，这是 RRF 的核心价值。

专业术语：

- **Consensus，共识**：多个检索器都认可；
- **Reciprocal Rank，倒数排名**：名次越靠前，倒数越大；
- **k 常数**：控制头部衰减速度的平滑项。

### 1.3 `Fused` 的四个字段

```java
public record Fused(long chunkId, double score, String channels,
                    Map<String, Integer> ranks, double bestRaw) {
}
```

| 字段 | 含义 | 用途 |
|---|---|---|
| `chunkId` | 分片 ID | 回表、去重、rerank 映射 |
| `score` | RRF 融合分 | 排序主键 |
| `channels` | 命中通道，如 `structured+lexical+semantic` | 诊断：被几路捞到 |
| `ranks` | 各通道具体名次 | 诊断：哪一路排第几 |
| `bestRaw` | 各通道原始分最大值 | 非 RRF 模式并列打破 |

`channels` 拼接：

```java
String channels = String.join("+", a.ranks.keySet());
```

来自 `LinkedHashMap`，顺序即通道遍历顺序：

```text
structured → lexical → semantic
```

看到 `lexical+semantic`，说明结构通道没命中。

`bestRaw` 是逐次取最大：

```java
a.bestRaw = Math.max(a.bestRaw, c.rawScore());
```

它不是“最佳通道的分数”，而是“所有命中通道里最大的原始分”。

### 1.4 非 RRF 模式

`fusion-mode` 支持 `rrf` 和 `off`：

```java
double score = rrf ? a.score : (1.0 / (Math.max(1, k) + bestRank(a.ranks)));
```

排序也不同：

```java
if (rrf) {
    out.sort(Comparator.comparingDouble(Fused::score).reversed());
} else {
    out.sort(Comparator.<Fused>comparingInt(f -> bestRank(f.ranks()))
            .thenComparing(Comparator.comparingDouble(Fused::bestRaw).reversed()));
}
```

业务语言：

> 非 RRF 模式 = 谁的单项最好名次最靠前谁赢；名次相同再比原始分。

等价于“取三路里的最好成绩”，而不是“累加共识”。

| 模式 | 逻辑 | 适合 |
|---|---|---|
| `rrf` | 多路共识累加 | 正式检索 |
| `off` | 单路最好成绩 | 对照实验、定位某一路 |

### 1.5 并列怎么打破

```java
Map<Long, Acc> acc = new LinkedHashMap<>();
...
List<Fused> out = new ArrayList<>(acc.size());
```

候选先入 `LinkedHashMap`，按通道顺序生成列表，再 `sort`。

Java 的 `List.sort` 是稳定排序，所以：

> RRF 分完全相等时，先被遍历到的排前面，即 `structured → lexical → semantic`。

这叫 **tie-breaking by insertion order，按插入顺序打破并列**。

结果是稳定、可复现；副作用是结构通道在同分时天然占优。

### 1.6 一个契约依赖

```java
Acc a = acc.computeIfAbsent(c.chunkId(), id -> new Acc());
a.ranks.put(c.channel(), c.rank());
a.score += 1.0 / (Math.max(1, k) + c.rank());
```

若同一个通道对同一个 chunk 返回两条记录：

- `ranks.put` 会覆盖；
- `score +=` 会加两次。

当前三路 SQL 都有去重（`DISTINCT` 或 `GROUP BY`），实际不会发生。

但这是契约依赖：通道实现必须保证同一 chunk 在一个通道里只出现一次，否则 RRF 分虚高。

---

## 2. 截断、回表、补正文

融合完只有 ID 和分数，没有正文。

```java
int top = Math.max(1, Math.min(props.getTopK(), fused.size()));
List<RrfFusion.Fused> candidates = new ArrayList<>(fused.subList(0, top));
Map<Long, ChunkRow> rows = loadChunks(candidates.stream().map(RrfFusion.Fused::chunkId).toList());
candidates.removeIf(f -> !rows.containsKey(f.chunkId()));
```

三个动作：

1. 取前 `topK`（默认 60）；
2. 一次 `IN (...)` 回表，避免 N+1；
3. 回表查不到的候选直接剔除。

全被剔除时：

```java
return new HybridResult(List.of(), libraryCount, policyIds.size(), fused.size(),
        modeName(0, false, false), 0.0, "no-row");
```

`gateReason = "no-row"` 表示“候选存在但正文取不到”，通常是数据被删或事务可见性问题。

### 2.1 `loadChunks` 不重复校验

```sql
SELECT c.id, c.policy_id, p.title AS policy_title, p.doc_no,
       c.clause_id, cl.clause_no, c.unit_type, c.part_no,
       c.heading, c.page_no, c.content
FROM policy_chunk c
JOIN policy p ON p.id = c.policy_id
LEFT JOIN clause cl ON cl.id = c.clause_id
WHERE c.id IN (...)
```

没有 `enabled`、没有 `policy_id IN`、没有有效期。

它信任三路已经过滤过，这叫 **trusted boundary，可信边界**。

风险：只要有一路漏过滤，这里不会兜底。

---

## 3. FeatureCalculator：五个可解释特征

类注释：

```java
/** 特征计算：不依赖向量分，保证语义通道失败时门禁行为仍可复用。 */
```

关键：

> 特征只从文本里算，不从向量分里算。

因为语义通道可能挂掉，门禁不能因此失效。

```java
public record SearchFeatures(
        double coverage,
        boolean phraseHit,
        boolean fieldHit,
        boolean domainConsistent,
        boolean intentUnmatchable
) {
}
```

### 3.1 coverage：查询词覆盖率

```java
List<String> terms = queryTerms == null ? List.of() : queryTerms.stream()
        .filter(t -> t != null && t.length() >= 2).distinct().toList();
int hit = 0;
for (String t : terms) {
    if (content.contains(t) || heading.contains(t)) hit++;
}
double coverage = terms.isEmpty() ? 0.0 : (double) hit / terms.size();
```

规则：

- 只统计长度 ≥ 2 的词；
- 正文或标题包含即算命中；
- 无词项时 coverage = 0.0。

专业术语：

- **Term Coverage，词项覆盖率**：查询词有多少比例出现在文档里；
- **Lexical Overlap，词面重叠**：最朴素的相关性信号。

优点是直观可打印；缺点是不懂同义改写。

例：

```text
问题词项：资产 转让 进场 交易 情况
chunk 命中：资产 转让 进场 交易
coverage = 4/5 = 0.8
```

### 3.2 phraseHit：长短语命中

```java
String compact = compact(question);
boolean phraseHit = false;
for (int len = Math.min(8, compact.length()); len >= 4; len--) {
    boolean any = false;
    for (int i = 0; i + len <= compact.length(); i++) {
        if (content.contains(compact.substring(i, i + len))) {
            any = true;
            break;
        }
    }
    if (any) {
        phraseHit = true;
        break;
    }
}
```

`compact` 先去标点、符号、空白：

```java
return s.replaceAll("[\\p{P}\\p{S}\\s]+", "");
```

所以“第八条”和“第 8 条”都会被压成连续串。

算法：

```text
从 8 字窗口降到 4 字
问题的任意一个 4–8 字连续子串出现在正文里 → phraseHit = true
```

专业术语：

- **Phrase Match，短语命中**：连续片段匹配；
- **N-gram**：连续 n 个字符组成的片段；
- **Compaction，压缩**：去标点后比较。

一个容易忽略的宽松点：

> 只要 4 个字连续对上就算命中，而且只查 `content`，不查 `heading`。

所以“什么情况”“如何办理”这类通用四字片段，只要正文出现过，`phraseHit` 就是 `true`。

这直接导致门禁很难触发。

### 3.3 fieldHit：条款号字段命中

```java
Matcher m = CLAUSE_NO.matcher(question == null ? "" : question);
if (m.find()) {
    String clauseNo = m.group();
    fieldHit = clauseNo.equals(row.clauseNo()) || heading.contains(clauseNo);
}
```

逻辑：

- 问题里有“第X条”；
- 且该 chunk 的 `clauseNo` 完全相等，或标题包含该字符串。

注意是 `equals`，未做归一化：

```text
问题：第八条
数据：第8条
→ fieldHit = false
```

而且 `fieldHit` 目前没有参与门禁判断，只是诊断字段。

### 3.4 domainConsistent / intentUnmatchable：领域词一致性

```java
private static final List<String> DOMAIN_TERMS = List.of(
        "进场", "挂牌", "评估", "决议", "成交", "转让", "处置", "担保", "租赁",
        "豁免", "批准", "备案", "有效期", "账面价值", "非公开协议", "重新评估",
        "交易机构", "产权交易", "竞价", "租金", "反担保");
```

```java
boolean hasDomain = false;
boolean domainMatched = false;
for (String d : DOMAIN_TERMS) {
    if (question != null && question.contains(d)) {
        hasDomain = true;
        if (content.contains(d) || heading.contains(d)) {
            domainMatched = true;
        }
    }
}
boolean domainConsistent = !hasDomain || domainMatched;
boolean intentUnmatchable = hasDomain && !domainMatched;
```

真值表：

| 问题含领域词 | chunk 含该词 | domainConsistent | intentUnmatchable |
|---|---|---|---|
| 否 | — | true | false |
| 是 | 是 | true | false |
| 是 | 否 | false | true |

业务含义：

> 用户问了“进场”，但这条 chunk 里连“进场”都没有 → 意图可能没被匹配上。

专业术语：

- **Domain Lexicon，领域词表**：人工维护的业务关键词集合；
- **Intent Match，意图匹配**：业务意图是否在文档中体现；
- **Hard-coded Lexicon，硬编码词表**：靠代码维护，不是模型学习。

局限：

- 词表只有 21 个词，覆盖不了整个政策领域；
- 只做子串匹配，不理解语义；
- 问题里有“转让”、chunk 里有“转让”就算一致，哪怕含义不同。

### 3.5 五个特征里，真正参与决策的只有三个

对照 `EvidenceGate`：

```java
boolean lowCoverage = f.coverage() < coverageThreshold;
boolean noPhrase = !f.phraseHit();
boolean intentUnmatchable = !props.isGateRequireIntentUnmatchable() || f.intentUnmatchable();
boolean lowRerank = rerankScore != null && rerankScore < props.getGateThreshold();
boolean trigger = lowCoverage && noPhrase && intentUnmatchable && lowRerank;
```

用到：

```text
coverage
phraseHit
intentUnmatchable
rerankScore
```

没用到：

```text
fieldHit
domainConsistent
```

所以：

> `fieldHit` 和 `domainConsistent` 目前只是写进 `SearchFeatures` 供观察，不改变任何结果。

---

## 4. Rerank：只精排前 15 条

### 4.1 前置条件

```java
if (!props.isRerankEnabled() || candidates.isEmpty()) return Map.of();
ModelProvider model = models.active(ModelTypes.RERANKER);
if (model == null) return Map.of();
String baseUrl = model.getBaseUrl() == null || model.getBaseUrl().isBlank()
        ? props.getRerankBaseUrl() : model.getBaseUrl();
if (baseUrl == null || baseUrl.isBlank()) return Map.of();
```

四个条件，任一不满足就返回空 Map，而不是零分。

这个区别非常重要：

```text
空 Map   → 所有 rerankScore 都是 null → 门禁永远不会触发
零分 Map → 门禁可能触发
```

### 4.2 只取前 15 条

```java
int k = Math.max(1, Math.min(props.getRerankTopK(), candidates.size()));
List<RrfFusion.Fused> top = candidates.subList(0, k);
```

默认 `rerank-top-k = 15`。

为什么只精排前 15：

| 原因 | 说明 |
|---|---|
| 延迟 | Cross-encoder 要逐条算 query-doc 对 |
| 收益递减 | 第 40 名翻到第 1 名的概率极低 |
| 最终只要 5 条 | `maxSources = 5`，精排 60 条是浪费 |

专业术语：

- **Rerank，精排/重排**：对粗排结果做更贵、更准的相关性打分；
- **Cross-encoder，交叉编码器**：query 与文档一起输入模型，精度高但慢；
- **Bi-encoder，双塔编码器**：分别编码再算相似度，快但粗；
- **Two-stage Retrieval，两阶段检索**：召回 + 精排。

### 4.3 送进模型的文本

```java
String content = r.content() == null ? "" : r.content();
if (content.length() > 1024) content = content.substring(0, 1024);
texts.add((r.heading() == null ? "" : r.heading() + "\n") + content);
```

拼装规则：

```text
heading + "\n" + content[0..1024]
```

边界：

- `heading` 为 null 时不加换行，直接拼正文；
- 正文截断到 1024 字符，超出部分看不到；
- 没有加政策标题、文号、条款号。

所以模型判断的是“这段正文像不像答案”，不是“这份政策对不对”。

专业术语：

- **Truncation，截断**：超长文本只保留前缀；
- **Input Budget，输入预算**：模型能接受的最大长度。

### 4.4 TEI `/rerank` 协议

```java
body.put("query", query == null ? "" : query);
ArrayNode arr = body.putArray("texts");
...
client.post().uri(url + "/rerank")
```

返回数组，每项：

```json
{ "index": 0, "score": 0.83 }
```

`index` 是输入 `texts` 的下标，不是 chunkId。

```java
for (RerankClient.Score s : scores) {
    if (s.index() >= 0 && s.index() < top.size()) {
        out.put(top.get(s.index()).chunkId(), s.score());
    }
}
```

这是“下标 → chunkId”的映射。

类注释提醒：

> score 是否落在 [0,1] 取决于模型与版本，接入前必须先用“测试连接”确认区间，再决定门禁绝对阈值。

即 `0.35` 不是通用常数，换模型可能完全失效。

### 4.5 失败回退

```java
} catch (RuntimeException e) {
    log.warn("rerank failed, fallback to fusion score: {}", e.getMessage());
    return Map.of();
}
```

失败时：

- 不抛异常；
- 返回空 Map；
- 排序退回融合分。

副作用：

> rerank 一挂，门禁同时失效。

---

## 5. 排序：rerank 优先，融合分兜底

```java
private Comparator<Scored> scoreOrder(Map<Long, Double> rerankScores) {
    return (a, b) -> {
        Double sa = rerankScores.get(a.fused.chunkId());
        Double sb = rerankScores.get(b.fused.chunkId());
        if (sa != null && sb != null) return Double.compare(sb, sa);
        if (sa != null) return -1;
        if (sb != null) return 1;
        int c = Double.compare(b.fused.score(), a.fused.score());
        return c != 0 ? c : Long.compare(a.row.id(), b.row.id());
    };
}
```

翻译：

```text
1. 两个都有 rerank 分 → 分高者前
2. 只有一个有 rerank 分 → 有的在前
3. 都没有 rerank 分 → RRF 分高者前
4. RRF 分也相同 → chunk id 小者前
```

结构性后果：

> 只要 rerank 成功，前 15 条永远排在后 45 条前面。

因为第 2 条规则是硬优先。所以：

- rerank 可以把第 15 名提到第 1 名；
- 但不能把第 1 名压到第 16 名之后（只能在前 15 内部重排）。

这叫 **partial reordering，局部重排**：

> 精排只在前 15 名这个窗口内改变顺序，窗口外不参与。

专业术语：

- **Reordering Window，重排窗口**：允许被重排的候选范围；
- **Stable Preference，稳定偏好**：有精排分的优先。

### 5.1 一个隐藏风险

如果 rerank 只返回部分结果（15 条只回 12 条），那 3 条就是 `null`，会被排到所有有分候选之后。

所以：

> “模型没打分”和“模型打了低分”在排序上等价于排到后面，但在门禁判断上完全不同。

门禁用 `null` 表示“无法判断”，用低分表示“判断为差”。

---

## 6. EvidenceGate：四个条件同时成立才拒答

### 6.1 设计意图

类注释：

```text
EvidenceGate：先以 shadow 跑（只记录 gate_reason，不拦截），看分布后再 on。
reject if coverage < 0.67
       and phrase_hit == false
       and intent_term_unmatchable == true
       and rerank_score < threshold
```

专业术语：

- **Evidence Gate，证据门禁**：生成答案前判断证据是否足够；
- **Shadow Mode，影子模式**：只判断不执行，用来收集分布；
- **Abstention，拒答**：证据不足时明确说“不知道”。

### 6.2 实际代码

```java
public Decision decide(SearchFeatures f, Double rerankScore) {
    String mode = props.normalizedGateMode();
    if ("off".equals(mode)) {
        return new Decision(false, "off", mode);
    }
    double coverageThreshold = 0.67;
    boolean lowCoverage = f.coverage() < coverageThreshold;
    boolean noPhrase = !f.phraseHit();
    boolean intentUnmatchable = !props.isGateRequireIntentUnmatchable() || f.intentUnmatchable();
    boolean lowRerank = rerankScore != null && rerankScore < props.getGateThreshold();
    boolean trigger = lowCoverage && noPhrase && intentUnmatchable && lowRerank;
```

逐条：

**条件 1：`coverage < 0.67`**

阈值硬编码在代码里，不是配置项。

也就是说，`gateThreshold` 改的是 rerank 阈值，不是覆盖率阈值。

**条件 2：`!phraseHit`**

即“连 4 个字都没连续对上”。

**条件 3：`intentUnmatchable`**

```java
!props.isGateRequireIntentUnmatchable() || f.intentUnmatchable()
```

注意写法：

- 配置 `gate-require-intent-unmatchable=false` 时，整个表达式恒为 `true`；
- 也就是这个条件被摘掉了，不是“要求为 false”。

默认 `true`，即必须真的意图不匹配。

**条件 4：`rerankScore < 0.35`**

```java
boolean lowRerank = rerankScore != null && rerankScore < props.getGateThreshold();
```

`!= null` 是整段最关键的保护。

### 6.3 四个条件是 AND

```java
boolean trigger = lowCoverage && noPhrase && intentUnmatchable && lowRerank;
```

含义：

> 任一条件不成立，就不拒答。

业务语言：

```text
1. 查询词覆盖率很低（< 67%）
2. 连 4 个连续字都对不上
3. 问题里的领域词在文档里一个都没出现
4. 精排模型也给了低分（< 0.35）
```

这是典型的 **conservative rejection，保守拒答**：

> 宁可答得不完美，也不轻易说“不知道”。

专业术语：

- **Precision/Recall Trade-off**：拒答提高精确率，降低召回；
- **False Rejection，误拒**：本可回答却拒答；
- **False Answer，误答**：本不该回答却回答了。

### 6.4 模式：off / shadow / on

```java
public String normalizedGateMode() {
    String g = gateMode == null ? "off" : gateMode.trim().toLowerCase();
    return "on".equals(g) || "shadow".equals(g) ? g : "off";
}
```

非法值一律归为 `off`，这是安全默认值。

| 模式 | trigger 成立时 | 返回 |
|---|---|---|
| `off` | 不计算 | `reject=false, reason="off"` |
| `shadow` | 记录日志 | `reject=false, reason="shadow:..."` |
| `on` | 真拦截 | `reject=true, reason="reject:..."` |

```java
if ("shadow".equals(mode)) {
    log.info("evidence gate shadow: would reject ({})", reason);
    return new Decision(false, "shadow:" + reason, mode);
}
log.info("evidence gate reject ({})", reason);
return new Decision(true, "reject:" + reason, mode);
```

所以：

> shadow 只记录，不拦截。线上看到 `shadow:` 前缀，说明“本来会拒答”，但用户仍然拿到了答案。

### 6.5 reason 的格式

```java
String reason = "coverage=" + fmt(f.coverage())
        + ",phrase=" + f.phraseHit()
        + ",intentUnmatchable=" + f.intentUnmatchable()
        + ",rerank=" + (rerankScore == null ? "null" : fmt(rerankScore));
```

示例：

```text
coverage=0.400,phrase=false,intentUnmatchable=true,rerank=0.210
```

字段名是英文，值保留三位小数。

### 6.6 门禁只看第 1 条

```java
scored.sort(scoreOrder(rerankScores));

String gateReason = "off";
if (!scored.isEmpty()) {
    Scored head = scored.get(0);
    EvidenceGate.Decision d = gate.decide(head.features, head.rerankScore);
```

最容易被误解的一点：

> 门禁不是逐条过滤候选，而是只检查排序后的第一名。

也就是说：

- 第 1 名证据不足 → 整次召回拒答；
- 第 1 名证据充分 → 后面 59 条无论多差都放行；
- 第 1 名被拒后，不会尝试第 2 名。

专业术语：

- **Head-only Gating，仅头部门禁**：只看 top-1；
- **All-or-nothing，全有或全无**：拒答是请求级的。

设计假设：

> 如果最好的那条都不够格，那这次问题大概真的没有依据。

它保守，但会误伤“第一名是噪声、第二名才是答案”的情况。

### 6.7 拒答之后发生什么

```java
if (d.reject()) {
    return new HybridResult(List.of(), libraryCount, policyIds.size(), fused.size(),
            modeName(rerankScores.size(), true, true), 0.0, d.reason());
}
```

返回空 hits、`topScore=0.0`。

`ChatService` 看到 `sources.isEmpty()`：

```java
if (sources.isEmpty()) {
    mode = "no-hit";
    answer = NO_HIT_ANSWER;
}
```

对用户来说，门禁拒答和真的没检索到表现一样：

```text
mode = "no-hit"
answer = 固定拒答文案
不调用 LLM
```

区别只在内部字段 `gateReason`。这也是调试入口的用途：

```java
out.put("retrievalMode", r.retrievalMode());
out.put("gateReason", r.gateReason());
```

### 6.8 一个模式命名的细节

```java
String mode = modeName(reranked ? 1 : 0, reranked,
        !"off".equals(gateReason) && gateReason != null);
```

`gateReason` 只要不是 `"off"`，就会追加 `:gate`。

而 `shadow` 模式下，即使没有触发拒答，`gateReason` 也是：

```text
coverage=0.800,phrase=true,intentUnmatchable=false,rerank=0.910
```

它不等于 `"off"`。

所以：

> 默认 `gate-mode=shadow` 时，几乎所有 hybrid 请求的 `retrievalMode` 都带 `:gate` 后缀，哪怕门禁根本没触发。

只有 `gate-mode=off` 时才显示 `hybrid:rrf:rerank`。

不是功能错误，但看日志时容易误判。

---

## 7. hybrid 与 legacy 的拒答机制完全不同

两条独立链路，不能混着理解。

### 7.1 hybrid

```text
拒答条件 = EvidenceGate
阈值来源 = gate-threshold（rerank 分）+ 硬编码 0.67（覆盖率）
是否使用 ChatProperties.minScore = 否
```

### 7.2 legacy

```java
if (ranked.isEmpty() || topScore < props.getMinScore()) {
    return RecallResult.rejected(...);
}
```

```java
/** 拒答阈值：topScore 低于该值不调用 LLM。 */
private double minScore = 2.0;
```

即：

> `minScore = 2.0` 只作用于 legacy 链路。

hybrid 链路完全不读这个值。

### 7.3 对比表

| 维度 | legacy | hybrid |
|---|---|---|
| 拒答依据 | `topScore < 2.0` | `EvidenceGate` 四条件 |
| 分数来源 | 词命中加权分 | RRF / rerank |
| 是否依赖 rerank | 否 | 是（否则门禁失效） |
| 默认是否拦截 | 是 | 默认 shadow，不拦截 |
| 候选级过滤 | 无 | 无（只查 top-1） |
| 失败回退 | — | hybrid 异常回退 legacy |

### 7.4 一个容易踩的坑

把 `SEARCH_MODE` 从 hybrid 改回 legacy，会同时改变：

- 召回源（legacy 查 `policy_qa`，hybrid 不查）；
- 排序方式；
- 拒答机制（`2.0` 阈值 + 门禁消失）。

所以：

> “改个模式对比效果”实际上同时改了三件事。

做 A/B 时必须意识到三者一起变。

---

## 8. 两个真实边界（必须记住）

### 8.1 rerank 失败 → 门禁永不触发

```java
boolean lowRerank = rerankScore != null && rerankScore < props.getGateThreshold();
```

`rerankScore == null` 时 `lowRerank = false`，`trigger` 必然 `false`。

什么时候会是 `null`：

| 场景 | 结果 |
|---|---|
| `rerank-enabled=false` | 空 Map |
| 没有启用的 RERANKER 模型 | 空 Map |
| baseUrl 为空 | 空 Map |
| TEI 超时 / 报错 | 空 Map |
| 模型返回里没有该 index | 该条为 null |

结论：

> rerank 一挂，EvidenceGate 就退化成完全不起作用。

表面上系统“仍然能答”，实际是“门禁静默失效”。

需要监控：`gateReason` 里出现 `rerank=null` 就说明精排没生效。

### 8.2 hybrid 不使用 `minScore = 2.0`

再强调一次：

```java
// 这两行在 legacy 分支里
if (ranked.isEmpty() || topScore < props.getMinScore()) {
```

hybrid 分支没有任何 `minScore` 判断。

hybrid 返回的 `topScore` 是：

```java
double score = s.rerankScore != null ? s.rerankScore : s.fused.score();
```

RRF 分通常在 `0.01 ~ 0.05` 量级，远小于 2.0。

所以：

> 把 legacy 的 `2.0` 套到 hybrid 上理解，会得出“hybrid 应该全拒答”的错误结论。

两套分数量纲不同，阈值不能互借。

---

## 9. 走一遍完整例子

问题：

```text
资产转让在什么情况下可以不进场交易？
```

### 前置

```text
topK = 60
rrfK = 60
rerankTopK = 15
maxSources = 5
gateMode = shadow
gateThreshold = 0.35
```

### 融合

```text
chunk 501：structured 2, lexical 1, semantic 4
  = 1/62 + 1/61 + 1/64
  = 0.016129 + 0.016393 + 0.015625
  = 0.048147

chunk 517：lexical 3, semantic 2
  = 1/63 + 1/62
  = 0.015873 + 0.016129
  = 0.032002

chunk 503：semantic 1
  = 1/61
  = 0.016393
```

排序：

```text
501 → 517 → 503
```

517 没被结构通道命中，但两路中等名次，仍压过只有语义第 1 的 503。

### 特征（假设 501）

```text
terms = 资产 转让 情况 进场 交易
content 命中：资产 转让 进场 交易（未命中“情况”）
coverage = 4/5 = 0.800
phraseHit = true（四字片段命中）
fieldHit = false（问题里没有“第X条”）
domainConsistent = true（“进场”在正文里）
intentUnmatchable = false
```

### Rerank

```text
501 → 0.91
517 → 0.62
503 → 0.21
```

### 排序

```text
501 (0.91) → 517 (0.62) → 503 (0.21)
```

### 门禁（只看 501）

```text
lowCoverage = 0.800 < 0.67 ? false
→ trigger = false
reason = "coverage=0.800,phrase=true,intentUnmatchable=false,rerank=0.910"
```

不拒答。

`retrievalMode`：

```text
hybrid:rrf:rerank:gate
```

其中 `:gate` 只是因 `gateReason != "off"`，不是真的拦截。

### 反例

问题：

```text
员工宿舍空调坏了找谁修？
```

```text
terms = 员工 宿舍 空调 维修 ...
chunk 命中：员工
coverage = 1/6 ≈ 0.167
phraseHit = false（没有 4 字连续命中）
domain 词表里没有“空调” → hasDomain = false → intentUnmatchable = false
```

有意思的结果：

> 因为领域词表里没有“空调”，`intentUnmatchable = false`，门禁反而不会触发。

这正是硬编码词表的边界：

- 覆盖到的领域词，能帮助识别“意图不匹配”；
- 没覆盖的，门禁看不见。

改成：

```text
员工宿舍进场挂牌怎么处理？
```

```text
hasDomain = true（进场、挂牌）
content 都不含 → intentUnmatchable = true
coverage ≈ 0.2 → lowCoverage = true
phraseHit = false
rerank = 0.18 < 0.35
→ trigger = true
```

shadow 模式：

```text
日志：evidence gate shadow: would reject (coverage=0.200,phrase=false,intentUnmatchable=true,rerank=0.180)
结果：仍然返回 501 等命中，原因字段为 "shadow:..."
```

改成 `on`：

```text
hits = []
topScore = 0.0
gateReason = "reject:coverage=0.200,..."
ChatService → mode="no-hit" → NO_HIT_ANSWER
```

---

## 10. 常见故障对照表

| 现象 | 可能原因 |
|---|---|
| 该拒答的没拒答 | `gate-mode=shadow` 或 `off`；rerank 挂了导致 `rerank=null` |
| 不该拒答的拒答了 | coverage 阈值硬编码 0.67 偏严；短语命中失效 |
| `retrievalMode` 总带 `:gate` | shadow 模式下 reason 不为 `"off"` |
| rerank 完全没效果 | 没有启用的 RERANKER 模型 / baseUrl 为空 / TEI 不通 |
| rerank 只影响前几名 | 设计如此，只精排前 15 |
| 第 16 名永远上不来 | 精排窗口只有 15 条 |
| 门禁拦截了但用户看不到原因 | `ChatService` 只回 `NO_HIT_ANSWER`，原因在 `gateReason` |
| 第一名很差但没被拦 | 门禁只看 top-1；或该条 `rerankScore` 为 null |
| 换 rerank 模型后门禁全乱 | 分数区间不同，0.35 不再适用 |
| `coverage` 看着很高但仍不相关 | 覆盖率只看词面，不懂语义 |

---

## 11. 本讲术语汇总

| 术语 | 解释 |
|---|---|
| RRF | 倒数排名融合，只比名次 |
| k 常数 | RRF 平滑项，默认 60 |
| Rank Fusion | 排名融合 |
| Scale-free | 无量纲，不受分数尺度影响 |
| Consensus | 多路共识 |
| bestRaw | 各通道原始分最大值 |
| Rerank | 精排，用更贵的模型重排 |
| Cross-encoder | query 与文档联合编码 |
| Bi-encoder | 分别编码再算相似度 |
| Two-stage Retrieval | 召回 + 精排 |
| Reordering Window | 允许重排的候选窗口 |
| Partial Reordering | 局部重排 |
| Coverage | 查询词覆盖率 |
| Phrase Match | 连续短语命中 |
| N-gram | 连续 n 字符片段 |
| Compaction | 去标点压缩 |
| Domain Lexicon | 领域词表 |
| Intent Match | 意图是否在文档中体现 |
| Evidence Gate | 证据门禁 |
| Shadow Mode | 只记录不执行的观察模式 |
| Abstention | 拒答 |
| False Rejection | 误拒 |
| False Answer | 误答 |
| Trusted Boundary | 可信边界 |
| Graceful Degradation | 优雅降级 |
| Stable Sort | 稳定排序，同分保持插入顺序 |

---

## 12. 本讲最重要的三句话

1. **RRF 只用名次不用分数，所以“三路都排中等”一定赢过“一路排第一”。**
2. **Rerank 只精排前 15 条，成功时前 15 条一定排在后 45 条之前；rerank 一挂，EvidenceGate 同时失效。**
3. **EvidenceGate 是四个条件的 AND，只检查排序后的第 1 条，默认 shadow 只记录不拦截；hybrid 不使用 legacy 的 `minScore=2.0`。**

---

## 落盘校验要点

- 代码位置：`agent-module/.../retrieval/HybridRecallService.java`、`RrfFusion.java`、`FeatureCalculator.java`、`EvidenceGate.java`、`llm-module/.../RerankClient.java`
- 配置位置：`policy-module/.../search/SearchProperties.java`、`app/src/main/resources/application.yml`
- 调试入口：`GET /api/search/explain?q=...`，返回 `retrievalMode`、`gateReason`、`topScore`、`hits`
