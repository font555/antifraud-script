# -*- coding: utf-8 -*-
"""把一本分册的 Markdown 转成 docx（代码块整段不跨页），再转 PDF。

用法：
    python tools/build_booklet.py <md 路径> [输出目录]

设计要点（解决"代码被切断"）：
1. 代码块里的每一行都设为「与下段同页」(keep_with_next)，除了最后一行
   —— Word 会把整块当作一个不可分割的整体推到同一页；
2. 代码块行同时设「段中不分页」(keep_together)；
3. 每个 `##` 章节前强制分页，避免章节挤在一起；
4. 表格首行设为「跨页重复表头」，行设为「不许跨页断开」。
"""

import os
import re
import subprocess
import sys

from docx import Document
from docx.enum.table import WD_TABLE_ALIGNMENT
from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_BREAK
from docx.oxml import OxmlElement
from docx.oxml.ns import qn
from docx.shared import Cm, Pt, RGBColor

INK = RGBColor(0x2B, 0x1D, 0x12)
BRAND = RGBColor(0xB5, 0x35, 0x18)
GREY = RGBColor(0x5F, 0x4B, 0x3A)
CODE_INK = RGBColor(0x1F, 0x2A, 0x33)
CODE_BG = "F4F1EA"          # 代码块底色（浅米灰）
HEAD_BG = "B53518"          # 表头底色
NOTE_BG = "FFF6E5"          # 提示框底色

BOLD_RE = re.compile(r"(\*\*.+?\*\*)")
CODE_RE = re.compile(r"(`[^`]+`)")


def set_cn(run, name="微软雅黑"):
    run.font.name = name
    rpr = run._element.get_or_add_rPr()
    rf = rpr.find(qn("w:rFonts"))
    if rf is None:
        rf = OxmlElement("w:rFonts")
        rpr.append(rf)
    rf.set(qn("w:eastAsia"), name)


def add_rich(p, text, size, color=INK, bold_all=False):
    """解析 **加粗** 与 `代码`，支持嵌套。"""
    for bold_part in BOLD_RE.split(text):
        if not bold_part:
            continue
        is_bold = (bold_part.startswith("**") and bold_part.endswith("**")
                   and len(bold_part) > 4)
        inner = bold_part[2:-2] if is_bold else bold_part
        for code_part in CODE_RE.split(inner):
            if not code_part:
                continue
            if code_part.startswith("`") and code_part.endswith("`") and len(code_part) > 2:
                r = p.add_run(code_part[1:-1])
                r.font.name = "Consolas"
                r.font.size = Pt(size - 0.3)
                r.font.color.rgb = BRAND
                r.font.bold = bold_all or is_bold
                set_cn(r, "等线")
            else:
                r = p.add_run(code_part)
                r.font.size = Pt(size)
                r.font.color.rgb = color
                r.font.bold = bold_all or is_bold
                set_cn(r)


def shade(paragraph, fill):
    """加段落底色。必须按 OOXML 的规定顺序插入，否则 Word 打不开文件。"""
    pPr = paragraph._p.get_or_add_pPr()
    shd = OxmlElement("w:shd")
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:color"), "auto")
    shd.set(qn("w:fill"), fill)
    # w:shd 必须排在 spacing / ind 等元素之前
    pPr.insert_element_before(shd, *TEXT_AFTER_SHD)


def left_bar(paragraph, color="B53518", size="12"):
    """加左侧竖线。w:pBdr 必须排在 w:shd 之前。"""
    pPr = paragraph._p.get_or_add_pPr()
    pbdr = OxmlElement("w:pBdr")
    left = OxmlElement("w:left")
    left.set(qn("w:val"), "single")
    left.set(qn("w:sz"), size)
    left.set(qn("w:space"), "6")
    left.set(qn("w:color"), color)
    pbdr.append(left)
    pPr.insert_element_before(pbdr, "w:shd", *TEXT_AFTER_SHD)


# w:shd 之后允许出现的段落属性（用于确定插入位置）
TEXT_AFTER_SHD = (
    "w:tabs", "w:suppressAutoHyphens", "w:kinsoku", "w:wordWrap",
    "w:overflowPunct", "w:topLinePunct", "w:autoSpaceDE", "w:autoSpaceDN",
    "w:bidi", "w:adjustRightInd", "w:snapToGrid", "w:spacing", "w:ind",
    "w:contextualSpacing", "w:mirrorIndents", "w:suppressOverlap", "w:jc",
    "w:textDirection", "w:textAlignment", "w:textboxTightWrap",
    "w:outlineLvl", "w:divId", "w:cnfStyle", "w:rPr", "w:sectPr", "w:pPrChange",
)


def hr(doc):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(3)
    p.paragraph_format.space_after = Pt(3)
    pPr = p._p.get_or_add_pPr()
    pbdr = OxmlElement("w:pBdr")
    bottom = OxmlElement("w:bottom")
    bottom.set(qn("w:val"), "single")
    bottom.set(qn("w:sz"), "6")
    bottom.set(qn("w:space"), "1")
    bottom.set(qn("w:color"), "D8CFC0")
    pbdr.append(bottom)
    pPr.append(pbdr)


def page_break(doc):
    p = doc.add_paragraph()
    p.paragraph_format.space_after = Pt(0)
    p.add_run().add_break(WD_BREAK.PAGE)


def clean_quote(t):
    t = t.strip()
    for q in ("\u201c", '"'):
        if t.startswith(q) and t.endswith(q) and len(t) > 2:
            return t[1:-1]
    return t


def add_code_block(doc, lines):
    """一整个代码块：逐行成段，但用 keep_with_next 把整块钉在一页上。"""
    if not lines:
        return
    n = len(lines)
    for idx, raw in enumerate(lines):
        p = doc.add_paragraph()
        pf = p.paragraph_format
        pf.space_before = Pt(0)
        pf.space_after = Pt(0)
        pf.line_spacing = 1.0
        pf.left_indent = Cm(0.35)
        # 关键：整块绑定，不许跨页
        pf.keep_together = True
        if idx < n - 1:
            pf.keep_with_next = True
        shade(p, CODE_BG)
        left_bar(p, "C9BFAE", "8")
        r = p.add_run(raw if raw else " ")
        r.font.name = "Consolas"
        r.font.size = Pt(8.2)
        r.font.color.rgb = CODE_INK
        set_cn(r, "等线")
    # 代码块后留一点空
    tail = doc.add_paragraph()
    tail.paragraph_format.space_before = Pt(0)
    tail.paragraph_format.space_after = Pt(0)
    tail.paragraph_format.line_spacing = 1.0
    tail.add_run("").font.size = Pt(3)


def add_table(doc, rows):
    if not rows:
        return
    ncol = rows[0].count("|") - 1
    if ncol <= 0:
        return
    t = doc.add_table(rows=0, cols=ncol)
    t.style = "Table Grid"
    t.alignment = WD_TABLE_ALIGNMENT.CENTER
    for ri, row in enumerate(rows):
        cells = [c.strip() for c in row.strip("|").split("|")]
        cells = (cells + [""] * ncol)[:ncol]
        r = t.add_row()
        trPr = r._tr.get_or_add_trPr()
        trPr.append(OxmlElement("w:cantSplit"))
        if ri == 0:
            th = OxmlElement("w:tblHeader")
            th.set(qn("w:val"), "true")
            trPr.append(th)
        for ci, txt in enumerate(cells):
            cell = r.cells[ci]
            cell.text = ""
            p = cell.paragraphs[0]
            p.paragraph_format.space_after = Pt(1)
            p.paragraph_format.line_spacing = 1.06
            if ri == 0:
                rr = p.add_run(txt)
                rr.font.size = Pt(8.4)
                rr.font.bold = True
                rr.font.color.rgb = RGBColor(0xFF, 0xFF, 0xFF)
                set_cn(rr)
                shd = OxmlElement("w:shd")
                shd.set(qn("w:fill"), HEAD_BG)
                tcPr = cell._tc.get_or_add_tcPr()
                tcPr.insert_element_before(
                    shd, "w:noWrap", "w:tcMar", "w:textDirection",
                    "w:tcFitText", "w:vAlign", "w:hideMark")
            else:
                add_rich(p, txt, 8.4)
    doc.add_paragraph().paragraph_format.space_after = Pt(2)


def build(md_path, out_dir):
    md = open(md_path, encoding="utf-8").read()
    base = os.path.splitext(os.path.basename(md_path))[0]

    doc = Document()
    sec = doc.sections[0]
    sec.page_width, sec.page_height = Cm(21), Cm(29.7)
    sec.left_margin = sec.right_margin = Cm(1.7)
    sec.top_margin = sec.bottom_margin = Cm(1.5)

    st = doc.styles["Normal"]
    st.font.name = "宋体"
    st.font.size = Pt(9)
    st.font.color.rgb = INK
    st.element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    st.paragraph_format.line_spacing = 1.25
    st.paragraph_format.space_after = Pt(3)

    lines = md.split("\n")
    i = 0
    first_h2 = True
    while i < len(lines):
        s = lines[i].rstrip()

        if s.strip() == "---":
            hr(doc)
            i += 1
            continue

        # 表格
        if s.startswith("|"):
            block = []
            while i < len(lines) and lines[i].strip().startswith("|"):
                block.append(lines[i].strip())
                i += 1
            rows = [r for r in block if not all(c in "-: |" for c in r)]
            add_table(doc, rows)
            continue

        # 代码块
        if s.startswith("```"):
            i += 1
            code = []
            while i < len(lines) and not lines[i].strip().startswith("```"):
                code.append(lines[i])
                i += 1
            i += 1
            add_code_block(doc, code)
            continue

        if not s:
            i += 1
            continue

        # 一级标题（书名）
        if s.startswith("# "):
            for _ in range(3):
                doc.add_paragraph().paragraph_format.space_after = Pt(0)
            p = doc.add_paragraph()
            p.alignment = WD_ALIGN_PARAGRAPH.CENTER
            add_rich(p, s[2:], 22, BRAND, bold_all=True)
            hr(doc)
            i += 1
            continue

        # 章
        if s.startswith("## "):
            if not first_h2:
                page_break(doc)
            first_h2 = False
            p = doc.add_paragraph()
            p.paragraph_format.space_before = Pt(6)
            p.paragraph_format.space_after = Pt(6)
            add_rich(p, s[3:], 15, BRAND, bold_all=True)
            hr(doc)
            i += 1
            continue

        if s.startswith("### "):
            p = doc.add_paragraph()
            p.paragraph_format.space_before = Pt(8)
            p.paragraph_format.space_after = Pt(3)
            add_rich(p, s[4:], 11.5, INK, bold_all=True)
            i += 1
            continue

        if s.startswith("#### "):
            p = doc.add_paragraph()
            p.paragraph_format.space_before = Pt(6)
            add_rich(p, s[5:], 10, INK, bold_all=True)
            i += 1
            continue

        # 引用块 = 提示框
        if s.startswith("> "):
            parts = [s[2:]]
            j = i + 1
            while j < len(lines) and lines[j].strip().startswith("> "):
                parts.append(lines[j].strip()[2:])
                j += 1
            p = doc.add_paragraph()
            p.paragraph_format.left_indent = Cm(0.5)
            p.paragraph_format.space_before = Pt(3)
            p.paragraph_format.space_after = Pt(4)
            p.paragraph_format.keep_together = True
            shade(p, NOTE_BG)
            left_bar(p)
            add_rich(p, clean_quote(" ".join(parts)), 8.8, GREY)
            i = j
            continue

        # 勾选框 / 项目符号
        if s.startswith("- [ ] ") or s.startswith("- ") or s.startswith("☐"):
            if s.startswith("- [ ] "):
                txt, mark = s[6:], "☐ "
            elif s.startswith("- "):
                txt, mark = s[2:], "· "
            else:
                txt, mark = s, "☐ "
            p = doc.add_paragraph()
            p.paragraph_format.left_indent = Cm(0.75)
            p.paragraph_format.first_line_indent = Cm(-0.36)
            p.paragraph_format.space_after = Pt(2)
            r0 = p.add_run(mark)
            r0.font.size = Pt(9)
            set_cn(r0)
            add_rich(p, txt, 9)
            i += 1
            continue

        # 有序列表
        if re.match(r"^\d+\.\s", s):
            p = doc.add_paragraph()
            p.paragraph_format.left_indent = Cm(0.75)
            p.paragraph_format.space_after = Pt(2)
            add_rich(p, s, 9)
            i += 1
            continue

        # 普通段落
        p = doc.add_paragraph()
        p.paragraph_format.first_line_indent = Cm(0.45)
        add_rich(p, s, 9)
        i += 1

    docx_path = os.path.join(out_dir, base + ".docx")
    doc.save(docx_path)
    print("docx:", docx_path, "%.1f KB" % (os.path.getsize(docx_path) / 1024))
    return docx_path


def _kill_word():
    """杀掉残留的 Word 进程：COM 多次调用后常留下僵尸实例，导致后续「文档打开失败」。"""
    try:
        subprocess.run(
            ["powershell", "-NoProfile", "-Command",
             "Get-Process WINWORD -ErrorAction SilentlyContinue | Stop-Process -Force"],
            capture_output=True, timeout=60)
        import time
        time.sleep(1.5)
    except Exception:
        pass


def _word_convert(docx_path, pdf_path):
    """调一次 Word COM 转 PDF。返回 True 表示成功。"""
    work = docx_path
    # 用纯 ASCII 临时名，避开中文路径/文件名在 COM 里的编码坑
    tmp_docx = os.path.join(os.environ.get("TEMP", "."), "_bk_src.docx")
    tmp_pdf = os.path.join(os.environ.get("TEMP", "."), "_bk_out.pdf")
    for f in (tmp_docx, tmp_pdf):
        if os.path.exists(f):
            os.remove(f)
    import shutil
    shutil.copyfile(work, tmp_docx)

    ps = (
        "$ErrorActionPreference='Stop';"
        "$w=New-Object -ComObject Word.Application;"
        "$w.Visible=$false;"
        "$w.DisplayAlerts=0;"
        "try{"
        "$d=$w.Documents.Open('%s',$false,$true);"
        "$d.SaveAs('%s',17);"
        "$d.Close(0);"
        "Write-Output 'OK'"
        "}catch{ Write-Output ('ERR:'+$_.Exception.Message) }"
        "finally{ try{$w.Quit()}catch{} }" % (tmp_docx, tmp_pdf)
    )
    try:
        r = subprocess.run(["powershell", "-NoProfile", "-Command", ps],
                           capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=600)
        out = (r.stdout or "") + (r.stderr or "")
    except Exception as e:
        print("     COM 调用异常:", e)
        return False
    if "OK" in out and os.path.exists(tmp_pdf):
        if os.path.exists(pdf_path):
            os.remove(pdf_path)
        shutil.copyfile(tmp_pdf, pdf_path)
        return True
    print("     COM 返回:", out.strip()[:160])
    return False


def to_pdf(docx_path):
    pdf_path = os.path.splitext(docx_path)[0] + ".pdf"
    if os.path.exists(pdf_path):
        os.remove(pdf_path)

    # 最多试 3 次：Word 偶发失败时，杀进程重试几乎都能过
    for attempt in range(1, 4):
        _kill_word()
        if _word_convert(docx_path, pdf_path):
            print("pdf :", pdf_path, "%.1f KB" % (os.path.getsize(pdf_path) / 1024))
            try:
                import pymupdf
                d = pymupdf.open(pdf_path)
                print("      页数 %d" % d.page_count)
                d.close()
            except Exception:
                pass
            return pdf_path
        print("     第 %d 次转换失败，重试…" % attempt)

    print("!! PDF 生成失败（已重试 3 次）")
    return None


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("用法: python tools/build_booklet.py <md> [out_dir]")
        sys.exit(1)
    md_path = sys.argv[1]
    out_dir = sys.argv[2] if len(sys.argv) > 2 else os.path.dirname(md_path)
    os.makedirs(out_dir, exist_ok=True)
    to_pdf(build(md_path, out_dir))
