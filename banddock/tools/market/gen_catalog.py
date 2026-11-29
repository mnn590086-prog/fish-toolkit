#!/usr/bin/env python3
"""把一堆 .rpk 扫成 market.json：自动算大小和 sha256。

用法：
  python3 tools/market/gen_catalog.py <rpk目录> [名称] [基地址] > market.json
例：
  python3 tools/market/gen_catalog.py ./rpk "我的市场" https://cdn.example.com/band/ > market.json

要填的只有显示名（可选，取自 rpk 文件名）与 summary（留空，人工补更有信息量）。
"""
import hashlib
import json
import os
import sys

def main(argv):
    if len(argv) < 2:
        print(__doc__, file=sys.stderr)
        return 2
    d = argv[1]
    name = argv[2] if len(argv) > 2 else "BandDock 市场"
    base = argv[3] if len(argv) > 3 else ""
    if base and not base.endswith("/"):
        base += "/"
    items = []
    for fn in sorted(os.listdir(d)):
        if not fn.lower().endswith(".rpk"):
            continue
        p = os.path.join(d, fn)
        if not os.path.isfile(p):
            continue
        data = open(p, "rb").read()
        items.append({
            "id": os.path.splitext(fn)[0],
            "name": os.path.splitext(fn)[0],
            "version": "1.0.0",
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
            "url": base + fn,
            "summary": "",
        })
    print(json.dumps({"name": name, "items": items}, ensure_ascii=False, indent=2))
    return 0

if __name__ == "__main__":
    sys.exit(main(sys.argv))
