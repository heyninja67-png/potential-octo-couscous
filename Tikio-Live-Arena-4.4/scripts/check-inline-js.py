#!/usr/bin/env python3
"""Extract inline scripts from index.html and syntax-check them with Node."""
from pathlib import Path
import re
import subprocess
import tempfile

html = Path("index.html").read_text(encoding="utf-8")
blocks = re.findall(r"<script\b(?![^>]*\bsrc=)[^>]*>(.*?)</script\s*>", html, flags=re.I | re.S)
if not blocks:
    raise SystemExit("No inline JavaScript blocks found in index.html")
with tempfile.TemporaryDirectory(prefix="tikio-js-check-") as temp:
    for index, block in enumerate(blocks, start=1):
        path = Path(temp) / f"inline-{index}.js"
        path.write_text(block, encoding="utf-8")
        result = subprocess.run(["node", "--check", str(path)], capture_output=True, text=True)
        if result.returncode:
            print(result.stdout, end="")
            print(result.stderr, end="")
            raise SystemExit(f"Inline script {index} failed syntax check")
print(f"OK: {len(blocks)} inline script(s) passed Node syntax check")
