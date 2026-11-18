#!/usr/bin/env python3
"""Сборка локальной OUI-базы для приложения из официальных реестров IEEE.

Источники (MA-L, MA-M, MA-S):
  https://standards-oui.ieee.org/oui/oui.csv
  https://standards-oui.ieee.org/oui28/mam.csv
  https://standards-oui.ieee.org/oui36/oui36.csv

Результат: android/app/src/main/assets/oui.tsv, строки `PREFIX<TAB>Vendor\\n`
(UTF-8, PREFIX в верхнем регистре без разделителей, отсортировано, без заголовка).

Только стандартная библиотека. Запуск из корня репозитория:
  python3 -I tools/oui_build.py
  python3 -I tools/oui_build.py --from-dir <папка с уже скачанными CSV>
"""
import argparse
import csv
import io
import re
import sys
import tempfile
import urllib.request
from pathlib import Path

# (имя файла в кэше, URL, длина префикса, название реестра)
REGISTRIES = [
    ("oui.csv", "https://standards-oui.ieee.org/oui/oui.csv", 6, "MA-L"),
    ("mam.csv", "https://standards-oui.ieee.org/oui28/mam.csv", 7, "MA-M"),
    ("oui36.csv", "https://standards-oui.ieee.org/oui36/oui36.csv", 9, "MA-S"),
]

USER_AGENT = "oui-build/1.0"
DEFAULT_OUT = Path(__file__).resolve().parent.parent / "android/app/src/main/assets/oui.tsv"
HEX_RE = re.compile(r"^[0-9A-F]+$")


def download(url: str, dest: Path) -> None:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=60) as resp:
        data = resp.read()
    dest.write_bytes(data)


def parse(path: Path, prefix_len: int, skipped: dict) -> dict:
    """Возвращает {PREFIX: Vendor} из одного CSV."""
    text = path.read_bytes().decode("utf-8-sig")
    out = {}
    for row in csv.DictReader(io.StringIO(text, newline="")):
        prefix = (row.get("Assignment") or "").strip().upper()
        name = " ".join((row.get("Organization Name") or "").split())
        if not name or name.lower() == "private":
            skipped["private_or_empty"] += 1
            continue
        if len(prefix) != prefix_len or not HEX_RE.match(prefix):
            skipped["bad_prefix"] += 1
            continue
        out[prefix] = name
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--from-dir", type=Path,
                    help="собрать из уже скачанных oui.csv, mam.csv, oui36.csv (без сети)")
    ap.add_argument("--cache-dir", type=Path,
                    help="куда скачивать CSV (по умолчанию — системный temp)")
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT,
                    help=f"выходной файл (по умолчанию {DEFAULT_OUT})")
    args = ap.parse_args()

    if args.from_dir:
        src_dir = args.from_dir
    else:
        src_dir = args.cache_dir or Path(tempfile.gettempdir()) / "oui-build"
        src_dir.mkdir(parents=True, exist_ok=True)

    skipped = {"private_or_empty": 0, "bad_prefix": 0}
    merged = {}
    for fname, url, plen, label in REGISTRIES:
        path = src_dir / fname
        if not args.from_dir:
            print(f"{label}: скачиваю {url}")
            download(url, path)
        elif not path.is_file():
            print(f"{label}: нет файла {path}", file=sys.stderr)
            return 1
        entries = parse(path, plen, skipped)
        print(f"{label}: {len(entries)} записей")
        merged.update(entries)

    args.out.parent.mkdir(parents=True, exist_ok=True)
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        for prefix in sorted(merged):
            f.write(f"{prefix}\t{merged[prefix]}\n")

    print(f"Пропущено: Private/пустых {skipped['private_or_empty']}, "
          f"некорректных префиксов {skipped['bad_prefix']}")
    print(f"Итого: {len(merged)} записей, {args.out.stat().st_size} байт -> {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
