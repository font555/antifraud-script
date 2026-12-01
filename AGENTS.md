# AGENTS.md

> 给所有协作者（人 + AI）的规则。动手前先读完这份。

## 一、项目一句话

中职生反诈剧本杀 Android App：真实案件改编 → 分支选择 → 损失账本 → 逐节点复盘 → 来源可点开。
赛事：世界职业院校技能大赛 · 新一代信息技术赛道 · 中职组。

## 二、通用规则（换项目也能用）

1. 改动前先看 `README.md` 的 KPI，确认这次改动服务哪条 KPI。
2. 小步提交，commit message 用 `feat:` / `fix:` / `docs:` / `chore:` 开头。
3. 提交前必须能编译（`assembleDebug` 通过）。
4. 任何"看起来能跑"的结论，都要有一次真机或模拟器的实际验证。
5. 材料里的数字只认 `python3 tools/gen_stats.py` 的口径；改完文档跑一次 `--check`，加/改剧本后跑 `python3 tools/gen_sources.py` 重新生成 `docs/sources.md`。
6. 图片、字体、压缩包等二进制文件提交前确认文件头正常：`gen_stats.py --check` 会检查魔数，`--fix-binaries` 可还原被误存成 base64 文本的文件（v6.1 公开仓库曾坏过 43 个）。

## 三、本项目围栏（不可违反）

### 代码
- 只做 **Android 原生 Java**，不引 Kotlin、不引第三方库（现在依赖是 0，保持它）。
- Java 类规模（v6.1）：44 个类 / 约 1.35 万行。新增类必须在提交说明里写理由；单文件建议不超过 400 行，改动超过 500 行的文件（ChatActivity / ScriptsTabView / CarouselView 等）时，优先抽方法或拆分，不要继续加长。
- 不联网、不申请权限、不收集任何个人信息。
- 每次改完跑一次 `assembleDebug`；改剧本不用动 Java。

### 内容
- 案例只能来自 `docs/sources.md` 里已核验的条目；**不许编造链接、日期、金额、人名**。
- 缺来源的剧情，节点里标 `TODO`，不许自己补。
- 人物写"王同学/某学生"，平台名一律虚构，界面不出现真实商标。
- 话术只保留"识别点"，不写真实收款账号、二维码、网址、完整可操作流程。
- 金额改动必须能在原文里对上，改完更新 `docs/sources.md`。

### 合规
- 不出现警徽、公安 Logo，不写"与公安/反诈中心合作"。
- 结尾必须有声明页：教学演示、非官方、案例据公开报道改编。
- 字体用系统默认，图片自制或开源，不整段搬运新闻原文。
- 特例：界面像素字体为 **Fusion Pixel Font（MIT）**，已随仓库附带 LICENSE，不得替换为未授权字体；书本、图标全部用 Canvas 手绘，不引入第三方图片。

### 过程
- 每天至少一次 commit；演示前 3 天冻结版本，只修崩溃。
- 演示分支不许在冻结期改。

## 四、剧本 JSON 协议（改内容看这里）

```json
{
  "id": "game-account",
  "title": "标题",
  "scamType": "骗局类型",
  "category": "game",
  "minutes": "6-8",
  "intro": "一句话简介",
  "startNode": "n1",
  "stageCount": 5,
  "referenceLoss": 50400,
  "referenceNote": "真实案件一句话说明（含来源与日期）",
  "sources": [ { "name": "", "publisher": "", "date": "", "url": "", "usedIn": "", "note": "" } ],
  "nodes": {
    "n1": {
      "speaker": "卖家",
      "stage": 1,
      "stageName": "诱饵",
      "messages": ["对方说的话"],
      "isEnd": false,
      "options": [
        { "text": "选项文案", "next": "n2", "risk": "high", "tag": "风险标签", "cost": 300, "feedback": "为什么危险 + 正确做法" }
      ]
    }
  }
}
```

硬规则（`tools/validate_script.py` 会自动检查）：
- 每个非结束节点 ≥2 个选项，其中至少 1 个 `high`。
- `next` 必须指向存在的节点；`isEnd=true` 的节点 `options` 为空。
- 每个选项必须有 `risk` / `tag` / `feedback`；`feedback` 要写清"为什么危险 + 正确做法"。
- 所有节点必须能从 `startNode` 走到，不许有孤岛。
- 从开局到任意结局 **至少 3 步**；开局就识破的那条"安全线"必须写满（≥5 步），**不允许一步通关**。

## 五、分工

| 人 | 负责 |
|---|---|
| A | 产品与内容：剧本、来源核验、前后测数据、校验脚本 |
| B | 实现与测试：跑通、真机测试、打包、演示机 |
| C | 材料：PPT、演示视频、作品说明书 |
| D | 答辩：主讲、现场演示、情境演出 |
