#!/usr/bin/env python3
"""Write <package>/THIRD-PARTY.txt for Sumika for Windows (stdlib only, offline)."""
from __future__ import annotations

import hashlib, json, os, pathlib, re, shutil, subprocess, sys, zipfile
import xml.etree.ElementTree as ET

ALLOWED_LICENSES = {"MIT", "Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "BSD-3-Clause-Clear", "ISC", "Zlib", "Unicode-3.0", "BSL-1.0", "CC0-1.0", "0BSD", "Unlicense", "CDLA-Permissive-2.0", "MPL-2.0", "LicenseRef-Slint-Royalty-free-2.0"}
CHOICE_ORDER = ("MIT", "Apache-2.0", "BSD-2-Clause", "BSD-3-Clause", "BSD-3-Clause-Clear", "Zlib", "ISC", "0BSD", "Unlicense", "BSL-1.0", "Unicode-3.0", "CC0-1.0", "CDLA-Permissive-2.0", "MPL-2.0")
TARGET = "x86_64-pc-windows-gnu"
SKIP_JARS = {"app.jar", "shim.jar"}
LIC_DIR = pathlib.Path(__file__).resolve().parent / "licences"
LIC_FILE_RE = re.compile(r"^(licen[cs]e|copying|notice|unlicense)([._\-].*)?$", re.I)
NOTICE_RE = re.compile(r"^notice", re.I)  # a NOTICE alone does not hold the terms

# Fallback metadata for JARs that do not declare it: artifact stem -> (name, licence, url).
_D2J, _KTX, _OK = "https://github.com/ThexXTURBOXx/dex2jar", "https://github.com/Kotlin/kotlinx.serialization", "https://lysine.dev/okhttp/"
JAVA_LIBS: dict[str, tuple[str, str, str]] = {
    "annotations": ("org.jetbrains:annotations", "Apache-2.0", "https://github.com/JetBrains/java-annotations"),
    "apksig": ("com.android.tools.build:apksig", "Apache-2.0", "http://tools.android.com/"),
    **{f"asm-{x}": (f"org.ow2.asm:asm-{x}", "BSD-3-Clause", "https://asm.ow2.io/") for x in ("analysis", "commons", "tree", "util")},
    **{x: (f"de.femtopedia.dex2jar:{x}", "Apache-2.0", _D2J) for x in ("d2j-base-cmd", "d2j-external", "dex-ir", "dex-reader", "dex-reader-api", "dex-translator")},
    "dec": ("org.brotli:dec", "MIT", "http://brotli.org/"),
    **{f"injekt-{x}": (f"uy.kohesive.injekt:injekt-{x}", "MIT", "https://github.com/kohesive/injekt") for x in ("api", "core")},
    "kotlin-stdlib": ("org.jetbrains.kotlin:kotlin-stdlib", "Apache-2.0", "https://kotlinlang.org/"),
    "kotlinx-coroutines-core-jvm": ("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm", "Apache-2.0", "https://github.com/Kotlin/kotlinx.coroutines"),
    **{f"kotlinx-serialization-{x}": (f"org.jetbrains.kotlinx:kotlinx-serialization-{x}", "Apache-2.0", _KTX) for x in ("core-jvm", "json-jvm", "json-okio-jvm", "protobuf-jvm")},
    "nanohttpd": ("org.nanohttpd:nanohttpd", "BSD-3-Clause", "https://github.com/NanoHttpd/nanohttpd"),
    **{f"okhttp-{x}": (f"com.squareup.okhttp3:okhttp-{x}", "Apache-2.0", _OK) for x in ("brotli", "jvm", "zstd")},
    "okio-jvm": ("com.squareup.okio:okio-jvm", "Apache-2.0", "https://github.com/lysine-dev/okio/"),
    "rxjava": ("io.reactivex:rxjava", "Apache-2.0", "https://github.com/ReactiveX/RxJava"),
    **{f"zstd-kmp-{x}": (f"com.squareup.zstd:zstd-kmp-{x}", "Apache-2.0", "https://github.com/square/okio-zstd/") for x in ("jvm", "okio-jvm")},
}


class NoticeError(Exception):
    pass


def norm(text: str) -> str:
    return "\n".join(l.rstrip() for l in text.replace("\r\n", "\n").replace("\r", "\n").split("\n")).strip("\n")


def run_cmd(cmd: list[str], cwd: pathlib.Path) -> str:
    p = subprocess.run(cmd, cwd=str(cwd), capture_output=True, text=True, encoding="utf-8", errors="replace")
    if p.returncode != 0:
        raise NoticeError(f"Command failed: {' '.join(cmd)} in {cwd}\n{p.stderr.strip()}")
    return p.stdout


def load_std_text(spdx_id: str, component: str) -> str:
    path = LIC_DIR / f"{spdx_id}.txt"
    if not path.is_file():
        raise NoticeError(f"{component}: missing standard licence text {path}")
    return norm(path.read_text(encoding="utf-8"))


def rank(ids: list[str]) -> int:
    return max(CHOICE_ORDER.index(i) if i in CHOICE_ORDER else (2 if i.startswith("BSD-") else len(CHOICE_ORDER)) for i in ids)


def resolve_spdx(expr: str, component: str) -> list[str]:
    """Parse SPDX OR/AND expressions (including legacy '/') and choose allowed licences."""
    expr = expr.strip()
    if not expr:
        raise NoticeError(f"{component}: no licence declared")
    tokens, pos = re.findall(r"\(|\)|/|[^\s()/]+", expr), 0

    def adv() -> str:
        nonlocal pos; t = tokens[pos]; pos += 1; return t

    def parse_or() -> list[list[str]]:
        alts = parse_and()
        while pos < len(tokens) and tokens[pos] in ("OR", "/"):
            adv(); alts += parse_and()
        return alts

    def parse_and() -> list[list[str]]:
        acc = parse_atom()
        while pos < len(tokens) and tokens[pos] == "AND":
            adv(); rhs = parse_atom(); acc = [a + b for a in acc for b in rhs]
        return acc

    def parse_atom() -> list[list[str]]:
        if pos >= len(tokens): raise NoticeError(f"{component}: invalid SPDX expression {expr!r}")
        tok = adv()
        if tok != "(": return [[tok]]
        res = parse_or()
        if pos >= len(tokens) or tokens[pos] != ")": raise NoticeError(f"{component}: unmatched '(' in {expr!r}")
        adv(); return res

    options = parse_or()
    if pos != len(tokens): raise NoticeError(f"{component}: unexpected token in SPDX expression {expr!r}")
    allowed = [opt for opt in options if all(i in ALLOWED_LICENSES for i in opt)]
    if not allowed: raise NoticeError(f"{component}: licence not in allow list: {expr!r}")
    return list(dict.fromkeys(min(allowed, key=rank)))


def collect_rust(desktop: pathlib.Path) -> list[dict]:
    cargo = shutil.which("cargo")
    if not cargo: raise NoticeError("cargo not found on PATH")
    crates: dict[tuple[str, str], dict] = {}
    slint_dir: pathlib.Path | None = None
    for sub in ("app", "native"):
        cwd = desktop / sub
        tree = run_cmd([cargo, "tree", "--target", TARGET, "-e", "normal", "--locked", "--prefix", "none"], cwd)
        meta = json.loads(run_cmd([cargo, "metadata", "--format-version", "1", "--locked", "--filter-platform", TARGET], cwd))
        pkgs = {(p["name"], p["version"]): p for p in meta["packages"]}
        root_name = next(p["name"] for p in meta["packages"] if p["id"] == meta["resolve"]["root"])
        for line in tree.splitlines():
            m = re.match(r"^([A-Za-z0-9_\-]+)\s+v([0-9][^\s]*)", line.strip())
            if not m or m.group(1) == root_name: continue
            nv = (m.group(1), m.group(2))
            if nv not in pkgs: raise NoticeError(f"Rust crate {nv[0]} {nv[1]} missing from cargo metadata")
            if nv[0] == "slint": slint_dir = pathlib.Path(pkgs[nv]["manifest_path"]).parent
            crates.setdefault(nv, pkgs[nv])

    items: list[dict] = []
    for (name, ver), p in sorted(crates.items(), key=lambda kv: (kv[0][0].lower(), kv[0][1])):
        label, expr = f"{name} {ver}", (p.get("license") or "").strip()
        if name == "slint" or name.startswith(("slint-", "i-slint-")):
            chosen = ["LicenseRef-Slint-Royalty-free-2.0"]
            if chosen[0] not in ALLOWED_LICENSES: raise NoticeError(f"{label}: licence not in allow list: {chosen[0]}")
            sl = slint_dir / "LICENSES" / "LicenseRef-Slint-Royalty-free-2.0.md" if slint_dir else None
            if not sl or not sl.is_file(): raise NoticeError(f"{label}: missing Slint licence text in slint/LICENSES")
            texts = [norm(sl.read_text(encoding="utf-8"))]
        else:
            chosen = resolve_spdx(expr, label)
            cdir = pathlib.Path(p["manifest_path"]).parent
            # One folder down as well: C code that a crate carries has its own licence.
            files = sorted((f for f in [*cdir.iterdir(), *cdir.glob("*/*")] if f.is_file() and LIC_FILE_RE.match(f.name)), key=lambda f: (len(f.parts), str(f).lower()))
            if (lf := p.get("license_file")) and (cdir / lf).is_file() and (cdir / lf) not in files: files.append(cdir / lf)
            texts = [t for f in files if (t := norm(f.read_text(encoding="utf-8", errors="replace")))]
            if not any(f.parent == cdir and not NOTICE_RE.match(f.name) for f in files):
                authors = ", ".join(p.get("authors") or [])
                head = f"Copyright (c) the authors of {name}" + (f"\nAuthors: {authors}" if authors else "")
                texts = [f"{head}\n\n{load_std_text(lid, label)}" for lid in chosen] + texts
        chosen_s = " AND ".join(chosen)
        lic_str = chosen_s + (f" (chosen from: {expr})" if expr and expr != chosen_s else "")
        items.append({"name": name, "version": ver, "kind": "Rust", "license": lic_str, "url": (p.get("repository") or "").strip(), "texts": texts})
    return items


def parse_manifest(text: str) -> dict[str, str]:
    out, key = {}, None
    for line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        if not line.strip(): key = None
        elif line.startswith(" ") and key: out[key] += line[1:]
        elif ":" in line:
            k, v = line.split(":", 1); key, out[k.strip()] = k.strip(), v.strip()
    return out


def parse_pom(text: str) -> tuple[str, str, str, str, str]:
    root, tag = ET.fromstring(text), lambda el: el.tag.split("}", 1)[-1]
    d, lic = {"groupId": "", "artifactId": "", "version": "", "url": ""}, ""
    for c in root:
        t = tag(c)
        if t in d and c.text: d[t] = c.text.strip()
        elif t == "licenses":
            for l in c:
                if tag(l) == "license":
                    vals = {tag(x): (x.text or "").strip() for x in l}
                    lic = vals.get("name") or vals.get("url") or lic; break
    return d["groupId"], d["artifactId"], d["version"], d["url"], lic


def norm_java_lic(raw: str) -> str:
    low = raw.lower()
    if "apache" in low and "2" in low: return "Apache-2.0"
    if "bsd" in low and "3" in low: return "BSD-3-Clause"
    if "bsd" in low and "2" in low: return "BSD-2-Clause"
    return "MIT" if "mit" in low else raw.strip()


def collect_jars(pkg: pathlib.Path) -> list[dict]:
    host = pkg / "host"
    if not host.is_dir(): raise NoticeError(f"Missing folder: {host}")
    items: list[dict] = []
    for jp in sorted(host.glob("*.jar"), key=lambda p: p.name.lower()):
        if jp.name in SKIP_JARS: continue
        m = re.match(r"^(.+)-(\d+(?:\.\d+)*.*)$", jp.stem)
        stem, fver = (m.group(1), m.group(2)) if m else (jp.stem, "")
        tbl_name, tbl_lic, tbl_url = JAVA_LIBS.get(stem, ("", "", ""))
        g = a = ver = url = mf_lic = pom_lic = ""; texts: list[str] = []
        with zipfile.ZipFile(jp) as zf:
            names = zf.namelist()
            for n in sorted(names):
                if not n.endswith("/") and LIC_FILE_RE.match(pathlib.PurePosixPath(n).name):
                    if txt := norm(zf.read(n).decode("utf-8", errors="replace")): texts.append(txt)
            if "META-INF/MANIFEST.MF" in names:
                mf = parse_manifest(zf.read("META-INF/MANIFEST.MF").decode("utf-8", errors="replace"))
                ver = mf.get("Implementation-Version") or mf.get("Bundle-Version") or ver
                if bl := mf.get("Bundle-License", ""): mf_lic = norm_java_lic(bl.split(";", 1)[0])
            for n in names:
                if n.startswith("META-INF/maven/") and n.endswith("/pom.xml"):
                    pg, pa, pv, pu, pl = parse_pom(zf.read(n).decode("utf-8", errors="replace"))
                    g, a, ver, url = g or pg, a or pa, ver or pv, url or pu
                    if pl: pom_lic = pom_lic or norm_java_lic(pl)
        name, ver, lic = (f"{g}:{a}" if g and a else (tbl_name or stem)), (ver or fver), (pom_lic or mf_lic or tbl_lic)
        if not ver: raise NoticeError(f"Java JAR {jp.name}: version not found")
        if not lic: raise NoticeError(f"Java JAR {jp.name}: licence not found")
        if lic not in ALLOWED_LICENSES: raise NoticeError(f"Java JAR {jp.name} ({name}): licence not in allow list: {lic!r}")
        if not any(LIC_FILE_RE.match(f) and not NOTICE_RE.match(f) for n in names for f in [n.rsplit("/", 1)[-1]]):
            texts = [load_std_text(lic, f"Java JAR {jp.name}")] + texts
        items.append({"name": name, "version": ver, "kind": "Java JAR", "license": lic, "url": url or tbl_url, "texts": texts})
    return items


def collect_runtime(pkg: pathlib.Path) -> dict:
    rt, rel_file = pkg / "runtime", pkg / "runtime" / "release"
    if not rel_file.is_file(): raise NoticeError(f"OpenJDK runtime: missing {rel_file}")
    info = {k.strip(): v.strip().strip('"') for l in rel_file.read_text(encoding="utf-8").splitlines() if "=" in l for k, v in [l.split("=", 1)]}
    ver = info.get("JAVA_VERSION", "")
    if not ver: raise NoticeError("OpenJDK runtime: JAVA_VERSION missing from runtime/release")
    for req in ("LICENSE", "ADDITIONAL_LICENSE_INFO", "ASSEMBLY_EXCEPTION"):
        if not (rt / "legal" / "java.base" / req).is_file(): raise NoticeError(f"OpenJDK runtime: missing runtime/legal/java.base/{req}")
    impl, impl_ver, src_url = info.get("IMPLEMENTOR", ""), info.get("IMPLEMENTOR_VERSION", ""), info.get("SOURCE_REPO", "")
    if not impl and (rt / "bin" / "java.exe").is_file():
        p = subprocess.run([str(rt / "bin" / "java.exe"), "-version"], capture_output=True, text=True, encoding="utf-8", errors="replace")
        if m := re.search(r"Temurin-(\S+)", p.stderr + p.stdout):
            impl, impl_ver = "Eclipse Adoptium", f"Temurin-{m.group(1)}"
            src_url = f"https://github.com/adoptium/jdk{ver.split('.', 1)[0]}u/tree/jdk-{m.group(1)}"
    note = (f"OpenJDK Runtime ({impl or 'unknown implementor'} {impl_ver or ver}).\n"
            "Licence: GPL-2.0-only WITH Classpath-exception-2.0.\n"
            "Notices are shipped in runtime/legal/ of this package\n"
            "(including runtime/legal/java.base/LICENSE, ADDITIONAL_LICENSE_INFO, and ASSEMBLY_EXCEPTION).\n"
            f"Source code: {src_url or 'not specified in runtime/release'}.")
    return {"name": f"OpenJDK Runtime ({impl or 'Java'})", "version": impl_ver or ver, "kind": "Runtime", "license": "GPL-2.0-only WITH Classpath-exception-2.0", "url": src_url or "https://openjdk.org/", "texts": [note]}


def pe_version(path: pathlib.Path) -> str:
    if os.name == "nt":
        p = subprocess.run(["powershell", "-NoProfile", "-Command", f"(Get-Item '{path}').VersionInfo.FileVersion"], capture_output=True, text=True)
        if p.returncode == 0 and p.stdout.strip(): return p.stdout.strip()
    return "unknown"


def collect_extras(pkg: pathlib.Path) -> list[dict]:
    # Linked into the programs by the compiler, so in no list of libraries.
    rust = "Copyright (c) The Rust Project contributors\n\n" + load_std_text("MIT", "Rust standard library")
    items: list[dict] = [
        {"name": "Rust standard library", "version": "as built", "kind": "Compiler", "license": "MIT (chosen from: MIT OR Apache-2.0)", "url": "https://github.com/rust-lang/rust", "texts": [rust]},
        {"name": "MinGW-w64 runtime", "version": "as built", "kind": "Compiler", "license": "ZPL-2.1 and others, see text", "url": "https://www.mingw-w64.org/", "texts": [load_std_text("mingw-w64-runtime", "MinGW-w64 runtime")]},
    ]
    wv = pkg / "WebView2Loader.dll"
    if not wv.is_file(): raise NoticeError(f"Missing {wv}")
    if "BSD-3-Clause" not in ALLOWED_LICENSES: raise NoticeError("WebView2Loader.dll: licence BSD-3-Clause not in allow list")
    items.append({"name": "WebView2Loader.dll (Microsoft Edge WebView2 SDK)", "version": pe_version(wv), "kind": "Native DLL", "license": "BSD-3-Clause (Microsoft WebView2)", "url": "https://www.nuget.org/packages/Microsoft.Web.WebView2/1.0.3800.47/License", "texts": [load_std_text("LicenseRef-Microsoft-WebView2", "WebView2Loader.dll")]})
    sh_lic = pkg / "video" / "shaders" / "LICENSE.txt"
    if not sh_lic.is_file(): raise NoticeError(f"Anime4K shaders: missing {sh_lic}")
    if "MIT" not in ALLOWED_LICENSES: raise NoticeError("Anime4K shaders: licence MIT not in allow list")
    items.append({"name": "Anime4K shaders", "version": "bundled", "kind": "Shaders", "license": "MIT", "url": "https://github.com/bloc97/Anime4K", "texts": [norm(sh_lic.read_text(encoding="utf-8"))]})
    dll = pkg / "video" / "libmpv-2.dll"
    if dll.is_file():
        for req, desc in ((pkg / "video" / "LICENSE.mpv.txt", "video/LICENSE.mpv.txt"), (LIC_DIR / "video.txt", "licences/video.txt")):
            if not req.is_file(): raise NoticeError(f"libmpv-2.dll: missing {desc}")
        m = re.search(rb"mpv (v\d+\.\d+\.\d+[^\x00\s]{0,30})", dll.read_bytes())
        items.append({"name": "mpv (video/libmpv-2.dll)", "version": m.group(1).decode("ascii", "ignore") if m else "unknown", "kind": "Video engine", "license": "LGPL-2.1-or-later (dynamically loaded; see video.txt)", "url": "https://github.com/mpv-player/mpv/commit/af4a2cd749", "texts": [norm((LIC_DIR / "video.txt").read_text(encoding="utf-8"))]})
    return items


def write_output(items: list[dict], out_path: pathlib.Path) -> None:
    groups: dict[str, tuple[str, list[str]]] = {}
    for it in items:
        label = f"{it['name']} {it['version']}"
        for t in it["texts"]:
            h = hashlib.sha256(t.encode("utf-8")).hexdigest()
            groups.setdefault(h, (t, []))
            if label not in groups[h][1]: groups[h][1].append(label)
    ordered = sorted(groups.items(), key=lambda kv: (-len(kv[1][1]), sorted(kv[1][1])[0].lower()))
    idx = {h: f"L{i}" for i, (h, _) in enumerate(ordered, 1)}
    lines = ["THIRD-PARTY SOFTWARE NOTICES", "Sumika for Windows", "=" * 72, "", "COMPONENTS", "-" * 72, ""]
    for it in items:
        refs = ", ".join(sorted({idx[hashlib.sha256(t.encode("utf-8")).hexdigest()] for t in it["texts"]}, key=lambda s: int(s[1:])))
        lines += [f"- {it['name']} ({it['version']}) [{it['kind']}]", f"  Licence: {it['license']}"]
        if it["url"]: lines.append(f"  Address: {it['url']}")
        lines.append(f"  Text: {refs}")
    lines += ["", "LICENCE TEXTS", "=" * 72, ""]
    for i, (_, (text, comps)) in enumerate(ordered, 1):
        lines += ["-" * 72, f"[L{i}] Applies to: " + ", ".join(sorted(comps, key=str.lower)), "-" * 72, "", text, "", ""]
    out_path.write_text("\n".join(lines), encoding="utf-8", newline="\n")


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print(f"Usage: python {argv[0]} <desktop_dir> <package_dir>", file=sys.stderr); return 1
    desktop, pkg = pathlib.Path(argv[1]), pathlib.Path(argv[2])
    try:
        items = collect_rust(desktop) + collect_jars(pkg) + [collect_runtime(pkg)] + collect_extras(pkg)
        write_output(items, pkg / "THIRD-PARTY.txt")
    except NoticeError as exc:
        print(f"ERROR: {exc}", file=sys.stderr); return 1
    print(f"Wrote {pkg / 'THIRD-PARTY.txt'} ({len(items)} components)"); return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
