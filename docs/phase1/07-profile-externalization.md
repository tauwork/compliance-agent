# Phase 1 · B：parser profile 外置

> 目标：回答“这是不是另一种文本定制化”。
> 判断标准：新文档只改配置就能跑，不是定制化；必须改 Java 才是。

---

## 1. 之前的问题

初始 Phase 1 解析器把编号体例写死在 Java：

```java
SECTION = （[一二三四五六七八九十]{1,3}）
NUMBER  = \d{1,2}[.、]
```

这意味着：

- 遇到 `（1）`、`①`、`第一项` 要改 Java；
- 每来一种新体例就多一次代码改动；
- 最终会变成“另一种文本定制化”。

---

## 2. 现在的结构

```text
parser-profiles.yml
  ├─ lease-default        中文括号项 + 数字目
  ├─ lease-numeric-paren  数字括号项（1）（2）
  ├─ lease-circled        圆圈数字目 ①②
  ├─ lease-article-item   第X项
  └─ lease-combined       组合体例
        │
        ▼
ParserProfileRegistry（启动时加载，同名覆盖内置）
        │
        ▼
LeaseStructureParser（只读 profile，不写死体例）
```

文件位置：`policy-module/src/main/resources/parser-profiles.yml`

选择方式：

```yaml
app:
  structure:
    parser:
      default-profile: lease-default
      profiles-file: classpath:parser-profiles.yml
```

或接口参数：

```http
GET /api/policies/18/structure/shadow?profile=lease-numeric-paren
```

---

## 3. 新增一种体例

只改 YAML，不改 Java：

```yaml
profiles:
  - code: lease-roman
    name: 罗马数字项
    family: lease
    version: "1"
    itemRules:
      - type: ITEM
        regex: '^\s*(（(?<num>[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ]{1,3})）)\s*'
        numGroup: num
        markerStyle: literal
    subItemRules: []
    itemReferenceRegexes:
      - '(（(?<num>[ⅠⅡⅢⅣⅤⅥⅦⅧⅨⅩ]{1,3})）)'
    articleReferenceRegexes:
      - '第([一二三四五六七八九十百零]{1,8})条'
    provisoRegexes:
      - '(但是?|除[^。；;]{0,40}外)'
    sentenceEndChars: '。；;！？'
```

注意：罗马数字的 `marker_seq` 需要扩展 `parseSeq`；这是编号数字语义，不是结构规则。当前 `parseSeq` 只支持中文、阿拉伯、圆圈数字。

---

## 4. 用 18/19 验证泛化

18 是 holdout，19 是 reference，都不进 Phase 1 门禁。

18 的原文使用 `（1）（2）（3）…` 数字括号项：

- `lease-default` 不认识 `（1）`，会把它当普通段落/续行；
- `lease-numeric-paren` 认识 `（1）`，切成 ITEM；
- 两次运行之间**没有改 Java**。

验证命令：

```bash
# 默认 profile
docker run --rm -v "${PWD}:/build" -w /build maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=ShadowExportTest" "-Dsurefire.failIfNoSpecifiedTests=false" \
  "-Dphase1.shadow.export=true" test

# 数字括号 profile
docker run --rm -v "${PWD}:/build" -w /build maven:3.9-eclipse-temurin-21 \
  mvn -q -pl policy-module -am \
  "-Dtest=ShadowExportTest" "-Dsurefire.failIfNoSpecifiedTests=false" \
  "-Dphase1.shadow.export=true" "-Dphase1.shadow.profile=lease-numeric-paren" test
```

输出分别在：

- `docs/phase1/shadow/annotations-18-shadow.jsonl`
- `docs/phase1/shadow/lease-numeric-paren/annotations-18-shadow.jsonl`

对比结果（`09-profile-holdout.md`）：

| 政策 | profile | 节点 | ITEM | SUBITEM | PARAGRAPH | 数字括号项 |
|---|---|---:|---:|---:|---:|---|
| 18 | lease-default | 42 | 14 | 13 | 15 | 0 |
| 18 | lease-numeric-paren | 43 | 20 | 14 | 9 | 7 |
| 19 | lease-default | 24 | 16 | 0 | 8 | 0 |
| 19 | lease-numeric-paren | 24 | 16 | 0 | 8 | 0 |

18 的差异只来自 profile；19 两种 profile 完全一致，说明换 profile 不会误伤不含该体例的文档。

---

## 5. 边界

profile 外置解决的是“编号体例/引用/但书/句末标点”的差异，不解决：

- 复杂版面（多栏、表格、页眉页脚）；
- OCR 错字导致的编号缺失；
- 条款标题与正文的语义区分；
- 跨条引用解析；
- 角色 / norm / 规则。

所以它是“租赁文档族的共享结构引擎”，不是通用文档解析器；新文档仍要走 runbook：选 profile → 跑 shadow → 低置信度人审 → 通过才发布。
