#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""项目数据口径：单一事实源（single source of truth）+ 文档旧口径检查。

为什么要这个脚本：
    README、项目介绍、答辩稿、PPT 素材要写同一批数字（几本剧本、几个节点、
    几条来源、Java 多少类多少行……）。这些数字以前是手抄的：加了一本剧本之后
    材料忘了改，几份文档就互相打架。现在统一从这里算，材料里的数字以本脚本为准。

用法（在项目根目录执行）：
    python3 tools/gen_stats.py            # 打印权威数据表
    python3 tools/gen_stats.py --json     # JSON 输出，给别的脚本/材料引用
    python3 tools/gen_stats.py --check    # 检查文档里是否还残留旧口径，退出码 1 = 有残留

依赖：只用 Python 标准库。git 统计读不到时（比如直接解压 zip）自动跳过，不影响其他数据。
"""

import gzip
import json
import os
import re
import subprocess
import sys

# ---------------------------------------------------------------- 路径常量
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCRIPTS_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "scripts")
CATEGORIES_JSON = os.path.join(ROOT, "app", "src", "main", "assets", "data", "categories.json")
JAVA_DIR = os.path.join(ROOT, "app", "src", "main", "java")
RES_DIR = os.path.join(ROOT, "app", "src", "main", "res")
FONT_TTF = os.path.join(ROOT, "app", "src", "main", "assets", "fonts", "fusion_pixel.ttf")

# GitHub Releases 的口径（发新版本后更新这四个数；数据来源：仓库 Releases 页）。
# 注意：本文件不联网，比赛现场断网也能跑，所以这里写死经过核对的数字。
RELEASES = {
    "count": 25,                # v2.0 ~ v6.1 共 25 个 Release
    "range": "v2.0–v6.1",
    "latest": "v6.1",
    "latest_apk_mb": "2.76",    # v6.1 Release 附件实际大小
    "checked": "2026-11-28",    # 这组数字最后一次人工核对的日期
}


def read_lines(path):
    """按行读文本，返回行列表；文件不存在返回 None。"""
    try:
        with open(path, encoding="utf-8", errors="replace") as f:
            return f.read().splitlines()
    except OSError:
        return None


def rel(path):
    """转成相对项目根目录的路径，输出更短也更好看。"""
    return os.path.relpath(path, ROOT).replace("\\", "/")


# ---------------------------------------------------------------- 剧本内容统计
def walk_script(script):
    """统计一本剧本：节点、决策点、结局、选项、来源，以及最短/最长通关步数。

    参数:
        script: 已经 json.load 过的剧本 dict。

    返回:
        dict，字段见函数体注释。
    """
    nodes = script.get("nodes", {})
    start = script.get("startNode", "")
    endings = [nid for nid, n in nodes.items() if n.get("isEnd")]
    decisions = [nid for nid, n in nodes.items() if not n.get("isEnd")]

    # 从 startNode 做 BFS：dist 里是每个节点最少几步能到，用来算最短通关
    dist = {}
    if start in nodes:
        dist[start] = 0
        queue = [start]
        while queue:
            cur = queue.pop(0)
            for opt in nodes[cur].get("options", []):
                nxt = opt.get("next")
                if nxt and nxt in nodes and nxt not in dist:
                    dist[nxt] = dist[cur] + 1
                    queue.append(nxt)
    reachable_endings = [e for e in endings if e in dist]
    sources = script.get("sources", [])
    return {
        "nodes": len(nodes),
        "decisions": len(decisions),
        "endings": len(endings),
        "options": sum(len(n.get("options", [])) for n in nodes.values()),
        "sources": len(sources),
        "step_min": min((dist[e] for e in reachable_endings), default=None),
        "step_max": max((dist[e] for e in reachable_endings), default=None),
    }


def script_stats():
    """遍历 assets/scripts 下全部剧本，返回逐本明细 + 汇总。"""
    files = sorted(
        os.path.join(SCRIPTS_DIR, f)
        for f in os.listdir(SCRIPTS_DIR)
        if f.endswith(".json")
    )
    rows = []
    for path in files:
        with open(path, encoding="utf-8") as f:
            data = json.load(f)
        st = walk_script(data)
        st["id"] = data.get("id", os.path.basename(path)[:-5])
        st["title"] = data.get("title", "")
        st["category"] = data.get("category", "")
        rows.append(st)

    total = {k: sum(r[k] for r in rows) for k in ("nodes", "decisions", "endings", "options", "sources")}
    total["scripts"] = len(rows)
    total["categories"] = len({r["category"] for r in rows})
    total["per_category"] = {}
    for r in rows:
        total["per_category"][r["category"]] = total["per_category"].get(r["category"], 0) + 1
    total["decision_min"] = min(r["decisions"] for r in rows)
    total["decision_max"] = max(r["decisions"] for r in rows)
    total["endings_min"] = min(r["endings"] for r in rows)
    total["endings_max"] = max(r["endings"] for r in rows)
    total["step_min"] = min(r["step_min"] for r in rows if r["step_min"] is not None)
    total["step_max"] = max(r["step_max"] for r in rows if r["step_max"] is not None)

    # 来源去重：按 URL 统计唯一链接数（同一篇报道可能被多本剧本引用）
    urls = []
    for path in files:
        with open(path, encoding="utf-8") as f:
            for s in json.load(f).get("sources", []):
                if s.get("url"):
                    urls.append(s["url"])
    total["unique_urls"] = len(set(urls))
    total["rows"] = rows
    total["json_lines"] = sum(
        len(read_lines(path) or []) for path in files
    )
    return total


# ---------------------------------------------------------------- 代码/资源统计
def code_stats():
    """Java 与 XML 的规模统计：类数、总行数、注释率。"""
    java_files = []
    for dp, _, fn in os.walk(JAVA_DIR):
        for f in fn:
            if f.endswith(".java"):
                java_files.append(os.path.join(dp, f))

    java_lines = comment_lines = 0
    for path in java_files:
        for line in read_lines(path) or []:
            java_lines += 1
            s = line.strip()
            if s.startswith(("//", "*", "/*")):
                comment_lines += 1
            elif "//" in line:
                idx = line.find("//")
                # 排除 http:// 这类行内 URL 的干扰
                if idx > 0 and not line[:idx].rstrip().endswith(":"):
                    comment_lines += 1

    xml_files = []
    for dp, _, fn in os.walk(RES_DIR):
        for f in fn:
            if f.endswith(".xml"):
                xml_files.append(os.path.join(dp, f))
    xml_lines = sum(len(read_lines(p) or []) for p in xml_files)

    return {
        "java_classes": len(java_files),
        "java_lines": java_lines,
        "comment_ratio": round(comment_lines / java_lines * 100, 1) if java_lines else 0.0,
        "xml_files": len(xml_files),
        "xml_lines": xml_lines,
    }


# ---------------------------------------------------------------- git / 字体
def git_stats():
    """读 git 提交数与标签数；读不到（非 git 目录）时返回 None。"""
    def run(*args):
        return subprocess.run(
            ["git", *args], cwd=ROOT, capture_output=True, text=True
        ).stdout.strip()

    try:
        commits = int(run("rev-list", "--count", "HEAD") or 0)
        tags = len([t for t in run("tag", "--list").splitlines() if t])
        return {"commits": commits, "tags": tags}
    except (ValueError, OSError):
        return None


def font_stats():
    """字体的原始大小与 gzip 压缩后大小（约等于 APK 里的体积）。"""
    try:
        raw = open(FONT_TTF, "rb").read()
        return {
            "font_mb": round(len(raw) / 1048576, 2),
            "font_gzip_mb": round(len(gzip.compress(raw, 9)) / 1048576, 2),
        }
    except OSError:
        return {"font_mb": 0.0, "font_gzip_mb": 0.0}


# ---------------------------------------------------------------- 二进制文件完整性
# 图片 / 压缩包这类二进制文件，文件头有固定魔数。头部对不上说明内容被当成文本存坏了
#（典型情况：被 base64 编码后当成 .png 写进仓库）。公开仓库曾因此坏过 43 个文件。
BINARY_MAGIC = {
    ".png": (b"\x89PNG\r\n\x1a\n",),
    ".jpg": (b"\xff\xd8\xff",),
    ".jpeg": (b"\xff\xd8\xff",),
    ".gif": (b"GIF87a", b"GIF89a"),
    ".webp": (b"RIFF",),
    ".jar": (b"PK\x03\x04",),
    ".zip": (b"PK\x03\x04",),
}


def binary_files():
    """列出仓库里的图片/压缩包文件（跳过 .git、build 等目录）。"""
    rows = []
    for dp, dns, fns in os.walk(ROOT):
        dns[:] = [d for d in dns if d not in (".git", "build", ".gradle", "__pycache__")]
        for fn in fns:
            suffix = os.path.splitext(fn)[1].lower()
            if suffix in BINARY_MAGIC:
                rows.append(os.path.join(dp, fn))
    return rows


def check_binaries():
    """返回头部魔数不对的文件列表：[(相对路径, 文件头前 8 字节), ...]。"""
    bad = []
    for path in binary_files():
        suffix = os.path.splitext(path)[1].lower()
        with open(path, "rb") as f:
            head = f.read(8)
        if not any(head.startswith(m) for m in BINARY_MAGIC[suffix]):
            bad.append((rel(path), head))
    return bad


def fix_binaries():
    """把「base64 文本当成二进制存」的文件解码还原。返回还原的文件列表。

    只处理解码后能对上文件头魔数的文件；解不出来的原样保留并提示，绝不瞎写。
    """
    import base64

    fixed = []
    for path in binary_files():
        suffix = os.path.splitext(path)[1].lower()
        raw = open(path, "rb").read()
        if any(raw[:8].startswith(m) for m in BINARY_MAGIC[suffix]):
            continue  # 本来就是好的
        try:
            data = base64.b64decode(raw)
        except Exception:
            continue
        if not any(data[:8].startswith(m) for m in BINARY_MAGIC[suffix]):
            continue  # 解码后也对不上，不敢改
        with open(path, "wb") as f:
            f.write(data)
        fixed.append(rel(path))
    return fixed


# ---------------------------------------------------------------- 汇总
def collect():
    """把全部统计汇总成一个 dict。材料里引用数字时以这里的值为准。"""
    scripts = script_stats()
    code = code_stats()
    git = git_stats() or {"commits": None, "tags": None}
    font = font_stats()
    data = {
        "checked": RELEASES["checked"],
        "scripts": scripts["scripts"],
        "categories": scripts["categories"],
        "per_category": scripts["per_category"],
        "nodes": scripts["nodes"],
        "options": scripts["options"],
        "decisions": scripts["decisions"],
        "decision_min": scripts["decision_min"],
        "decision_max": scripts["decision_max"],
        "endings": scripts["endings"],
        "endings_min": scripts["endings_min"],
        "endings_max": scripts["endings_max"],
        "sources": scripts["sources"],
        "unique_urls": scripts["unique_urls"],
        "step_min": scripts["step_min"],
        "step_max": scripts["step_max"],
        "json_lines": scripts["json_lines"],
        "java_classes": code["java_classes"],
        "java_lines": code["java_lines"],
        "comment_ratio": code["comment_ratio"],
        "xml_files": code["xml_files"],
        "xml_lines": code["xml_lines"],
        "font_mb": font["font_mb"],
        "font_gzip_mb": font["font_gzip_mb"],
        "commits": git["commits"],
        "releases": RELEASES["count"],
        "release_range": RELEASES["range"],
        "latest_release": RELEASES["latest"],
        "latest_apk_mb": RELEASES["latest_apk_mb"],
        "rows": scripts["rows"],
    }
    return data


def report_rows(s):
    """把汇总数据排成「指标 / 数值」两列表，供 Markdown、Word、终端共用。"""
    return [
        ("骗局分类", f'{s["categories"]} 类'),
        ("剧本数量", f'{s["categories"]} 类 {s["scripts"]} 本'),
        ("剧情节点", f'{s["nodes"]} 个'),
        ("决策点", f'{s["decisions"]} 个（每本 {s["decision_min"]}–{s["decision_max"]} 个）'),
        ("结局", f'{s["endings"]} 个（每本 {s["endings_min"]}–{s["endings_max"]} 个）'),
        ("选项", f'{s["options"]} 个'),
        ("可核验来源", f'{s["sources"]} 条（{s["unique_urls"]} 个唯一链接）'),
        ("单局步数", f'最短 {s["step_min"]} 步 / 最长 {s["step_max"]} 步'),
        ("剧本 JSON 行数", f'{s["json_lines"]:,} 行'),
        ("Java 代码", f'{s["java_classes"]} 个类 / {s["java_lines"]:,} 行'),
        ("Java 注释率", f'{s["comment_ratio"]}%'),
        ("XML", f'{s["xml_files"]} 个 / {s["xml_lines"]:,} 行'),
        ("第三方依赖", "0"),
        ("申请权限", "0（不联网、不收集个人信息）"),
        ("安装包", f'{s["latest_apk_mb"]} MB（{s["latest_release"]} Release）'),
        ("代码提交", f'{s["commits"]} 次' if s["commits"] else "—"),
        ("版本发布", f'{s["releases"]} 个 Release（{s["release_range"]}）'),
        ("字体", f'Fusion Pixel {s["font_mb"]} MB（gzip 后约 {s["font_gzip_mb"]} MB）'),
    ]


# ---------------------------------------------------------------- 旧口径检查
# 每一项：(正则, 现在应使用的口径)。已人工确认这些旧数字是「加第 18 本剧本 / v6.1
# 之后忘记同步」留下的，不是历史记录里有意保留的版本信息。
STALE_RULES = [
    (r"17\s*本", "剧本数量现在是 18 本"),
    (r"17\s*个剧本", "剧本数量现在是 18 个剧本"),
    (r"17\s*个\s*JSON", "剧本 JSON 现在是 18 个"),
    (r"405", "剧情节点现在是 424 个"),
    (r"71\s*条", "来源现在是 73 条"),
    (r"32\s*个?\s*(?:Java\s*)?类", "Java 现在是 44 个类"),
    (r"4,?532", "Java 现在是 13,531 行"),
    (r"31\s*次", "提交现在是 34 次"),
    (r"38\s*个类|6,?100", "Java 规模已更新为 44 个类 / 13,531 行"),
    (r"41\s*个类|8,?544", "Java 规模已更新为 44 个类 / 13,531 行"),
    (r"2\.5\d\s*MB|2\.6\d\s*MB|2\.73\s*MB", "APK 体积以 v6.1 Release 为准：2.76 MB",
     r"^\|\s*v\d"),  # 版本发布表里的历史体积是真实记录，允许
    (r"13,?934", "剧本 JSON 现在是 14,546 行"),
    (r"14[–-]16\s*个决策点|12[–-]16\s*个决策点", "每本决策点现在是 16–26 个"),
    (r"21[–-]30\s*节点", "每本节点数现在是 19–30 个"),
    (r"4\s*个\s*(?:GitHub\s*)?Release", "Release 现在是 25 个（v2.0–v6.1）"),
    (r"1,?128\s*行", "XML 现在是 1,328 行"),
]

# 这些文件不参与检查：早期草稿按原样保留，避免把历史材料改成"事后正确"。
CHECK_ALLOWLIST = {"docs/demo-script.md"}


def check():
    """扫描 README 与 docs/*.md，报告残留旧口径。返回错误条数。"""
    targets = [os.path.join(ROOT, "README.md")]
    docs = os.path.join(ROOT, "docs")
    for name in sorted(os.listdir(docs)):
        if name.endswith(".md"):
            targets.append(os.path.join(docs, name))

    problems = 0
    for path in targets:
        relp = rel(path)
        if relp in CHECK_ALLOWLIST:
            continue
        lines = read_lines(path)
        if lines is None:
            continue
        for lineno, line in enumerate(lines, 1):
            for rule in STALE_RULES:
                pattern, hint = rule[0], rule[1]
                allow = rule[2] if len(rule) > 2 else None
                if allow and re.search(allow, line):
                    continue
                if re.search(pattern, line):
                    problems += 1
                    print(f"[旧口径] {relp}:{lineno}  {hint}")
                    print(f"          {line.strip()[:100]}")
                    break  # 一行只报一次，避免一条同时命中好几条规则时刷屏
    binaries = check_binaries()
    for relp, head in binaries:
        problems += 1
        print(f"[二进制损坏] {relp} 文件头异常（{head!r}），疑似被当成 base64 文本存过；"
              "运行 python3 tools/gen_stats.py --fix-binaries 可自动还原")

    if problems:
        print(f"\n共发现 {problems} 处问题。改完后重新运行 python3 tools/gen_stats.py --check")
    else:
        print("文档口径检查通过：README 与 docs/*.md 没有残留旧数字，二进制文件头全部正常。")
    return problems


def main():
    """入口：默认打印数据表；--json 输出 JSON；--check 检查文档。"""
    if "--fix-binaries" in sys.argv:
        fixed = fix_binaries()
        print(f"还原二进制文件 {len(fixed)} 个")
        for item in fixed:
            print("  -", item)
        if not fixed:
            print("没有发现需要还原的文件（文件头全部正常）。")
        return 0

    if "--check" in sys.argv:
        return 1 if check() else 0

    data = collect()
    if "--json" in sys.argv:
        # rows 是逐本明细，JSON 输出时也保留，方便做图表
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0

    print(f"项目数据口径（自动计算，核对日期 {data['checked']}）")
    print("-" * 62)
    for key, value in report_rows(data):
        print(f"  {key:<12}{value}")
    print("-" * 62)
    print("  material 里的数字请与上表保持一致；加剧本/改代码后重跑本脚本。")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except BrokenPipeError:  # 管道接 head 时不再抛栈
        sys.exit(0)
