# -*- coding: utf-8 -*-
"""用 faster-whisper 把会议录音转成带时间戳的文字。

用法：
    set HF_ENDPOINT=https://hf-mirror.com
    python tools/transcribe_audio.py "<m4a 路径>" "<输出 txt 路径>"

说明：
- 模型用小体积的 small（中文识别够用，CPU 上 30 分钟音频约 10-20 分钟）
- 首次运行会从 hf-mirror 下载模型（约 500 MB），之后走本地缓存
- 输出格式：[mm:ss] 一句话
"""

import os
import sys

os.environ.setdefault("HF_ENDPOINT", "https://hf-mirror.com")

from faster_whisper import WhisperModel  # noqa: E402


def fmt(sec):
    """秒数 → mm:ss / hh:mm:ss。"""
    sec = int(sec)
    h, rem = divmod(sec, 3600)
    m, s = divmod(rem, 60)
    if h:
        return "%d:%02d:%02d" % (h, m, s)
    return "%02d:%02d" % (m, s)


def main():
    if len(sys.argv) < 2:
        print("用法: python tools/transcribe_audio.py <音频> [输出txt]")
        return 1
    audio = sys.argv[1]
    out = sys.argv[2] if len(sys.argv) > 2 else os.path.splitext(audio)[0] + "_转写.txt"

    print("加载模型（首次会下载）…")
    model = WhisperModel("small", device="cpu", compute_type="int8",
                         download_root=os.path.join(os.path.expanduser("~"), ".cache", "whisper"))
    print("开始转写:", audio)

    segments, info = model.transcribe(
        audio,
        language="zh",
        beam_size=5,
        vad_filter=True,                      # 过滤静音，避免大段空白
        vad_parameters=dict(min_silence_duration_ms=500),
        initial_prompt="以下是一场关于反诈剧本杀 App 项目的中文会议讨论，"
                       "涉及开发、剧本、答辩、测试、排版等内容。",
    )
    print("检测语言: %s（置信度 %.2f），音频时长 %.1f 分钟"
          % (info.language, info.language_probability, info.duration / 60))

    lines = []
    for seg in segments:
        line = "[%s] %s" % (fmt(seg.start), seg.text.strip())
        lines.append(line)
        print(line, flush=True)

    with open(out, "w", encoding="utf-8") as f:
        f.write("\n".join(lines))
    print("\n已保存:", out, "共", len(lines), "段")
    return 0


if __name__ == "__main__":
    sys.exit(main())
