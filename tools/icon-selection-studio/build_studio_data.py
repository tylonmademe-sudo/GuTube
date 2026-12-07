#!/usr/bin/env python3
"""
Builds the standalone GuTube Icon Selection Studio inventory JSON from the
read-only audit CSVs and Android resource files without modifying any app files.
"""

import csv
import json
import os
import re
import xml.etree.ElementTree as ET
from pathlib import Path

ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

REPO_ROOT = Path(__file__).resolve().parents[2]
STUDIO_DIR = Path(__file__).resolve().parent
DATA_DIR = STUDIO_DIR / "data"
PHOSPHOR_DIR = STUDIO_DIR / "libraries" / "phosphor"

UPLOAD_PKG = Path(os.environ.get("USERPROFILE", str(Path.home()))) / "Desktop" / "GuTube_Icon_Upload_Package"
MANIFEST_CSV = UPLOAD_PKG / "02_ICON_RESOURCE_MANIFEST.csv"
USAGE_CSV_1 = UPLOAD_PKG / "03_ICON_USAGE_MAP_part1.csv"
USAGE_CSV_2 = UPLOAD_PKG / "03_ICON_USAGE_MAP_part2.csv"

# Curated semantic mappings to real Phosphor icon base names (verified against libraries/phosphor).
# Confidence: "exact" when visual/semantic match is direct, "suggested" when approximate.
PHOSPHOR_MAP = {
    "play": ("play", "exact", ["play-circle", "play-pause"]),
    "pause": ("pause", "exact", ["pause-circle", "play-pause"]),
    "next": ("skip-forward", "exact", ["fast-forward", "caret-right"]),
    "previous": ("skip-back", "exact", ["rewind", "caret-left"]),
    "fast_forward": ("fast-forward", "exact", ["skip-forward", "caret-double-right"]),
    "rewind": ("rewind", "exact", ["skip-back", "caret-double-left"]),
    "replay": ("arrow-counter-clockwise", "suggested", ["repeat", "arrows-clockwise"]),
    "shuffle": ("shuffle", "exact", ["shuffle-angular", "arrows-left-right"]),
    "repeat": ("repeat", "exact", ["repeat-once", "arrows-clockwise"]),
    "repeat_one": ("repeat-once", "exact", ["repeat"]),
    "volume_up": ("speaker-high", "exact", ["speaker-low", "speaker-simple-high"]),
    "volume_off": ("speaker-slash", "exact", ["speaker-x", "speaker-simple-slash"]),
    "headphones": ("headphones", "exact", ["earbuds", "music-notes"]),
    "equalizer": ("equalizer", "exact", ["sliders", "faders"]),
    "queue": ("queue", "exact", ["list-plus", "playlist"]),
    "playlist_add": ("list-plus", "exact", ["playlist", "plus"]),
    "playlists": ("playlist", "exact", ["queue", "music-notes"]),
    "lyrics": ("quotes", "suggested", ["article", "text-align-left"]),
    "cast": ("cast", "exact", ["screencast", "airplay"]),
    "cc": ("closed-captioning", "exact", ["subtitles"]),
    "subtitles": ("subtitles", "exact", ["closed-captioning"]),
    "fullscreen": ("corners-out", "exact", ["arrows-out-simple", "frame-corners"]),
    "fullscreen_exit": ("corners-in", "exact", ["arrows-in-simple"]),
    "minimize": ("caret-down", "suggested", ["corners-in", "arrow-down"]),
    "lock": ("lock", "exact", ["lock-simple", "lock-key"]),
    "locked": ("lock-key", "exact", ["lock", "lock-open"]),
    "screenshot": ("camera", "suggested", ["aperture", "screencast"]),
    "home": ("house", "exact", ["house-line", "house-simple"]),
    "shorts": ("film-reel", "suggested", ["video", "play-circle"]),
    "subscriptions": ("stack", "suggested", ["collection", "rows"]),
    "you": ("user-circle", "exact", ["user", "person"]),
    "downloads": ("download-simple", "exact", ["arrow-line-down", "cloud-arrow-down"]),
    "download": ("download-simple", "exact", ["arrow-down", "cloud-arrow-down"]),
    "search": ("magnifying-glass", "exact", ["magnifying-glass-plus"]),
    "mic": ("microphone", "exact", ["microphone-stage"]),
    "back": ("arrow-left", "exact", ["caret-left"]),
    "close": ("x", "exact", ["x-circle"]),
    "check": ("check", "exact", ["check-circle"]),
    "add": ("plus", "exact", ["plus-circle"]),
    "delete": ("trash", "exact", ["trash-simple", "x"]),
    "share": ("share-fat", "suggested", ["share-network", "export"]),
    "more_vert": ("dots-three-vertical", "exact", ["dots-three", "list"]),
    "more_horiz": ("dots-three", "exact", ["dots-three-vertical"]),
    "chevron_right": ("caret-right", "exact", ["arrow-right"]),
    "expand": ("caret-down", "exact", ["arrows-out-simple"]),
    "history": ("clock-counter-clockwise", "exact", ["clock"]),
    "watch_later": ("clock", "exact", ["clock-countdown"]),
    "thumb_up": ("thumbs-up", "exact", ["heart"]),
    "thumb_down": ("thumbs-down", "exact", []),
    "heart": ("heart", "exact", ["thumbs-up", "star"]),
    "star": ("star", "exact", ["sparkle"]),
    "comment": ("chat-circle", "exact", ["chat-text", "chats"]),
    "reply": ("arrow-bend-up-left", "suggested", ["chat-circle"]),
    "send": ("paper-plane-right", "exact", ["paper-plane-tilt"]),
    "pin": ("push-pin", "exact", ["push-pin-simple"]),
    "translate": ("translate", "exact", ["globe"]),
    "bell": ("bell", "exact", ["bell-ringing"]),
    "settings": ("gear", "exact", ["gear-six", "sliders-horizontal"]),
    "tune": ("sliders-horizontal", "exact", ["faders", "gear"]),
    "car": ("car", "exact", ["steering-wheel"]),
    "storage": ("hard-drive", "exact", ["database", "folder"]),
    "account": ("user-circle", "exact", ["user", "users"]),
    "info": ("info", "exact", ["question"]),
    "warning": ("warning", "exact", ["warning-circle"]),
    "bug": ("bug", "exact", ["wrench"]),
    "update": ("arrow-circle-up", "suggested", ["arrows-clockwise", "download-simple"]),
    "speed": ("gauge", "suggested", ["fast-forward", "lightning"]),
    "folder": ("folder", "exact", ["folder-open"]),
    "music": ("music-notes", "exact", ["music-note", "disc"]),
    "video": ("video-camera", "suggested", ["film-strip", "monitor-play"]),
    "live": ("broadcast", "exact", ["radio", "wifi-high"]),
    "palette": ("palette", "exact", ["paint-brush"]),
    "drag_handle": ("dots-six-vertical", "exact", ["equals", "list"]),
    "calendar": ("calendar", "exact", ["clock"]),
    "save": ("bookmark-simple", "exact", ["floppy-disk"]),
    "library": ("books", "suggested", ["playlist", "music-notes"]),
    "empty": ("tray", "suggested", ["folder-open", "magnifying-glass"]),
    "sleep_timer": ("moon", "suggested", ["timer", "clock"]),
    "album": ("vinyl-record", "exact", ["disc", "music-notes"]),
    "artist": ("microphone-stage", "suggested", ["user", "users"]),
}


def phosphor_weights_for(icon_name: str):
    weights = []
    for w in ("thin", "light", "regular", "bold", "fill", "duotone"):
        fname = f"{icon_name}.svg" if w == "regular" else f"{icon_name}-{w}.svg"
        p = PHOSPHOR_DIR / w / fname
        if p.is_file():
            weights.append({"weight": w, "path": f"libraries/phosphor/{w}/{fname}"})
    return weights


def canonical_key_for(name: str) -> str:
    k = name
    for prefix in (
        "ic_nav_", "ic_player_", "ic_watch_", "ic_meetune_", "ic_mobile_",
        "ic_shorts_", "ic_settings_", "ic_comment_", "ic_about_", "ic_menu_",
        "ic_shortcut_", "ic_you_", "ic_badge_", "ic_sheet_", "ic_chips_",
        "ic_notification_", "ic_desc_", "ic_", "icon_", "action_", "settings_"
    ):
        if k.startswith(prefix):
            k = k[len(prefix):]
            break
    k = re.sub(r"_(rounded|outline|fill|filled)$", "", k)
    aliases = {
        "back_arrow": "back",
        "thumb_up": "thumb_up",
        "thumb_down": "thumb_down",
        "volume_up": "volume_up",
        "volume_off": "volume_off",
        "chapter_chevron": "chevron_right",
        "hold_speed": "fast_forward",
        "downloads": "download",
        "download": "download",
        "channel_placeholder": "account",
        "avatar": "account",
        "my_videos": "playlists",
        "hyped": "star",
        "hype_star": "star",
        "bug_report": "bug",
        "drag_handle": "drag_handle",
        "sleep": "sleep_timer",
    }
    return aliases.get(k, k)


def categorize(name: str, res_type: str, module: str, is_special: bool, usage_count: int) -> str:
    if is_special:
        if "launcher" in name or "app_icon" in name or "gutube_mark" in name:
            return "Launcher & Brand"
        return "Special & Animated"
    if module == "common" and usage_count == 0:
        return "Legacy TV (Unused)"
    if name.startswith("ic_nav_") or name.startswith("ic_shortcut_"):
        return "Navigation"
    if name.startswith("ic_shorts_"):
        return "Shorts"
    if name.startswith("ic_meetune_"):
        return "Music (MeeTune)"
    if name.startswith("ic_player_") or name.startswith("ic_notification_"):
        return "Player & Playback"
    if name.startswith("ic_badge_"):
        return "Badges & Status"
    if name.startswith("ic_comment_") or name.startswith("ic_menu_"):
        return "Channel & Comments"
    if name.startswith("ic_settings_") or name.startswith("settings_") or name.startswith("ic_about_"):
        return "Settings & System"
    if "launcher" in name or "app_icon" in name or "gutube_mark" in name or "youtube_mark" in name:
        return "Launcher & Brand"
    return "Actions & General"


def size_token_for(dims: str, category: str, is_special: bool, usages: list) -> str:
    if is_special or category in ("Launcher & Brand", "Special & Animated"):
        return "ICON_SPECIAL"
    if category == "Badges & Status" or "13dp" in dims or "14dp" in dims or "16dp" in dims or "18dp" in dims:
        return "ICON_XS"
    if "20dp" in dims:
        return "ICON_SM"
    if "36dp" in dims or "40dp" in dims:
        return "ICON_LG"
    # Inspect rendered XML sizes if available
    rendered = " ".join(u.get("usage_context_if_identifiable", "") for u in usages)
    if "48dpx48dp" in rendered or "52dpx52dp" in rendered or "72dpx72dp" in rendered:
        return "ICON_XL"
    return "ICON_MD"


def vector_xml_to_svg(xml_path: Path) -> str | None:
    try:
        tree = ET.parse(xml_path)
        root = tree.getroot()
    except Exception:
        return None
    tag = root.tag.split("}")[-1]
    if tag != "vector":
        return None
    vw = root.attrib.get(ANDROID_NS + "viewportWidth") or root.attrib.get(ANDROID_NS + "width", "24").replace("dp", "").replace("px", "")
    vh = root.attrib.get(ANDROID_NS + "viewportHeight") or root.attrib.get(ANDROID_NS + "height", "24").replace("dp", "").replace("px", "")

    def convert_color(c: str | None, default: str = "none") -> str:
        if not c:
            return default
        if c.startswith("@") or c.startswith("?"):
            return "currentColor"
        if c.startswith("#") and len(c) == 9:  # #AARRGGBB -> rgba or #RRGGBB
            a = int(c[1:3], 16) / 255.0
            r = int(c[3:5], 16)
            g = int(c[5:7], 16)
            b = int(c[7:9], 16)
            if a == 0:
                return "none"
            if a >= 0.99:
                return f"#{c[3:]}"
            return f"rgba({r},{g},{b},{a:.2f})"
        return "currentColor" if c.lower() in ("#ffffff", "#ffffffff", "#000000", "#ff000000") else c

    parts = []

    def walk(node):
        ntag = node.tag.split("}")[-1]
        if ntag == "group":
            tx = float(node.attrib.get(ANDROID_NS + "translateX", 0) or 0)
            ty = float(node.attrib.get(ANDROID_NS + "translateY", 0) or 0)
            sx = float(node.attrib.get(ANDROID_NS + "scaleX", 1) or 1)
            sy = float(node.attrib.get(ANDROID_NS + "scaleY", 1) or 1)
            rot = float(node.attrib.get(ANDROID_NS + "rotation", 0) or 0)
            px = float(node.attrib.get(ANDROID_NS + "pivotX", 0) or 0)
            py = float(node.attrib.get(ANDROID_NS + "pivotY", 0) or 0)
            tf = []
            if tx or ty:
                tf.append(f"translate({tx},{ty})")
            if rot:
                tf.append(f"rotate({rot},{px},{py})")
            if sx != 1 or sy != 1:
                tf.append(f"translate({px},{py}) scale({sx},{sy}) translate({-px},{-py})")
            t_attr = f' transform="{" ".join(tf)}"' if tf else ""
            parts.append(f"<g{t_attr}>")
            for ch in node:
                walk(ch)
            parts.append("</g>")
        elif ntag == "path":
            d = node.attrib.get(ANDROID_NS + "pathData", "")
            if not d:
                return
            fc = convert_color(node.attrib.get(ANDROID_NS + "fillColor"), "none")
            sc = convert_color(node.attrib.get(ANDROID_NS + "strokeColor"), "none")
            sw = node.attrib.get(ANDROID_NS + "strokeWidth", "")
            cap = node.attrib.get(ANDROID_NS + "strokeLineCap", "")
            join = node.attrib.get(ANDROID_NS + "strokeLineJoin", "")
            ft = node.attrib.get(ANDROID_NS + "fillType", "")
            fa = node.attrib.get(ANDROID_NS + "fillAlpha", "")
            sa = node.attrib.get(ANDROID_NS + "strokeAlpha", "")
            attrs = [f'd="{d}"', f'fill="{fc}"']
            if sc != "none":
                attrs.append(f'stroke="{sc}"')
            if sw:
                attrs.append(f'stroke-width="{sw}"')
            if cap:
                attrs.append(f'stroke-linecap="{cap}"')
            if join:
                attrs.append(f'stroke-linejoin="{join}"')
            if ft == "evenOdd":
                attrs.append('fill-rule="evenodd"')
            if fa:
                attrs.append(f'fill-opacity="{fa}"')
            if sa:
                attrs.append(f'stroke-opacity="{sa}"')
            parts.append(f'<path {" ".join(attrs)}/>')

    for child in root:
        walk(child)
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}">{"".join(parts)}</svg>'


def resolve_composite_preview(xml_path: Path, name_to_path: dict):
    """Best-effort read-only preview for selector / adaptive-icon / animated-vector XMLs."""
    try:
        text = xml_path.read_text(encoding="utf-8", errors="ignore")
    except Exception:
        return None, None
    # Prefer a referenced @drawable/ic_* or @mipmap/* that is a vector or raster
    refs = re.findall(r'@(?:drawable|mipmap)/([A-Za-z0-9_]+)', text)
    for ref in refs:
        if ref in name_to_path:
            target = REPO_ROOT / name_to_path[ref]
            if target.suffix == ".xml":
                svg = vector_xml_to_svg(target)
                if svg:
                    return svg, None
            elif target.suffix.lower() in (".png", ".webp", ".jpg", ".jpeg"):
                return None, name_to_path[ref].replace("\\", "/")
    # Check inline <vector> inside animated-vector (<aapt:attr name="android:drawable">)
    if "<vector" in text:
        m = re.search(r"<vector[\s\S]*?</vector>", text)
        if m:
            try:
                tmp_root = ET.fromstring(m.group(0))
                # Write minimal inline parse
                vw = tmp_root.attrib.get(ANDROID_NS + "viewportWidth", "24")
                vh = tmp_root.attrib.get(ANDROID_NS + "viewportHeight", "24")
                paths = []
                for p in tmp_root.iter():
                    if p.tag.split("}")[-1] == "path":
                        d = p.attrib.get(ANDROID_NS + "pathData", "")
                        if d:
                            paths.append(f'<path d="{d}" fill="currentColor"/>')
                if paths:
                    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {vw} {vh}">{"".join(paths)}</svg>', None
            except Exception:
                pass
    return None, None


def main():
    DATA_DIR.mkdir(parents=True, exist_ok=True)
    with open(MANIFEST_CSV, encoding="utf-8-sig", newline="") as f:
        manifest_rows = list(csv.DictReader(f))
    with open(USAGE_CSV_1, encoding="utf-8-sig", newline="") as f:
        usage_rows = list(csv.DictReader(f))
    with open(USAGE_CSV_2, encoding="utf-8-sig", newline="") as f:
        usage_rows.extend(csv.DictReader(f))

    usages_by_name = {}
    for u in usage_rows:
        usages_by_name.setdefault(u["icon_resource_name"], []).append(u)

    name_to_path = {r["resource_name"]: r["exact_file_path"] for r in manifest_rows if r["exact_file_path"]}

    # Consolidate exact pathData duplicates (DUP-01..DUP-18) into one card per visual design,
    # keeping standalone cards for all non-duplicate entries -> 340 - 21 = 319 unique design cards!
    dup_buckets = {}
    cards = []

    def build_card(entries):
        primary = entries[0]
        # Prefer mobile non-unused resource as primary representative
        for e in entries:
            if e["module"] == "mobile" and e["unused_status"] == "USED":
                primary = e
                break
        names = [e["resource_name"] for e in entries]
        all_usages = []
        for n in names:
            all_usages.extend(usages_by_name.get(n, []))

        scopes = sorted({u["shared_or_app_specific"] for u in all_usages})
        if ("video_specific" in scopes and "music_specific" in scopes) or "shared" in scopes:
            module_scope = "SHARED"
        elif "music_specific" in scopes:
            module_scope = "MUSIC"
        elif "car_specific" in scopes:
            module_scope = "CAR"
        elif "video_specific" in scopes:
            module_scope = "VIDEO"
        elif primary["module"] == "common":
            module_scope = "COMMON_LEGACY"
        else:
            module_scope = "SHARED" if primary["resource_name"].startswith("ic_mobile_") else "VIDEO"

        rtype = primary["resource_type"]
        is_special = rtype in ("xml", "canvas", "lottie") or (
            primary["drawable_or_mipmap"] == "mipmap"
        )
        special_reason = None
        if rtype == "xml":
            p_text = (REPO_ROOT / primary["exact_file_path"]).read_text(encoding="utf-8", errors="ignore") if primary["exact_file_path"] else ""
            if "<animated-vector" in p_text:
                special_reason = "AnimatedVectorDrawable: depends on animated path/property morphing."
            elif "<adaptive-icon" in p_text:
                special_reason = "Adaptive launcher icon: bound to AndroidManifest launcher aliases."
            elif "<selector" in p_text:
                special_reason = "Stateful <selector> drawable: switches graphics by view state."
            elif "<animation-list" in p_text:
                special_reason = "Frame-by-frame <animation-list> drawable."
            else:
                special_reason = "Composite XML drawable."
        elif rtype == "canvas":
            special_reason = "Programmatic Canvas rendering with live runtime animation/state."
        elif rtype == "lottie":
            special_reason = "Lottie JSON vector animation (res/raw/*.json)."
        elif primary["drawable_or_mipmap"] == "mipmap":
            special_reason = "Launcher mipmap icon referenced by AndroidManifest / AppIcon."

        orig_svg = None
        orig_raster_path = None
        if rtype == "vector" and primary["exact_file_path"]:
            orig_svg = vector_xml_to_svg(REPO_ROOT / primary["exact_file_path"])
        elif rtype in ("png", "webp", "jpg", "jpeg") and primary["exact_file_path"]:
            orig_raster_path = primary["exact_file_path"].replace("\\", "/")
        elif rtype == "xml" and primary["exact_file_path"]:
            orig_svg, orig_raster_path = resolve_composite_preview(REPO_ROOT / primary["exact_file_path"], name_to_path)

        ckey = canonical_key_for(primary["resource_name"])
        cat = categorize(primary["resource_name"], rtype, primary["module"], is_special, len(all_usages))
        token = size_token_for(primary["dimensions_if_known"], cat, is_special, all_usages)

        recommended = None
        alternatives = []
        if not is_special and ckey in PHOSPHOR_MAP:
            p_name, conf, alt_names = PHOSPHOR_MAP[ckey]
            weights = phosphor_weights_for(p_name)
            if weights:
                default_w = next((w for w in weights if w["weight"] == "regular"), weights[0])
                recommended = {
                    "library": "Phosphor Icons",
                    "license": "MIT",
                    "name": p_name,
                    "weight": default_w["weight"],
                    "path": default_w["path"],
                    "confidence": conf,
                    "variations": weights,
                }
            for an in alt_names:
                aw = phosphor_weights_for(an)
                if aw:
                    adw = next((w for w in aw if w["weight"] == "regular"), aw[0])
                    alternatives.append({
                        "library": "Phosphor Icons",
                        "license": "MIT",
                        "name": an,
                        "weight": adw["weight"],
                        "path": adw["path"],
                        "variations": aw,
                    })

        return {
            "id": f"design_{len(cards) + 1:03d}",
            "canonicalKey": ckey,
            "primaryResource": primary["resource_name"],
            "originalResources": names,
            "duplicateGroup": primary["duplicate_group_if_any"] or None,
            "moduleOwnership": module_scope,
            "sourceModule": primary["module"],
            "category": cat,
            "assetType": rtype.upper(),
            "drawableOrMipmap": primary["drawable_or_mipmap"] or None,
            "originalPath": primary["exact_file_path"].replace("\\", "/"),
            "dimensions": primary["dimensions_if_known"] or None,
            "sizeToken": token,
            "unusedStatus": "UNUSED" if all(e["unused_status"] == "UNUSED" for e in entries) else "USED",
            "visualStatus": primary["visual_verification_status"],
            "isSpecial": is_special,
            "specialReason": special_reason,
            "usageCount": len(all_usages),
            "usages": [
                {
                    "resource": u["icon_resource_name"],
                    "type": u["usage_type"],
                    "file": u["source_file_path"].replace("\\", "/"),
                    "component": u["class_or_layout_name"],
                    "context": u["usage_context_if_identifiable"],
                    "scope": u["shared_or_app_specific"],
                    "notes": u["notes"],
                }
                for u in all_usages
            ],
            "originalSvg": orig_svg,
            "originalRasterPath": orig_raster_path,
            "recommended": recommended,
            "alternatives": alternatives,
            "notes": primary["notes"] or None,
        }

    for row in manifest_rows:
        dg = row["duplicate_group_if_any"]
        if dg:
            dup_buckets.setdefault(dg, []).append(row)
        else:
            cards.append(build_card([row]))

    for dg in sorted(dup_buckets.keys()):
        cards.append(build_card(dup_buckets[dg]))

    # Sort cards: active mobile first, then unused/common
    cards.sort(key=lambda c: (0 if c["unusedStatus"] == "USED" else 1, -c["usageCount"], c["primaryResource"]))

    # Build full Phosphor catalog (1,512 regular icons) for search in Alternative Icons
    phosphor_catalog = []
    reg_dir = PHOSPHOR_DIR / "regular"
    if reg_dir.is_dir():
        for svg_file in sorted(reg_dir.glob("*.svg")):
            pname = svg_file.stem
            phosphor_catalog.append({
                "name": pname,
                "path": f"libraries/phosphor/regular/{svg_file.name}",
                "variations": phosphor_weights_for(pname),
            })

    inventory = {
        "meta": {
            "totalInventoriedEntries": len(manifest_rows),
            "totalUniqueDesigns": len(cards),
            "totalUsageInstances": len(usage_rows),
            "duplicateGroupsConsolidated": len(dup_buckets),
            "unusedCount": sum(1 for r in manifest_rows if r["unused_status"] == "UNUSED"),
            "specialCount": sum(1 for c in cards if c["isSpecial"]),
            "unverifiedRasterCount": sum(1 for r in manifest_rows if r["visual_verification_status"] == "UNVERIFIED_RASTER"),
        },
        "designs": cards,
    }

    (DATA_DIR / "studio-inventory.json").write_text(json.dumps(inventory, separators=(",", ":")), encoding="utf-8")
    (DATA_DIR / "phosphor-catalog.json").write_text(json.dumps(phosphor_catalog, separators=(",", ":")), encoding="utf-8")
    print(json.dumps(inventory["meta"], indent=2))
    print(f"Phosphor catalog: {len(phosphor_catalog)} icons")


if __name__ == "__main__":
    main()
