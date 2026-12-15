#!/usr/bin/env python3
"""打包并签名 BD2 ToolsBox Python 引擎热补丁（ECDSA P-256 / SHA256withECDSA）。

产物命名：BD2-ToolsBox-pypatch-vc<targetVersionCode>-r<revision>.zip
分发方式：推送至仓库独立的 `hotfix` 静态分支（`index.json` + `patches/*.zip`），
完全无需发布 GitHub Release，GitHub Releases 页面仅展示 `.apk` 安装包。

示例：
  # 1) 打包签名并自动更新 hotfix 分支工作目录的 index.json 与 patches/
  python3 tools/pack_py_hotfix.py --version-code 46 --revision 1 \
      --update-index local/hotfix-branch --note "修复特殊图集解析" repacker/repacker.py

  # 2) 自动对比某个 Git Tag 以来 app/src/main/python/ 下所有改动过的 .py 文件
  python3 tools/pack_py_hotfix.py --version-code 46 --revision 1 --since-tag v0.5.0-beta.4
"""
from __future__ import annotations

import argparse
import base64
import datetime as dt
import hashlib
import json
import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
PYTHON_SRC_ROOT = REPO_ROOT / "app" / "src" / "main" / "python"
DEFAULT_PRIV_KEY = REPO_ROOT / "local" / "signing" / "py_hotfix_ecdsa_p256.pem"
DEFAULT_PUB_KEY = REPO_ROOT / "local" / "signing" / "py_hotfix_ecdsa_p256.pub.pem"


def sha256_hex(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def collect_changed_py_files(since_tag: str) -> list[str]:
    cmd = [
        "git", "-C", str(REPO_ROOT),
        "diff", "--name-only", "--diff-filter=ACMR",
        since_tag, "--", "app/src/main/python",
    ]
    out = subprocess.check_output(cmd, text=True)
    prefix = "app/src/main/python/"
    rels = []
    for line in out.splitlines():
        p = line.strip().replace("\\", "/")
        if p.startswith(prefix) and p.endswith(".py"):
            rel = p[len(prefix):]
            if not rel.startswith("vendor/"):
                rels.append(rel)
    return sorted(set(rels))


def sign_and_verify_openssl(payload: bytes, priv_key: Path, pub_key: Path | None) -> str:
    if not priv_key.is_file():
        raise FileNotFoundError(f"Signing private key not found: {priv_key}")
    with tempfile.TemporaryDirectory() as tmp:
        payload_p = Path(tmp) / "manifest.json"
        sig_p = Path(tmp) / "manifest.sig.der"
        payload_p.write_bytes(payload)
        subprocess.check_call([
            "openssl", "dgst", "-sha256",
            "-sign", str(priv_key),
            "-out", str(sig_p),
            str(payload_p),
        ])
        if pub_key and pub_key.is_file():
            subprocess.check_call(
                [
                    "openssl", "dgst", "-sha256",
                    "-verify", str(pub_key),
                    "-signature", str(sig_p),
                    str(payload_p),
                ],
                stdout=subprocess.DEVNULL,
            )
        return base64.b64encode(sig_p.read_bytes()).decode("ascii")


def build_hotfix_zip(
    version_code: int,
    revision: int,
    rel_files: list[str],
    out_dir: Path,
    priv_key: Path = DEFAULT_PRIV_KEY,
    pub_key: Path | None = DEFAULT_PUB_KEY,
    source_root: Path = PYTHON_SRC_ROOT,
    note: str = "",
) -> Path:
    if version_code <= 0:
        raise ValueError("version_code must be > 0")
    if revision <= 0:
        raise ValueError("revision must be > 0")
    if not rel_files:
        raise ValueError("No Python files specified for hotfix")

    file_blobs: dict[str, bytes] = {}
    file_hashes: dict[str, str] = {}
    for raw_rel in sorted(set(rel_files)):
        rel = raw_rel.strip().replace("\\", "/").lstrip("/")
        if not rel.endswith(".py") or ".." in rel.split("/") or rel.startswith("vendor/"):
            raise ValueError(f"Disallowed hotfix relative path: {raw_rel}")
        src = source_root / rel
        if not src.is_file():
            raise FileNotFoundError(f"Python source file missing: {src}")
        data = src.read_bytes()
        # 语法预检：拒绝把存在语法错误的脚本打进热补丁
        compile(data, rel, "exec")
        file_blobs[rel] = data
        file_hashes[rel] = sha256_hex(data)

    manifest = {
        "schemaVersion": 1,
        "targetVersionCode": version_code,
        "revision": revision,
        "createdAt": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "note": note,
        "files": file_hashes,
    }
    manifest_bytes = (json.dumps(manifest, indent=2, ensure_ascii=False, sort_keys=True) + "\n").encode("utf-8")
    sig_b64 = sign_and_verify_openssl(manifest_bytes, priv_key, pub_key)

    out_dir.mkdir(parents=True, exist_ok=True)
    out_path = out_dir / f"BD2-ToolsBox-pypatch-vc{version_code}-r{revision}.zip"
    with zipfile.ZipFile(out_path, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("manifest.json", manifest_bytes)
        zf.writestr("manifest.sig", sig_b64 + "\n")
        for rel, blob in file_blobs.items():
            zf.writestr(f"files/{rel}", blob)
    return out_path


def update_hotfix_branch_index(hotfix_dir: Path, zip_path: Path, version_code: int, revision: int, note: str) -> Path:
    patches_dir = hotfix_dir / "patches"
    patches_dir.mkdir(parents=True, exist_ok=True)
    dest_zip = patches_dir / zip_path.name
    zip_bytes = zip_path.read_bytes()
    if dest_zip.resolve() != zip_path.resolve():
        dest_zip.write_bytes(zip_bytes)

    index_path = hotfix_dir / "index.json"
    existing_patches: list[dict] = []
    if index_path.is_file():
        try:
            loaded = json.loads(index_path.read_text(encoding="utf-8"))
            if isinstance(loaded, dict) and isinstance(loaded.get("patches"), list):
                existing_patches = [p for p in loaded["patches"] if isinstance(p, dict)]
        except Exception:
            existing_patches = []

    kept = [
        p for p in existing_patches
        if not (p.get("targetVersionCode") == version_code and p.get("revision") == revision)
    ]
    kept.append({
        "targetVersionCode": version_code,
        "revision": revision,
        "name": zip_path.name,
        "url": f"patches/{zip_path.name}",
        "size": len(zip_bytes),
        "sha256": sha256_hex(zip_bytes),
        "note": note,
        "updatedAt": dt.datetime.now(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    })
    kept.sort(key=lambda x: (int(x.get("targetVersionCode", 0)), int(x.get("revision", 0))))
    doc = {
        "schemaVersion": 1,
        "patches": kept,
    }
    tmp_index = hotfix_dir / "index.json.tmp"
    tmp_index.write_text(json.dumps(doc, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    os.replace(tmp_index, index_path)
    return index_path


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Build & sign a BD2 ToolsBox Python hotfix archive")
    parser.add_argument("--version-code", type=int, required=True, help="Target APK versionCode (e.g. 46)")
    parser.add_argument("--revision", type=int, required=True, help="Monotonic patch revision >= 1")
    parser.add_argument("--since-tag", default=None, help="Auto-collect modified .py files since git tag")
    parser.add_argument("--out-dir", default=str(REPO_ROOT / "local" / "hotfix-out"), help="Output directory")
    parser.add_argument("--update-index", default=None, help="Optional hotfix branch directory to update index.json & patches/")
    parser.add_argument("--priv-key", default=str(DEFAULT_PRIV_KEY), help="ECDSA P-256 private key PEM")
    parser.add_argument("--pub-key", default=str(DEFAULT_PUB_KEY), help="ECDSA P-256 public key PEM")
    parser.add_argument("--note", default="", help="Short patch summary note")
    parser.add_argument("files", nargs="*", help="Relative paths under app/src/main/python/")
    args = parser.parse_args(argv)

    rels = list(args.files)
    if args.since_tag:
        rels.extend(collect_changed_py_files(args.since_tag))
    rels = sorted(set(rels))
    if not rels:
        sys.stderr.write("ERROR: No modified .py files found to package.\n")
        return 1

    out_zip = build_hotfix_zip(
        version_code=args.version_code,
        revision=args.revision,
        rel_files=rels,
        out_dir=Path(args.out_dir),
        priv_key=Path(args.priv_key),
        pub_key=Path(args.pub_key) if args.pub_key else None,
        note=args.note,
    )
    print(f"Built & verified signed hotfix: {out_zip} ({os.path.getsize(out_zip)} bytes)")
    print(f"Included files ({len(rels)}): {', '.join(rels)}")
    if args.update_index:
        idx = update_hotfix_branch_index(
            hotfix_dir=Path(args.update_index),
            zip_path=out_zip,
            version_code=args.version_code,
            revision=args.revision,
            note=args.note,
        )
        print(f"Updated hotfix branch index: {idx}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
