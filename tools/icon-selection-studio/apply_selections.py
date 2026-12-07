#!/usr/bin/env python3
"""
Applies all APPROVED_REPLACE selections from tools/icon-selection-studio/icon-selection-data.json
to Android VectorDrawable XMLs and generates GuTubeIcons.java semantic registry.
"""

import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
REPO_ROOT = Path(__file__).resolve().parents[2]
STUDIO_DIR = Path(__file__).resolve().parent
SEL_FILE = STUDIO_DIR / "icon-selection-data.json"
MOBILE_DRAWABLE = REPO_ROOT / "mobile" / "src" / "stmobile" / "res" / "drawable"
COMMON_DRAWABLE = REPO_ROOT / "common" / "src" / "main" / "res" / "drawable"
COMMON_NODPI = REPO_ROOT / "common" / "src" / "main" / "res" / "drawable-nodpi"
REGISTRY_OUT = REPO_ROOT / "mobile" / "src" / "stmobile" / "java" / "com" / "newtube" / "mobile" / "ui" / "common" / "GuTubeIcons.java"


def svg_to_vector_xml(svg_path: Path, width: str, height: str, tint: str | None) -> str:
    root = ET.fromstring(svg_path.read_text(encoding="utf-8"))
    vb = root.attrib.get("viewBox", "0 0 256 256").split()
    vw = vb[2] if len(vb) == 4 else "256"
    vh = vb[3] if len(vb) == 4 else "256"

    lines = [
        '<?xml version="1.0" encoding="utf-8"?>',
        '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
        f'    android:width="{width}"',
        f'    android:height="{height}"',
        f'    android:viewportWidth="{vw}"',
        f'    android:viewportHeight="{vh}"' + ('' if tint else '>'),
    ]
    if tint:
        lines.append(f'    android:tint="{tint}">')

    for el in root.iter():
        if el.tag.split("}")[-1] != "path":
            continue
        d = el.attrib.get("d", "").strip()
        if not d:
            continue
        lines.append('    <path')
        lines.append('        android:fillColor="#FFFFFFFF"')
        lines.append(f'        android:pathData="{d}" />')
    lines.append('</vector>')
    return "\n".join(lines) + "\n"


def read_existing_dims_and_tint(xml_path: Path):
    try:
        root = ET.parse(xml_path).getroot()
        w = root.attrib.get(ANDROID_NS + "width", "24dp")
        h = root.attrib.get(ANDROID_NS + "height", "24dp")
        t = root.attrib.get(ANDROID_NS + "tint")
        return w, h, t
    except Exception:
        return "24dp", "24dp", None


def main():
    data = json.loads(SEL_FILE.read_text(encoding="utf-8"))
    selections = data.get("selections", {})

    applied_designs = 0
    applied_resources = 0
    skipped = 0
    unresolved = []
    registry_entries = {}

    for design_id, entry in selections.items():
        status = entry.get("status")
        if status != "APPROVED_REPLACE":
            skipped += 1
            continue

        si = entry.get("selectedIcon", {})
        apath = si.get("assetPath", "")
        svg_path = STUDIO_DIR / apath
        if not apath or not svg_path.is_file():
            unresolved.append((design_id, entry.get("canonicalKey"), f"Missing SVG: {apath}"))
            continue

        applied_designs += 1
        ckey = entry.get("canonicalKey", design_id)
        resources = entry.get("originalResources", [])

        for res_name in resources:
            mob_xml = MOBILE_DRAWABLE / f"{res_name}.xml"
            com_xml = COMMON_DRAWABLE / f"{res_name}.xml"
            com_png = COMMON_NODPI / f"{res_name}.png"

            if mob_xml.is_file():
                w, h, t = read_existing_dims_and_tint(mob_xml)
                mob_xml.write_text(svg_to_vector_xml(svg_path, w, h, t), encoding="utf-8")
                applied_resources += 1
                registry_entries.setdefault(ckey, res_name)
            elif com_xml.is_file():
                w, h, t = read_existing_dims_and_tint(com_xml)
                com_xml.write_text(svg_to_vector_xml(svg_path, w, h, t), encoding="utf-8")
                applied_resources += 1
                registry_entries.setdefault(ckey, res_name)
            elif com_png.is_file():
                com_png.unlink()
                com_xml.write_text(svg_to_vector_xml(svg_path, "24dp", "24dp", None), encoding="utf-8")
                applied_resources += 1
                registry_entries.setdefault(ckey, res_name)
            else:
                unresolved.append((design_id, res_name, "Target resource not found in mobile or common"))

    # Generate GuTubeIcons.java universal semantic registry
    java_lines = [
        "package com.newtube.mobile.ui.common;",
        "",
        "import androidx.annotation.DrawableRes;",
        "import com.liskovsoft.smartyoutubetv2.tv.R;",
        "",
        "/**",
        " * Universal semantic icon registry mapping canonical GuTube Video &amp; Music icon keys",
        " * to their approved drawable resources.",
        " */",
        "public final class GuTubeIcons {",
        "    private GuTubeIcons() {",
        "    }",
        "",
    ]
    used_const = set()
    for ckey in sorted(registry_entries.keys()):
        res_name = registry_entries[ckey]
        const_name = re.sub(r"[^A-Za-z0-9_]", "_", ckey).upper()
        if const_name in used_const:
            continue
        used_const.add(const_name)
        java_lines.append(f"    @DrawableRes public static final int {const_name} = R.drawable.{res_name};")
    java_lines.append("}")
    java_lines.append("")
    REGISTRY_OUT.write_text("\n".join(java_lines), encoding="utf-8")

    print(f"APPLIED_DESIGNS={applied_designs}")
    print(f"APPLIED_RESOURCES={applied_resources}")
    print(f"SKIPPED={skipped}")
    print(f"UNRESOLVED={len(unresolved)}")
    for u in unresolved:
        print("UNRESOLVED_ITEM:", u)


if __name__ == "__main__":
    main()
