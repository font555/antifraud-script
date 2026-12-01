#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""重新生成 docs/sources.md（真实案例来源清单）。

数据从哪来：
    剧本：app/src/main/assets/scripts/*.json 的 sources 字段（每本剧本自带来源）
    分类：app/src/main/assets/data/categories.json（把 category id 翻成中文名）
    配图：app/src/main/assets/data/covers.json（首页轮播 9 张自绘配图清单）

为什么要有这个脚本：
    sources.md 是评委核对"案例是否真实"的入口，必须和 JSON 一字不差。
    以前它是手工汇总的，加第 18 本剧本后漏了 2 条来源；现在改成一条命令重新生成，
    跑完再跑 `python3 tools/gen_stats.py --check` 确认口径一致。

用法（在项目根目录执行）：
    python3 tools/gen_sources.py          # 重新写出 docs/sources.md
    python3 tools/gen_sources.py --check  # 只检查文件是否与 JSON 同步，不写文件

依赖：只用 Python 标准库。
"""

import glob
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SCRIPTS_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "scripts")
CATEGORIES_JSON = os.path.join(ROOT, "app", "src", "main", "assets", "data", "categories.json")
COVERS_JSON = os.path.join(ROOT, "app", "src", "main", "assets", "data", "covers.json")
OUT_MD = os.path.join(ROOT, "docs", "sources.md")

SP = "\u3000"  # 全角空格：Markdown 里两个行尾空格不显眼，这里沿用全角空格的旧排版


def load_categories():
    """读分类表，返回 {category_id: 中文名}。"""
    with open(CATEGORIES_JSON, encoding="utf-8") as f:
        data = json.load(f)
    return {c["id"]: c.get("name", c["id"]) for c in data.get("categories", [])}


def load_scripts():
    """按文件名排序读全部剧本（排序规则就是 sources.md 里的章节顺序）。"""
    rows = []
    for path in sorted(glob.glob(os.path.join(SCRIPTS_DIR, "*.json"))):
        with open(path, encoding="utf-8") as f:
            rows.append((path, json.load(f)))
    return rows


def render_tail():
    """生成文末「配图来源」一节。9 张配图全部自绘，清单从 covers.json 读。"""
    with open(COVERS_JSON, encoding="utf-8") as f:
        covers = json.load(f).get("covers", [])
    out = [
        "\n---\n\n## 配图来源（首页轮播）\n\n",
        "首页轮播（6 张案例卡 + 3 张口诀卡）的 9 张配图**全部由本作品自绘**"
        "（像素风、纯几何图形，生成脚本 `tools/draw_covers9.py`），不使用任何新闻原图、"
        "不依赖图库照片，版权归本作品所有；每张图的主题登记在 `app/src/main/assets/data/covers.json`。\n\n",
        "| # | 用在哪 | 文件 |\n|---|---|---|\n",
    ]
    for i, c in enumerate(covers, 1):
        out.append(f"| {i} | {c.get('topic', '')} | `app/src/main/assets/{c.get('file', '')}` |\n")
    out.append(
        "\n> 说明：配图都是**示意图**（卡片图片右上角有「示意图」角标），与具体案件无直接关系，"
        "只用来提示该骗局的大致场景；案件事实、金额、话术均来自上表所列**新闻报道原文**，不依赖配图。"
        "图片随 App 打包，按 JPEG 82 压缩、不保留原始 EXIF。\n"
    )
    return "".join(out)


def render():
    """拼出完整的 sources.md 文本。"""
    categories = load_categories()
    scripts = load_scripts()

    out = [
        "# 真实案例来源清单\n\n",
        f"> 共 {len(scripts)} 个剧本、{sum(len(d.get('sources', [])) for _, d in scripts)} 条来源，"
        "全部可在浏览器打开原文核对。\n",
        "> 由脚本从各剧本 `sources` 字段自动汇总，与 JSON 一一对应"
        "（生成脚本：`tools/gen_sources.py`，勿手改）。\n\n",
    ]

    index = 0
    for path, data in scripts:
        out.append(f"## {data.get('title', '')}（{data.get('scamType', '')}）\n\n")
        out.append(f"- 分类：{categories.get(data.get('category'), data.get('category'))}\n")
        out.append(f"- 文件：`app/src/main/assets/scripts/{os.path.basename(path)}`\n")
        out.append(
            f"- 节点数：{len(data.get('nodes', {}))}{SP}参考损失："
            f"{data.get('referenceLoss', 0):,} 元\n\n"
        )
        for src in data.get("sources", []):
            index += 1
            out.append(f"{index}. **{src.get('name', '')}**{SP}\n")
            out.append(f"   {src.get('publisher', '')} · {src.get('date', '')}{SP}\n")
            out.append(f"   {src.get('url', '')}{SP}\n")
            out.append(f"   - 用于：{src.get('usedIn', '')}\n")
            out.append(f"   - 改编说明：{src.get('note', '')}\n\n")  # 条目之间空一行
        out.append("\n")  # 章节之间空两行（与旧版排版一致）

    out.append(render_tail())
    return "".join(out)


def main():
    """入口：默认写文件；--check 只比较不写。"""
    text = render()
    if "--check" in sys.argv:
        current = ""
        if os.path.exists(OUT_MD):
            with open(OUT_MD, encoding="utf-8") as f:
                current = f.read()
        if current == text:
            print("docs/sources.md 与剧本 JSON 一致。")
            return 0
        print("docs/sources.md 与剧本 JSON 不一致，请运行 python3 tools/gen_sources.py 重新生成。")
        return 1

    with open(OUT_MD, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("saved", os.path.relpath(OUT_MD, ROOT))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except BrokenPipeError:  # 通过管道接 head 时不再抛栈
        sys.exit(0)
