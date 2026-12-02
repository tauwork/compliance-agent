# 预审 Skill 使用说明

这个仓库内置了一个 WorkBuddy 项目级 skill（`.workbuddy/skills/precheck/`），可以让你用自然语言向合规服务提交申报单、执行前置预审，并拿到红黄绿结论、命中规则和整改建议。

## 它能做什么

- 提交三类申报并预审：**资产处置**（`asset`）、**对外担保**（`guarantee`）、**资产租赁**（`lease`）
- 两种填写方式：**对话模式**（用大白话描述，助手抽取字段）或**表单模式**（说「用表单/填表」，弹出结构化表单填写）
- 查询当前已发布规则、某申报单的预审意见单、驾驶舱统计

它不做政策拆解、规则发布、风险归因、工单流转；也不做真实的业务审批。

### 用表单提交

在对话里直接说「用表单做资产处置预审」「给我一张担保预审表」之类的话，会弹出对应场景的交互表单：字段带校验、底部有确认勾选（**不勾选无法提交**），填好勾选后点提交，数据自动进入预审流程。表格里的担保余额比例填百分数（如 62），skill 会换算成后端需要的 0.62。全程复用同一套规则与脚本，结论和对话模式一致。

## 部署服务

skill 调用的是本仓库的后端服务（默认 `http://127.0.0.1:8080`）。先启动它：

```bash
docker compose up -d --build
```

需要 Docker。首次启动会构建 Java 应用并初始化 MySQL，等 `pcm-app` 和 `pcm-mysql` 都健康后再继续。可以用下面的命令确认：

```bash
curl http://127.0.0.1:8080/api/stats/overview
```

> 本机 3306 端口若已被占用，可参考 `.workbuddy/docker-compose.local.yml` 把 MySQL 宿主端口改到 3307，然后用
> `docker compose -f docker-compose.yml -f .workbuddy/docker-compose.local.yml up -d --build` 启动。

## 配置服务地址

skill 按以下顺序确定服务地址（第一个生效的为准）：

1. **环境变量** `PCM_API_BASE_URL`，例如 `http://192.168.1.10:8080`
2. **配置文件** `.workbuddy/pcm-config.json`
3. **默认值** `http://127.0.0.1:8080`

如果用配置文件，复制模板后按需修改：

```bash
cp .workbuddy/skills/precheck/config.example.json .workbuddy/pcm-config.json
```

```json
{ "base_url": "http://127.0.0.1:8080" }
```

`pcm-config.json` 已在 `.gitignore` 中，个人地址不会进仓库。

## 在 WorkBuddy 中启用

1. 用 WorkBuddy 打开这个仓库目录。
2. 项目级 skill 位于 `.workbuddy/skills/precheck/`，随仓库分发，无需单独安装。
3. 如果技能列表里没出现 `precheck`，重开会话或刷新技能列表后再试。

直接在对话里提需求即可触发，例如：

- 「帮我预审一份资产处置：福田某办公楼，账面 680 万、评估 720 万，2025-08-20 评估，非公开协议转让，无豁免，没有决议编号，挂牌价 650 万。」
- 「预审一笔对外担保：被担保方某某科技，担保额 800 万，余额占净资产 62%，未评级，非控股子企业，未落实反担保，无决议编号。」
- 「有个商铺租赁要预审：协议定价，租期 84 个月，租金 2.8 万/月，市场参考 4.2 万/月，到期续签，无决议编号。」

skill 会先把待提交的字段展示给你确认，**确认后才会真正提交**。

## 带引导词的专家（可选，推荐）

项目级 skill 需要你自己开口描述需求。如果希望**召唤后自动带出引导词**、直接用大白话开始，可以额外安装配套的「合规预审顾问」专家——它是薄专家，人设很薄，实际能力来自上面那个 `precheck` skill（已内嵌在专家包里），内容和命令行完全一致。

安装步骤：

1. 解压仓库 `dist/pcm-precheck-advisor.zip`，得到 `pcm-precheck-advisor/` 目录。
2. 把该目录复制到专家目录：
   - Windows：`C:\Users\<你的用户名>\.workbuddy\plugins\marketplaces\my-experts\plugins\`
   - macOS / Linux：`~/.workbuddy/plugins/marketplaces/my-experts/plugins/`
3. 在 WorkBuddy 的「专家 → 我的专家」里刷新，即可看到「合规预审顾问」。新开一个会话让它加载生效。

召唤后会自动带出三条引导词，点任一条**直接弹出对应场景的交互表单**（无需再描述业务）：

- 用表单做一笔资产处置预审
- 用表单预审一笔对外担保
- 用表单预审一份资产租赁

表单填好、勾选确认并提交后，专家会执行预审并解释结论。专家不强制表单——如果你不用引导词、改用自然语言描述业务，它仍会用对话模式跟你聊。

**skill 和专家二选一即可**：只想要能力、追求 clone 即用，用上面的项目级 skill（说「用表单」也能弹表单）；想要引导词、一点就开对应表单，再装专家。两者调用的是同一份脚本和规则，结论一致。专家包不随 git 自动安装，所以需要上面这一步手动导入。当前版本 `1.1.0`；老用户升级时解压新包覆盖旧目录后，记得新开会话。

## 也可以直接用命令行

不想走对话时，可直接调用脚本：

```bash
# 探测服务
python .workbuddy/skills/precheck/scripts/pcm_client.py probe

# 查已发布规则
python .workbuddy/skills/precheck/scripts/pcm_client.py rules --scenario asset

# 提交预审（把 JSON 写到 UTF-8 文件，用 @ 传入）
python .workbuddy/skills/precheck/scripts/pcm_client.py submit \
  --scenario asset --json @payload.json

# 查意见单
python .workbuddy/skills/precheck/scripts/pcm_client.py opinion \
  --scenario asset --declaration-id 16

# 本地生成建议修正稿（不写库，输入为原始 payload 与 submit 输出）
python .workbuddy/skills/precheck/scripts/pcm_client.py revise \
  --scenario asset --json @payload.json --hits @submit-result.json

# 统计
python .workbuddy/skills/precheck/scripts/pcm_client.py stats
```

`submit` 的输出除了结论和命中规则，还带一个 `revision` 字段：

- `changes`：逐项建议修正——字段、原值、建议值、依据哪条规则
- `revised`：回填后的完整申报 JSON，可直接作为下一次 `submit` 的输入重提

这就是页面上的"建议修正后的内容"和"回填到申报单"在对话里的等价能力。修正稿按规则机械生成，决策要件仍是占位，不替代人工决策。

## 常见问题

**服务连不上**：先跑 `probe`。确认容器在跑（`docker ps --filter name=pcm`）、地址端口正确。改过端口要同步改 `PCM_API_BASE_URL` 或配置文件。

**提交返回 400 / 中文乱码**：用 `@文件` 传 JSON，确保文件是 UTF-8 编码；不要在命令行里直接拼中文到 `-d`。

**为什么同样的数据第一次 RED、第二次 PASS**：预审判定本身无状态，同样数据永远同样结论。前端页面的「回填到申报单」会按命中规则反向改写字段（如把处置方式改成进场挂牌、评估日改成今天），第二次提交的是改后的数据。skill 不做这种自动改写，只会按你确认的数据提交。

**红色是不是被拦截了**：不是。红色意见不阻断提交，但服务会生成风险事件并计入统计。

## 注意

- 库里的政策、主体、编号都是演示数据，全部虚构。
- 每次提交都会写入数据库并产生哈希链留痕，请勿用于真实业务决策或反复测试。
- 服务目前没有鉴权，不要暴露到不可信网络。
