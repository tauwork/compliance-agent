# Phase 1 · profile holdout 对比（18/19）

> 18 holdout、19 reference，均不进 Phase 1 门禁。
> 只比较结构，不比较语义。

## 1. 汇总

| 政策 | profile | 节点 | ITEM | SUBITEM | PARAGRAPH | 数字括号项 |
|---|---|---:|---:|---:|---:|---|
| 18 | lease-default | 42 | 14 | 13 | 15 | — |
| 18 | lease-numeric-paren | 43 | 20 | 14 | 9 | （1）、（2）、（1）、（2）、（3）、（4）、（6） |
| 19 | lease-default | 24 | 16 | 0 | 8 | — |
| 19 | lease-numeric-paren | 24 | 16 | 0 | 8 | — |

## 2. 判读

- 18 默认 profile 识别数字括号项：0 个；
- 18 数字括号 profile 识别数字括号项：7 个；
- 18 节点数：默认 42，数字括号 43；
- 19 节点数：默认 24，数字括号 24；

结论：

- 18 的差异只来自 profile，不需要改 Java；
- 19 不含数字括号，两种 profile 结果应一致；若不一致，说明 profile 优先级或正则有问题；
- 18/19 的 holdout 金标也是默认 profile 生成，不能直接当数字括号 profile 的独立金标；
  要得到 18 的独立指标，需要按数字括号体例重新人工标注。
