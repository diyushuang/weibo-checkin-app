#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把《微博控评文案_三账号合集_v2.csv》编译成 app 内置的预设文案包。

产物：app/src/main/assets/preset_texts.json

为什么要「编译」而不是运行时读 CSV：
- CSV 带 BOM、字段里有换行与逗号，Android 上没有现成的 CSV 解析器，
  在客户端手写一个只为读一份静态文件的解析器不划算；
- 预设包是被打进 APK 的只读数据，生成期就应该把格式问题一次性挡掉。

分流（与 core 的 EngagePreset.kindOf 一一对应）：
1. 正文 > 140 字 → 发帖库（评论/转发有平台硬限，发不出去）
2. 分类 = 日常水帖/养号文案 → 发帖库
3. 分类 = 万能短评 → 转发库
4. 其余（商务代言 / 影视作品 / 杂志与时尚 / 晚会活动与综艺 / 话术参考）→ 评论库

注意：**产物里不写 kind 字段**。分流规则只在 Kotlin 侧算一次（EngagePreset.kindOf），
这里算出来的 kind 只用于打印统计，用于生成完立刻能核对分流数对不对。

用法：
    python tools/gen_preset_texts.py <CSV路径>
    或设置环境变量 WCM_PRESET_CSV 指向源 CSV。

说明：源 CSV 不随仓库分发，请通过命令行参数或 WCM_PRESET_CSV 传入，
不在脚本里写死任何本机绝对路径。
"""
import csv
import json
import os
import sys
import hashlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "preset_texts.json")

DEFAULT_CSV = os.environ.get("WCM_PRESET_CSV", "")

COMMENT_LIMIT = 140
POST_CATEGORIES = {"日常水帖/养号文案"}
REPOST_CATEGORIES = {"万能短评"}


def kind_of(body: str, category: str) -> str:
    if len(body) > COMMENT_LIMIT:
        return "post"
    if category in POST_CATEGORIES:
        return "post"
    if category in REPOST_CATEGORIES:
        return "repost"
    return "comment"


def main() -> int:
    src = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_CSV
    if not src:
        print("请传入源 CSV 路径，或设置环境变量 WCM_PRESET_CSV。", file=sys.stderr)
        return 1
    if not os.path.exists(src):
        print("找不到源文件：%s" % src, file=sys.stderr)
        return 1

    with open(src, encoding="utf-8-sig", newline="") as fp:
        rows = list(csv.DictReader(fp))

    items = []
    seen = set()
    stats = {}
    dropped = 0
    for row in rows:
        body = (row.get("文案") or "").strip()
        if not body:
            dropped += 1
            continue
        # 正文去重：CSV 自身声称已去重，这里再兜一次，避免来源换版本后重复入库
        key = hashlib.sha1(body.encode("utf-8")).hexdigest()
        if key in seen:
            dropped += 1
            continue
        seen.add(key)
        category = (row.get("分类") or "").strip()
        project = (row.get("项目") or "").strip()
        kind = kind_of(body, category)
        stats[kind] = stats.get(kind, 0) + 1
        items.append({"b": body, "c": category, "p": project})

    payload = {
        "v": 1,
        "source": os.path.basename(src),
        "generatedAt": "2026-11-21",
        "items": items,
    }

    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as fp:
        json.dump(payload, fp, ensure_ascii=False, separators=(",", ":"))

    size = os.path.getsize(OUT)
    print("写入 %s" % OUT)
    print("  条数 %d（丢弃 %d）" % (len(items), dropped))
    for k in ("post", "comment", "repost"):
        print("  %-8s %d" % (k, stats.get(k, 0)))
    print("  体积 %.1f KB" % (size / 1024.0))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
