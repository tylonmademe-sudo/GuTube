#!/usr/bin/env python3
"""
Local zero-dependency HTTP server for the GuTube Interactive Icon Selection Studio.
Serves Studio UI, read-only Android assets, custom uploads, and persistent JSON saves.
"""

import hashlib
import json
import mimetypes
import os
import re
import sys
import urllib.parse
import xml.etree.ElementTree as ET
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

STUDIO_DIR = Path(__file__).resolve().parent
REPO_ROOT = STUDIO_DIR.parents[1]
CUSTOM_ASSETS_DIR = STUDIO_DIR / "custom-assets"
SELECTIONS_FILE = STUDIO_DIR / "icon-selection-data.json"

ALLOWED_ANDROID_PREFIXES = ("mobile/", "common/")
UNSAFE_SVG_TAGS = {"script", "foreignobject", "iframe", "object", "embed", "applet"}


def validate_and_sanitize_svg(raw_bytes: bytes):
    try:
        text = raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        return False, "SVG must be valid UTF-8 text.", None

    if re.search(r"<\s*script\b|javascript\s*:|data\s*:\s*text/html", text, re.I):
        return False, "Rejected: SVG contains script or javascript: payload.", None

    try:
        root = ET.fromstring(text)
    except ET.ParseError as exc:
        return False, f"Invalid SVG XML: {exc}", None

    if root.tag.split("}")[-1].lower() != "svg":
        return False, "Root XML element must be <svg>.", None

    for elem in root.iter():
        local_tag = elem.tag.split("}")[-1].lower()
        if local_tag in UNSAFE_SVG_TAGS:
            return False, f"Rejected unsafe SVG element <{local_tag}>.", None
        for attr_name, attr_val in list(elem.attrib.items()):
            attr_local = attr_name.split("}")[-1].lower()
            if attr_local.startswith("on"):
                return False, f"Rejected event handler attribute '{attr_local}'.", None
            if attr_local in ("href", "xlink:href") and re.match(r"^\s*(https?:|//|javascript:|data:text/html)", attr_val, re.I):
                return False, f"Rejected external or unsafe reference in '{attr_local}'.", None

    return True, None, text


def validate_raster_magic(raw_bytes: bytes, ext: str):
    if ext == ".png" and raw_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
        return True, "PNG"
    if ext in (".jpg", ".jpeg") and raw_bytes.startswith(b"\xff\xd8\xff"):
        return True, "JPEG"
    if ext == ".webp" and len(raw_bytes) >= 12 and raw_bytes[:4] == b"RIFF" and raw_bytes[8:12] == b"WEBP":
        return True, "WEBP"
    return False, None


class StudioHandler(SimpleHTTPRequestHandler):
    def __init__(self, *args, **kwargs):
        super().__init__(*args, directory=str(STUDIO_DIR), **kwargs)

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")
        super().end_headers()

    def send_json(self, code: int, payload: dict):
        body = json.dumps(payload, indent=2).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/api/selections":
            if SELECTIONS_FILE.is_file():
                try:
                    data = json.loads(SELECTIONS_FILE.read_text(encoding="utf-8"))
                    self.send_json(200, data)
                except Exception as exc:
                    self.send_json(500, {"error": str(exc)})
            else:
                self.send_json(200, {"schemaVersion": 1, "project": "GuTube", "lastSaved": None, "selections": {}})
            return

        if parsed.path == "/api/android-asset":
            qs = urllib.parse.parse_qs(parsed.query)
            rel = (qs.get("path") or [""])[0].replace("\\", "/").lstrip("/")
            if not rel or ".." in rel.split("/") or not rel.startswith(ALLOWED_ANDROID_PREFIXES):
                self.send_json(403, {"error": "Forbidden asset path"})
                return
            target = (REPO_ROOT / rel).resolve()
            if not target.is_file() or not str(target).startswith(str(REPO_ROOT.resolve())):
                self.send_json(404, {"error": "Asset not found"})
                return
            ctype, _ = mimetypes.guess_type(str(target))
            data = target.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", ctype or "application/octet-stream")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return

        super().do_GET()

    def do_POST(self):
        parsed = urllib.parse.urlparse(self.path)
        length = int(self.headers.get("Content-Length", "0") or "0")
        raw = self.rfile.read(length) if length > 0 else b""

        if parsed.path == "/api/selections":
            try:
                payload = json.loads(raw.decode("utf-8"))
                if not isinstance(payload, dict) or "selections" not in payload:
                    self.send_json(400, {"error": "Invalid selection payload"})
                    return
                tmp = SELECTIONS_FILE.with_suffix(".tmp")
                tmp.write_text(json.dumps(payload, indent=2), encoding="utf-8")
                tmp.replace(SELECTIONS_FILE)
                self.send_json(200, {"ok": True, "path": "icon-selection-data.json", "count": len(payload["selections"])})
            except Exception as exc:
                self.send_json(400, {"error": str(exc)})
            return

        if parsed.path == "/api/custom-upload":
            try:
                body = json.loads(raw.decode("utf-8"))
                filename = Path(body.get("filename", "icon.svg")).name
                safe_name = re.sub(r"[^A-Za-z0-9._-]", "_", filename)
                ext = Path(safe_name).suffix.lower()
                is_base64 = bool(body.get("isBase64", False))
                content_str = body.get("content", "")
                if is_base64:
                    import base64
                    file_bytes = base64.b64decode(content_str)
                else:
                    file_bytes = content_str.encode("utf-8")

                if ext == ".svg":
                    ok, err, svg_text = validate_and_sanitize_svg(file_bytes)
                    if not ok:
                        self.send_json(400, {"ok": False, "error": err})
                        return
                    ftype = "SVG"
                elif ext in (".png", ".webp", ".jpg", ".jpeg"):
                    ok, ftype = validate_raster_magic(file_bytes, ext)
                    if not ok:
                        self.send_json(400, {"ok": False, "error": f"Invalid {ext} file header."})
                        return
                else:
                    self.send_json(400, {"ok": False, "error": "Unsupported format. Use SVG, PNG, WebP, or JPG."})
                    return

                digest = hashlib.sha256(file_bytes).hexdigest()
                CUSTOM_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
                stored_name = f"{digest[:12]}_{safe_name}"
                dest = CUSTOM_ASSETS_DIR / stored_name
                if not dest.exists():
                    dest.write_bytes(file_bytes)
                rel_path = f"custom-assets/{stored_name}"
                self.send_json(200, {
                    "ok": True,
                    "filename": filename,
                    "fileType": ftype,
                    "assetType": "SVG" if ftype == "SVG" else "RASTER",
                    "relativePath": rel_path,
                    "hash": digest,
                    "size": len(file_bytes),
                    "svgText": svg_text if ftype == "SVG" else None,
                })
            except Exception as exc:
                self.send_json(400, {"ok": False, "error": str(exc)})
            return

        self.send_json(404, {"error": "Unknown endpoint"})

    def do_DELETE(self):
        parsed = urllib.parse.urlparse(self.path)
        if parsed.path == "/api/custom-upload":
            qs = urllib.parse.parse_qs(parsed.query)
            rel = (qs.get("path") or [""])[0].replace("\\", "/")
            if not rel.startswith("custom-assets/") or ".." in rel:
                self.send_json(403, {"error": "Invalid custom asset path"})
                return
            target = (STUDIO_DIR / rel).resolve()
            if target.is_file() and str(target).startswith(str(CUSTOM_ASSETS_DIR.resolve())):
                target.unlink()
                self.send_json(200, {"ok": True})
            else:
                self.send_json(404, {"error": "Custom asset not found"})
            return
        self.send_json(404, {"error": "Unknown endpoint"})


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 4173
    CUSTOM_ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    server = ThreadingHTTPServer(("127.0.0.1", port), StudioHandler)
    print(f"GuTube Icon Selection Studio running at http://127.0.0.1:{port}/")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
