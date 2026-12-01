# -*- coding: utf-8 -*-
"""生成《反诈剧本杀 · 过程记录册》：Markdown + Word 两个版本。

数据来源：真实 git 提交记录 + 真实 Release + 真实测试截图，不编造。
只写「有据可查」的内容：
    - 提交记录来自 git log（脚本实时读取，不是抄的）
    - 版本发布、缺陷修复来自真实 Release 与回归测试
    - 截图来自演示机实际运行
    —— 任何还没有实测的数据一律写【待实测】，不用估算值代替。
"""
import os  # 标准库：os 拼路径、subprocess 调 git、datetime 留作日期工具
import re  # 去掉 commit 说明的 feat:/fix(ui): 前缀
import sys  # 把 tools/ 加进 import 路径，复用 gen_stats 的数据口径
import subprocess  # python-docx：第三方依赖，需要 pip install python-docx
from datetime import datetime  # 分节符（本册暂未使用，保留给以后分栏/换页用）
  # 表格对齐方式
from docx import Document  # 段落对齐与分页符
from docx.enum.section import WD_SECTION  # Word 底层 XML 命名空间，用于设置中文字体
from docx.enum.table import WD_TABLE_ALIGNMENT  # 厘米 / 磅 / 颜色
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))  # 项目根目录（本文件在 tools/ 下）
sys.path.insert(0, os.path.join(ROOT, "tools"))  # 让下面的 import gen_stats 能生效
import gen_stats  # noqa: E402  数据口径唯一事实源：剧本/节点/来源/代码规模的数字都从这里算
LOGS = os.path.join(ROOT, "logs")  # 截图主目录
ART = os.path.join(ROOT, "artifacts")  # 备份素材目录（logs 里找不到图时来这儿找）
OUT_MD = os.path.join(ROOT, "docs", "过程记录册.md")  # 输出的 Markdown
OUT_DOCX = os.path.join(ROOT, "docs", "过程记录册.docx")  # 输出的 Word

INK = RGBColor(0x2B, 0x1D, 0x12)  # 正文墨色（深棕）
BRAND = RGBColor(0xB5, 0x35, 0x18)  # 品牌色（砖红），用于标题与强调
GREY = RGBColor(0x6B, 0x52, 0x33)  # 次要文字（灰棕），用于说明与页脚

# ---------------------------------------------------------------- 静态素材
# 下面两张表是「人工整理 + 逐条核对」出来的过程材料，改的时候要同步改 docs/ 里的文档。
#   BUGS : 缺陷发现与修复记录（现象 → 原因 → 修复 → 验证）
#
# 其余数据不再手抄，全部由仓库算出来（见文件后面 build_timeline / build_releases / build_stats）：
#   TIMELINE : 开发时间线（取每个版本的关键提交，文案直接用 commit 说明）
#   RELEASES : 版本发布记录（git 标签 + RELEASE_ASSETS 里的真实附件体积）
#   STATS    : 作品关键指标（调用 tools/gen_stats.py，和 README/答辩稿同一口径）

# RELEASE_ASSETS：每个 GitHub Release 的 APK 实际体积（MB），来自仓库 Releases 页，
# 2026-11-28 核对；发新版本后把新版本补进来，没登记的标签体积显示「—」。
RELEASE_ASSETS = {
    "v2.0": "2.54", "v2.1": "2.54", "v2.2": "2.54", "v2.3": "2.55",
    "v3.0": "2.61", "v3.1": "2.61", "v3.2": "2.61",
    "v4.3": "2.86", "v4.4": "2.81", "v4.5": "2.78", "v4.6": "2.78",
    "v4.7": "2.78", "v4.8": "2.78", "v4.9": "2.78",
    "v5.0": "2.79", "v5.1": "2.76", "v5.2": "2.73", "v5.3": "2.73",
    "v5.4": "2.73", "v5.5": "2.75", "v5.6": "2.85", "v5.7": "2.75",
    "v5.9": "2.76", "v6.0": "2.76", "v6.1": "2.76",
}

# 开发时间线要展示的关键提交（按时间顺序）；文案取自 commit，不手写。
MILESTONES = [
    "2e6c3f2", "2962e31", "a5deb7e", "d45a253", "199c744", "658a52d",
    "2db9b30", "66b7bb6", "900d85e", "a878755", "098f4ef", "bab5980",
    "f044093", "2985c7b", "6a7cfbe", "52243a3", "23a58d1", "6dafd64",
]

# SHOTS : 关键界面截图清单（文件名 + 一句话说明），文件放在 logs/ 或 artifacts/ 下

BUGS = [
    ("B1", "新手引导卡死：整屏变暗、说明卡不显示、点哪都没反应", "说明卡只按目标控件定位；目标在屏幕外时卡片跑到屏幕外；遮罩拦截触摸且无兜底", "目标自动滚动进可视区；卡片位置夹在屏幕内；点遮罩任意处=下一步；固定底部「跳过引导」；1.6 秒超时自动结束；返回键关闭", "模拟器实测 4 步可完成、可跳过、重启不再弹"),
    ("B2", "超大字号下聊天页顶栏溢出：标题截断、与「已损失」重叠", "顶栏为固定单行布局，1.55 倍字号装不下", "标题两档收缩 + 单行省略；副标题只留「第 N 幕 / 共 M 幕」；右侧账本区最小宽度 76dp", "超大字号截图验证：标题完整、不重叠"),
    ("B3", "昵称 1 个字也能注册（提示写的是 2–8 个字）", "只校验了非空", "按字符数校验 2–8 字，超限抖动提示并拦截", "输入「1」被拦下，停留在注册页"),
    ("B4", "用户反馈「首页不显示损失」", "排查未复现；实为新手引导遮罩挡住界面的误判", "首页刷新时写运行日志，便于以后定位", "通关后返回首页正确显示「已读 1 本 · 损失 ¥20,000」"),
    ("B5", "复盘页标题疑似误判「你在中途停下来了」", "实为剧本中一个正常结局的标题（中途止损结局）", "改为传真实到达的结局节点；无结局时兜底「你走完了这段剧本」", "复盘页显示真实结局标题"),
    ("B6", "从剧本工坊返回书架时整屏重播入场动画", "数量变化即重建书架并触发动画", "重建时不播放入场动画", "仅重铺、不闪烁"),
    ("B7", "导入剧本 id 与内置剧本相同时会顶掉内置剧本", "用户剧本优先加载，同 id 覆盖", "导入时自动改名为 `<id>-user` / `-user2`", "内置剧本不再被覆盖"),
    ("B8", "引导期间切页/重建可能残留遮罩", "引导状态只在内存变量", "遮罩固定可跳过 + 超时自退 + 结束即移除", "极端情况下也能退出"),
    ("B9", "桌面小组件数据最长 30 分钟才刷新", "Android 小组件系统刷新周期下限 30 分钟", "App 内数据变化时发应用内广播，立刻刷新小组件", "通关后小组件即时更新"),
    ("B10", "连续「重玩另一条路」后返回层级混乱", "直接启动聊天页并 finish 自己，中间页残留", "重玩带 FLAG_ACTIVITY_CLEAR_TOP，返回落到剧本选择页", "重玩→聊天页，返回→剧本选择页"),
]

SHOTS = [
    ("new-tab-home-clean.png", "首页：顶部真实案例轮播 + 反诈书架（6 本）+ 反诈四步口诀"),
    ("new-tab-scripts.png", "剧本页：搜索 + 分类筛选 + 全部剧本平铺，右下角「＋」新建/导入"),
    ("new-tab-mine.png", "我的页：个人卡 + 三格统计 + 我的创作 + 设置与帮助"),
    ("new-fab-dialog.png", "点右下角「＋」：新建空白剧本 / 套模板新建 / 导入剧本文件"),
    ("new-book-anim.png", "点书后的翻书动效：封面掀开并放大，整屏显示分类名"),
    ("avatar-multi2.png", "聊天页：消息逐条出现，说话人彩色头像，骗子换号后名字与颜色同步更换"),
    ("probe-review2.png", "复盘页：本局损失与真实案件损失对照，逐节点风险标签与正确做法"),
    ("new-guide-2.png", "新手引导：聚光灯高亮（5 步，会自动切换 Tab，可随时跳过）"),
    ("new-log-page.png", "隐藏运行日志：我的 → 关于长按 2 秒进入，可复制 / 清空"),
    ("share-sheet.png", "复盘页生成分享海报，并通过系统分享面板发送"),
]


def git_commits():
    """从 git log 读出真实提交记录。

    参数:
        无。

    返回:
        list —— 每项是 [短 sha, 提交时间(MM-DD HH:MM), 提交说明] 的三元列表，按时间倒序。

    说明:
        用 "|" 做分隔符而不是默认格式，是因为提交说明里可能有空格；
        split("|", 2) 限制只切两刀，保证说明里的 "|" 不会被拆坏。
        这里不做任何筛选或美化——册子里的提交记录必须和仓库里的一模一样。
    """
    out = subprocess.run(
        ["git", "log", "--date=format:%m-%d %H:%M", "--pretty=format:%h|%ad|%s"],
        cwd=ROOT, capture_output=True)
    rows = []
    for line in out.stdout.decode("utf-8", "replace").splitlines():
    # --date=format 让 git 直接输出「月-日 时:分」，省掉一次时间格式化。
    # 提交说明里若含中文字符，统一按 UTF-8 解码，解不开的用 replace 兜住，保证不中断生成。
        parts = line.split("|", 2)
        if len(parts) == 3:
            rows.append(parts)
    return rows


S = gen_stats.collect()  # 数据口径快照：STATS 和正文里的数字都取自这里


def _git_text(*args):
    """跑一条 git 命令，返回去掉首尾空白的标准输出（UTF-8 解码）。"""
    out = subprocess.run(["git", *args], cwd=ROOT, capture_output=True)
    return out.stdout.decode("utf-8", "replace").strip()


def _clean_subject(subject):
    """去掉 commit 说明前面的 feat:/fix(ui): 等前缀，表格里更紧凑。"""
    return re.sub(r"^(feat|fix|docs|chore|refactor|test|style)(\([^)]*\))?:\s*", "", subject)


def build_timeline():
    """从关键提交生成开发时间线：[(时间, 提交说明, 证据), ...]。"""
    rows = []
    for rev in MILESTONES:
        info = _git_text("show", "-s", "--format=%ad|%s", "--date=format:%m-%d %H:%M", rev)
        if "|" not in info:
            continue  # 浅克隆/导出包缺这个提交时跳过，不让整本册子生成失败
        date, subject = info.split("|", 1)
        rows.append((date, _clean_subject(subject), f"提交 `{rev}`"))
    return rows


def build_releases():
    """从 git 标签生成版本发布记录：[(版本, 发布时间, 体积, 本版说明), ...]。"""
    tags = _git_text(
        "for-each-ref", "--sort=creatordate", "refs/tags", "--format=%(refname:short)"
    ).splitlines()
    rows = []
    for tag in tags:
        info = _git_text("show", "-s", "--format=%Y-%m-%d %H:%M|%s", tag)
        if "|" not in info:
            continue
        date, subject = info.split("|", 1)
        size = RELEASE_ASSETS.get(tag)
        rows.append((tag, date, f"{size} MB" if size else "—", _clean_subject(subject)))
    return rows


def build_stats():
    """作品关键指标：数字全部来自 tools/gen_stats.py，不再手抄。"""
    return [
        ("剧本数量", f'{S["categories"]} 类 {S["scripts"]} 本'),
        ("剧情节点", f'{S["nodes"]} 个'),
        ("决策点", f'{S["decisions"]} 个（每本 {S["decision_min"]}–{S["decision_max"]}）'),
        ("可核验来源", f'{S["sources"]} 条（{S["unique_urls"]} 个唯一链接）'),
        ("Java 代码", f'{S["java_classes"]} 个类 / {S["java_lines"]:,} 行'),
        ("XML 布局", f'{S["xml_files"]} 个 / {S["xml_lines"]:,} 行'),
        ("第三方依赖", "0"),
        ("申请权限", "0（不联网、不收集个人信息）"),
        ("安装包体积", f'{S["latest_apk_mb"]} MB（{S["latest_release"]} Release）'),
        ("代码提交", f'{S["commits"]} 次'),
        ("版本发布", f'{S["releases"]} 个 Release（{S["release_range"]}）'),
    ]


TIMELINE = build_timeline()
RELEASES = build_releases()
STATS = build_stats()


def set_cn_font(run, size=None, bold=False, color=None, name="Microsoft YaHei"):
    """给一段文字设置中文字体（同时设置西文名与 eastAsia 名）。

    参数:
        run  : python-docx 的 Run 对象（一段连续同格式的文字）。
        size : 字号（磅）；None 表示不设置，沿用样式里的默认值。
        bold : 是否加粗。
        color: RGBColor 颜色；None 表示不设置。
        name : 字体名，默认微软雅黑。

    说明:
        Word 里中文走的是 w:eastAsia 这个属性，只设 font.name 在中文版 Word 里
        往往不生效（会回退成宋体），所以这里两个都设。
    """
    run.font.name = name
    run._element.rPr.rFonts.set(qn("w:eastAsia"), name)
    if size:
        run.font.size = Pt(size)
    run.bold = bold
    if color is not None:
        run.font.color.rgb = color


def para(doc, text, size=10.5, bold=False, color=INK, align=None, space_after=4, name="Microsoft YaHei"):
    """往文档里加一个普通段落。

    参数:
        doc        : Document 对象。
        text       : 段落文字。
        size       : 字号（磅），默认 10.5（五号）。
        bold       : 是否加粗。
        color      : 文字颜色。
        align      : 对齐方式（WD_ALIGN_PARAGRAPH 常量）；None 表示用默认左对齐。
        space_after: 段后间距（磅）。
        name       : 字体名。

    返回:
        Paragraph —— 方便调用方继续加内容或改格式。
    """
    p = doc.add_paragraph()
    r = p.add_run(text)
    set_cn_font(r, size, bold, color, name)
    if align is not None:
        p.alignment = align
    p.paragraph_format.space_after = Pt(space_after)
    return p


def heading(doc, text, level=1):
    """加一个标题段落（没有用 Word 内置标题样式，而是手工排版）。

    参数:
        doc  : Document 对象。
        text : 标题文字。
        level: 1 = 章标题（18 磅）、2 = 节标题（14 磅）、3 = 小节标题（12 磅）。

    返回:
        Paragraph —— 新建的标题段落。

    说明:
        不用内置 Heading 样式，是因为内置样式会带主题色和自动编号，
        在这个像素风的手册里反而不好控制版面。
    """
    size = {1: 18, 2: 14, 3: 12}[level]
    p = doc.add_paragraph()
    r = p.add_run(text)
    set_cn_font(r, size, True, BRAND)
    p.paragraph_format.space_before = Pt(14 if level == 1 else 10)
    p.paragraph_format.space_after = Pt(6)
    return p


def table(doc, headers, rows, widths=None, font_size=8.5):
    """加一张带表头的表格。

    参数:
        doc      : Document 对象。
        headers  : 表头文字列表。
        rows     : 数据行，二维列表，每行长度应与表头一致。
        widths   : 各列宽度（厘米）；None 表示用 Word 的自动列宽。
        font_size: 表格内字号（磅）。表格通常信息密度高，默认给 8.5 磅。

    返回:
        Table —— 新建的表格对象。

    说明:
        单元格先清空再写 run，是为了避免 python-docx 默认段落里残留一个空 run，
        导致表格文字出现「两段」的怪异行距。
    """
    t = doc.add_table(rows=1, cols=len(headers))
    t.style = "Table Grid"
    t.alignment = WD_TABLE_ALIGNMENT.CENTER
    hdr = t.rows[0].cells
    for i, h in enumerate(headers):
        hdr[i].text = ""
        p = hdr[i].paragraphs[0]
        r = p.add_run(h)
        set_cn_font(r, font_size, True, INK)
    for row in rows:
        cells = t.add_row().cells
        for i, v in enumerate(row):
            cells[i].text = ""
            p = cells[i].paragraphs[0]
            r = p.add_run(str(v))
            set_cn_font(r, font_size, False, INK)
    if widths:
        for r_ in t.rows:
            for i, w in enumerate(widths):
                r_.cells[i].width = Cm(w)
    return t


def picture(doc, filename, caption, width=11.5):
    """插入一张截图并配一行居中的说明文字。

    参数:
        doc     : Document 对象。
        filename: 截图文件名（不含目录），脚本会先去 logs/ 找，找不到再去 artifacts/。
        caption : 图下方的说明文字。
        width   : 图片宽度（厘米）。

    说明:
        找不到图片时不会中断生成，而是原地写一行「（截图缺失：xxx）」——
        这样即使换一台机器、素材没同步，册子也能照常产出并一眼看出缺了哪张。
    """
    path = os.path.join(LOGS, filename)
    if not os.path.exists(path):
        path = os.path.join(ART, filename)
    if not os.path.exists(path):
        para(doc, f"（截图缺失：{filename}）", 9, color=GREY)
        return
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    p.add_run().add_picture(path, width=Cm(width))
    cap = doc.add_paragraph()
    cap.alignment = WD_ALIGN_PARAGRAPH.CENTER
    r = cap.add_run(caption)
    set_cn_font(r, 8.5, False, GREY)


# ============================ 生成 Word ============================
# 整个 Word 版是「顺序往下写」的：先定版式，再一段一段加内容。
# 每个 section 上方都有 # ---- 标题 ---- 的注释，和册子的目次一一对应。
# ============================ Word ============================
doc = Document()  # 新建空白文档
sec = doc.sections[0]  # 取第一节（A4 纵向）
sec.page_width, sec.page_height = Cm(21), Cm(29.7)  # 纸张：21 × 29.7 厘米
sec.left_margin = sec.right_margin = Cm(2.2)  # 左右边距 2.2 厘米
sec.top_margin = sec.bottom_margin = Cm(2.0)  # 上下边距 2.0 厘米
# 版式：A4 纵向、左右边距 2.2cm、上下 2.0cm，正文默认微软雅黑 10.5 磅。
# 这三个数决定了整本册子的页数和行宽，改之前先想清楚。

style = doc.styles["Normal"]  # 正文样式：微软雅黑 10.5 磅
style.font.name = "Microsoft YaHei"
style.font.size = Pt(10.5)
style.element.rPr.rFonts.set(qn("w:eastAsia"), "Microsoft YaHei")  # 中文字体必须单独设 eastAsia，否则中文会回退成宋体

# ---- 封面 ----
for _ in range(4):  # 封面顶部留白（空 4 行）
    doc.add_paragraph()
para(doc, "反诈剧本杀", 34, True, BRAND, WD_ALIGN_PARAGRAPH.CENTER, 6)
para(doc, "过 程 记 录 册", 22, True, INK, WD_ALIGN_PARAGRAPH.CENTER, 20)
para(doc, "世界职业院校技能大赛 · 新一代信息技术赛道 · 中职组", 12, False, GREY, WD_ALIGN_PARAGRAPH.CENTER, 6)
para(doc, "作品形态：Android 原生应用（零第三方依赖 · 零权限 · 零联网）", 11, False, GREY, WD_ALIGN_PARAGRAPH.CENTER, 40)
para(doc, "记录周期：2026-11-22 ~ 2026-11-26", 11, False, INK, WD_ALIGN_PARAGRAPH.CENTER, 6)
para(doc, "对应版本：v6.1　｜　安装包：antifraud-v6.1-debug.apk（2.76 MB）", 11, False, INK, WD_ALIGN_PARAGRAPH.CENTER, 6)
para(doc, "本册内容全部来自真实提交记录、真实截图与真实版本发布，未做任何虚构。", 10, False, GREY, WD_ALIGN_PARAGRAPH.CENTER, 6)
doc.add_page_break()  # 封面单独一页

# ---- 一、作品概述 ----
heading(doc, "一、作品概述")
para(doc, "「反诈剧本杀」是一款像素风的安卓应用：把真实诈骗案件改编成可以“走一遍”的书。"
          "学生在 6–8 分钟里经历一次完整骗局——每一步都要做选择，顶部账本实时显示已损失金额，"
          "结束后逐节点复盘“你选了哪一步、为什么危险、正确做法是什么”，并能翻回公开报道原文核对。")
para(doc, "设计上坚持三条：不联网、不申请任何权限、不收集个人信息；技术上零第三方依赖，"
          "剧本是 JSON 数据而不是代码——加一本剧本只需要加一个文件，不改一行 Java。")
heading(doc, "作品关键指标（截至 v6.1）", 2)
table(doc, ["指标", "数值"], [(k, v) for k, v in STATS], widths=[6, 11])

# ---- 二、开发时间线 ----
heading(doc, "二、开发时间线")
para(doc, "下表取每个版本节点的关键提交，每一项都对应仓库里的一次提交；完整提交清单见第三节。")
table(doc, ["时间", "完成内容", "证据"], TIMELINE, widths=[3.0, 10.0, 4.0], font_size=8)

# ---- 三、提交记录 ----
heading(doc, "三、代码提交记录（全部）")
commits = git_commits()  # 实时读 git log，册子里的提交记录永远和仓库一致
para(doc, f"共 {len(commits)} 次提交，按时间倒序。提交信息保持原样，未做美化。")  # 原样打印提交条数，不做任何筛选
table(doc, ["#", "时间", "提交", "说明"],
      [(str(i + 1), c[1], c[0], c[2]) for i, c in enumerate(commits)],
      widths=[1.0, 3.0, 2.0, 11.0], font_size=7.5)

# ---- 四、版本发布 ----
heading(doc, "四、版本发布记录")
para(doc, "每个版本都打包成 APK 并发布（体积取自 GitHub Releases 实际附件），评委可现场对照版本差异验证迭代过程。")
table(doc, ["版本", "发布时间", "安装包", "本版新增 / 修复"],
      [(a, b, c, d) for a, b, c, d in RELEASES], widths=[2.0, 4.0, 2.5, 8.5])

# ---- 五、功能演进 ----
heading(doc, "五、功能演进对照")
table(doc, ["功能", "引入版本", "说明"], [
    ("书架 + 翻书动效 + 聊天 + 损失账本 + 复盘 + 来源", "v2.0", "作品核心闭环：选书 → 走骗局 → 看后果 → 复盘"),
    ("说话人彩色头像 / 换号换名换色", "v2.0", "同一局内按出现顺序分配颜色，避开我方红色"),
    ("设置页：字体样式 + 4 档字号", "v2.0 → v5.6", "像素/系统字体；四档字号最大 2.1×"),
    ("剧本工坊（新建/编辑/校验/导入/导出）", "v2.0", "本地创作，用系统文件选择器交换 JSON，不需要服务器"),
    ("复盘分享海报", "v2.0", "Canvas 生成 1080×1350 像素海报并调起系统分享"),
    ("桌面小组件", "v2.0", "显示防骗贴士与读书战绩，点击回到 App"),
    ("新手引导（聚光灯 5 步）", "v2.1 → v5.9", "首次进入触发；v5.9 重写为可中断、可跳过、步骤编号正确"),
    ("运行日志（隐藏入口）", "v2.3", "「我的 → 关于」长按 2 秒进入，只写本机，便于定位问题"),
    ("三主界面 + 首页轮播 + 剧本平铺 + 加号", "v3.0", "底部零依赖自绘导航；点书翻页后自动跳到剧本页并筛选分类"),
    ("首页 9 张自绘配图 / 书本封面与烫金 / 像素头像", "v4.3–v5.4", "配图与封面全部 Canvas/脚本绘制，不使用图库照片"),
    ("FlowLayout 自动折行 / 弹窗改像素风", "v5.7–v6.0", "大字号下按钮与分类不再需要左右滑动"),
    ("全项目中文注释（注释率 12.1% → 38.8%）", "v6.1", "每个类、每个方法都有设计说明，便于学生阅读和答辩"),
], widths=[7.5, 3.5, 6.0], font_size=8.5)

# ---- 六、缺陷与修复 ----
doc.add_page_break()  # 缺陷表从这一页开始，避免和上一节挤在一起
heading(doc, "六、缺陷发现与修复记录")
para(doc, "下面 10 项问题都是在真机 / 模拟器复现后修复的，部分由同学试用时发现（如“新手引导卡死”），"
          "修复后逐条回归验证。这张表也是“每次改动都要说清为什么改、怎么验证”的直接证据。")
table(doc, ["编号", "现象", "原因", "修复方式", "验证结果"], [(b[0], b[1], b[2], b[3], b[4]) for b in BUGS],
      widths=[1.2, 4.6, 4.4, 5.0, 3.2], font_size=7)

# ---- 七、关键截图 ----
doc.add_page_break()  # 截图从新的一页开始排
heading(doc, "七、关键界面截图（实测）")
para(doc, "以下截图全部来自演示机实际运行，未做 P 图处理；状态栏时间不一致是因为分批测试。")
for fn, cap in SHOTS:
    picture(doc, fn, cap, 11.0)
picture(doc, "技术路线图.png", "技术路线图：5 个阶段 / 4 层架构 / 关键决策", 14.5)

# ---- 八、过程材料清单 ----
doc.add_page_break()  # 材料清单也单独起页，方便评审查阅
heading(doc, "八、过程材料清单")
table(doc, ["材料", "所在位置", "说明"], [
    ("剧本与来源", "app/src/main/assets/scripts/*.json；docs/sources.md", f'{S["scripts"]} 本剧本，{S["nodes"]} 节点，{S["sources"]} 条来源，每条含标题/发布方/日期/链接'),
    ("剧本校验脚本", "tools/validate_script.py", "检查断链、选项数量、结局、高风险标记、来源字段；当前 0 错误"),
    ("运行日志", "设置 → 长按「关于」2 秒", "记录页面跳转、每次选择、损失变化、引导过程、崩溃堆栈"),
    ("技术路线图", "docs/技术路线图.md；artifacts/技术路线图.png", "5 阶段路线 + 4 层架构 + 关键决策取舍"),
    ("项目介绍", "docs/项目介绍.md", "问题、做法、创新点、技术实现、数据规模、合规说明"),
    ("前后测与问卷", "docs/test-pre-post.md；docs/survey.md", "10 题前后测与课后问卷（成绩【待实测】）"),
    ("安装包", "GitHub Releases（v2.0–v6.1）", f'{S["releases"]} 个版本均可下载 APK，可对照验证迭代；最新 v6.1 为 {S["latest_apk_mb"]} MB'),
], widths=[3.5, 6.5, 7.0], font_size=8)

# ---- 九、声明 ----
heading(doc, "九、真实性声明")
para(doc, "1. 本册所有提交记录、版本号、安装包体积均来自项目仓库与发布记录，可现场核验。", 10)
para(doc, "2. 所有截图来自演示机实际运行；界面中不含真实平台名称、账号、二维码与个人信息。", 10)
para(doc, "3. 案例均据公开报道改编，人物匿名、平台名虚构；来源与改编说明见剧本 JSON 的 sources 字段与 docs/sources.md。", 10)
para(doc, "4. 作品为教学演示作品，与公安等任何机构无隶属关系，不使用官方标识。", 10)
para(doc, "5. 尚未实测的数据（30 人前后测、冷启动耗时）在材料中一律标注【待实测】，不以估算值代替。", 10)
para(doc, "核验入口：GitHub 仓库 https://github.com/font555/antifraud-script （公开）；安装包见 Releases v2.0–v6.1。", 10, True, BRAND)

doc.save(OUT_DOCX)  # 保存 Word
print("saved", OUT_DOCX)

# ============================ 生成 Markdown ============================
# Markdown 版是 Word 版的「纯文本镜像」：同样的章节、同样的表格、同样的截图说明。
# 它的用途是把内容纳入 git 版本管理（Word 是二进制，diff 看不出改了什么）。
# 图片用相对路径 ../logs/xxx.png 引用，保证在仓库里直接预览就能看到图。
# ============================ Markdown ============================
md = []  # Markdown 用「先攒列表、最后一次性写入」的方式拼，避免频繁开文件
md.append("# 反诈剧本杀 · 过程记录册\n")  # 标题与说明
md.append("> 世界职业院校技能大赛 · 新一代信息技术赛道 · 中职组\n")
md.append("> 记录周期：2026-11-22 ~ 2026-11-26 ｜ 对应版本：v6.1 ｜ 安装包 2.76 MB\n")
md.append("> 本册内容全部来自真实提交记录、真实截图与真实版本发布，未做虚构。\n")
md.append("> 数字口径由 `tools/gen_stats.py` 计算；提交记录由 `git log` 实时读取。\n")
md.append("\n## 一、作品概述\n\n")  # 第一章：作品概述（与 Word 版逐段对应）
md.append("「反诈剧本杀」是一款像素风的安卓应用：把真实诈骗案件改编成可以“走一遍”的书。"
          "学生在 6–8 分钟里经历一次完整骗局，每一步做选择，顶部账本实时显示已损失金额，"
          "结束后逐节点复盘，并能翻回公开报道原文核对。\n\n")
md.append("设计上坚持三条：不联网、不申请任何权限、不收集个人信息；技术上零第三方依赖，"
          "剧本是 JSON 数据而不是代码。\n\n")
md.append("| 指标 | 数值 |\n|---|---|\n")  # 指标表：Markdown 表格靠表头分隔行定义列，不能漏
for k, v in STATS:
    md.append(f"| {k} | {v} |\n")
md.append("\n## 二、开发时间线\n\n> 下表取每个版本节点的关键提交，完整提交清单见第三节。\n\n| 时间 | 完成内容 | 证据 |\n|---|---|---|\n")  # 开发时间线
for t, what, ev in TIMELINE:
    md.append(f"| {t} | {what} | {ev} |\n")
md.append(f"\n## 三、代码提交记录（共 {len(commits)} 次）\n\n| # | 时间 | 提交 | 说明 |\n|---|---|---|---|\n")  # 提交记录：条数直接取实时读到的数量
for i, c in enumerate(commits):
    md.append(f"| {i + 1} | {c[1]} | `{c[0]}` | {c[2]} |\n")
md.append("\n## 四、版本发布记录\n\n| 版本 | 发布时间 | 安装包 | 本版新增 / 修复 |\n|---|---|---|---|\n")  # 版本发布记录
for a, b, c_, d in RELEASES:
    md.append(f"| {a} | {b} | {c_} | {d} |\n")
md.append("\n## 五、功能演进对照\n\n| 功能 | 引入版本 | 说明 |\n|---|---|---|\n")  # 功能演进对照
md.append("| 书架 + 翻书动效 + 聊天 + 损失账本 + 复盘 + 来源 | v2.0 | 核心闭环：选书 → 走骗局 → 看后果 → 复盘 |\n")
md.append("| 说话人彩色头像 / 换号换名换色 | v2.0 | 同局内按出现顺序分配颜色，避开我方红色 |\n")
md.append("| 设置页：字体样式 + 4 档字号 | v2.0 → v5.6 | 像素/系统字体；四档字号最大 2.1× |\n")
md.append("| 剧本工坊、复盘分享海报、桌面小组件 | v2.0 | 本地创作与分享，不需要服务器 |\n")
md.append("| 新手引导（聚光灯 5 步） | v2.1 → v5.9 | v5.9 重写为可中断、可跳过、步骤编号正确 |\n")
md.append("| 运行日志（隐藏入口） | v2.3 | 设置页长按「关于」2 秒进入，只写本机 |\n")
md.append("| 三主界面 + 首页轮播 + 剧本平铺 + 加号 | v3.0 | 底部零依赖自绘导航；点书翻页后自动跳到剧本页并筛选分类 |\n")
md.append("| 首页 9 张自绘配图 / 书本封面与烫金 / 像素头像 | v4.3–v5.4 | 配图与封面全部 Canvas/脚本绘制，不使用图库照片 |\n")
md.append("| FlowLayout 自动折行 / 弹窗改像素风 | v5.7–v6.0 | 大字号下按钮与分类不再需要左右滑动 |\n")
md.append("| 全项目中文注释（注释率 12.1% → 38.8%） | v6.1 | 每个类、每个方法都有设计说明 |\n")
md.append("\n## 六、缺陷发现与修复记录\n\n| 编号 | 现象 | 原因 | 修复方式 | 验证结果 |\n|---|---|---|---|---|\n")  # 缺陷与修复：用 join 拼成一行，条目里不能含竖线（会在 BUGS 里提前保证）
for b in BUGS:
    md.append("| " + " | ".join(b) + " |\n")
md.append("\n## 七、关键界面截图\n\n")  # 截图：用仓库相对路径引用，git 里可直接预览
for fn, cap in SHOTS:
    md.append(f"### {cap}\n\n![{cap}](../logs/{fn})\n\n")
md.append("### 技术路线图\n\n![技术路线图](../artifacts/技术路线图.png)\n")
md.append("\n## 八、过程材料清单\n\n")  # 材料清单
md.append("- 剧本与来源：`app/src/main/assets/scripts/*.json`；`docs/sources.md`\n")
md.append("- 剧本校验脚本：`tools/validate_script.py`（当前 0 错误）\n")
md.append("- 运行日志：设置 → 长按「关于」2 秒\n")
md.append("- 技术路线图：`docs/技术路线图.md`；`artifacts/技术路线图.png`\n")
md.append("- 项目介绍：`docs/项目介绍.md`\n")
md.append("- 前后测与问卷：`docs/test-pre-post.md`；`docs/survey.md`（成绩【待实测】）\n")
md.append(f'- 安装包：GitHub Releases（v2.0–v6.1），共 {S["releases"]} 个版本可下载；最新 v6.1 为 {S["latest_apk_mb"]} MB\n')
md.append("\n## 九、真实性声明\n\n")  # 真实性声明
md.append("1. 提交记录、版本号、安装包体积均来自仓库与发布记录，可现场核验。\n")
md.append("2. 截图来自演示机实际运行，不含真实平台名、账号、二维码与个人信息。\n")
md.append("3. 案例据公开报道改编，人物匿名、平台名虚构，来源与改编说明见 `sources` 字段。\n")
md.append("4. 作品为教学演示作品，与任何机构无隶属关系，不使用官方标识。\n")
md.append("5. 未实测数据（30 人前后测、冷启动耗时）一律标注【待实测】。\n")
md.append("\n核验入口：<https://github.com/font555/antifraud-script>\n")

with open(OUT_MD, "w", encoding="utf-8", newline="\n") as f:  # newline="\n" 保证在 Windows 上也写出 LF，避免 git 里整篇显示改动
    f.write("".join(md))
print("saved", OUT_MD)  # 打印产物路径，方便直接在命令行点开
print("commits:", len(commits))  # 顺带汇报提交条数，和册子里的数字对得上
