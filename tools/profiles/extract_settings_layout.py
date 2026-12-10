"""Extracts Bambu Studio's print/filament settings layout (pages, groups, option keys) and Japanese labels.

Reads the BambuStudio fork:
  src/slic3r/GUI/Tab.cpp          TabPrint::build, TabFilament::build (+ the pages it calls)
  src/libslic3r/PrintConfig.cpp   known option keys and every L("...") string
  bbl/i18n/ja/BambuStudio_ja.po   translations

Writes engine/src/main/assets/settings_layout.json:
  {"print": [{"page": "Quality", "groups": [{"name": "Layer height", "keys": [...]}, ...]}, ...],
   "filament": [...],
   "ja": {"English text": "日本語", ...}}
Types, ranges, choices and defaults come from the native option definitions at runtime.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
FORK = ROOT / "native" / "bambustudio"
OUT = ROOT / "engine" / "src" / "main" / "assets" / "settings_layout.json"


def c_unescape(s: str) -> str:
    escapes = {"n": "\n", "t": "\t"}
    return re.sub(r"\\(.)", lambda m: escapes.get(m.group(1), m.group(1)), s)


def function_body(src: str, signature: str) -> str:
    start = src.index(signature)
    i = src.index("{", start)
    depth = 0
    for j in range(i, len(src)):
        if src[j] == "{":
            depth += 1
        elif src[j] == "}":
            depth -= 1
            if depth == 0:
                return src[i + 1 : j]
    raise ValueError(signature)


def strip_code(body: str) -> str:
    body = re.sub(r"#ifdef HAS_PRESSURE_EQUALIZER.*?#endif[^\n]*", "", body, flags=re.S)
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
    lines = []
    for line in body.split("\n"):
        if line.strip().startswith("//"):
            continue
        lines.append(re.sub(r'//[^"]*$', "", line))
    return "\n".join(lines)


TOKEN = re.compile(
    r'add_options_page\(L\("(?P<page>[^"]+)"\)'
    r'|new_optgroup\(L\("(?P<group>[^"]+)"\)'
    r'|(?P<call>build_filament_page|add_filament_overrides_page)\((?:add_options_page\(L\("(?P<callpage>[^"]+)"\))?'
    r'|"(?P<key>[a-z][a-z0-9_]*)(?:#\d+)?"'
)


def layout(tab: str, signature: str, known: set, bodies: dict) -> list:
    pages = []
    seen = set()

    def walk(body: str):
        for m in TOKEN.finditer(body):
            if m.group("page"):
                pages.append({"page": m.group("page"), "groups": []})
            elif m.group("group"):
                if pages:
                    pages[-1]["groups"].append({"name": m.group("group"), "keys": []})
            elif m.group("call"):
                if m.group("callpage"):
                    pages.append({"page": m.group("callpage"), "groups": []})
                walk(bodies[m.group("call")])
            elif m.group("key"):
                key = m.group("key")
                if key in known and key not in seen and pages and pages[-1]["groups"]:
                    seen.add(key)
                    pages[-1]["groups"][-1]["keys"].append(key)

    walk(strip_code(function_body(tab, signature)))
    for p in pages:
        p["groups"] = [g for g in p["groups"] if g["keys"]]
    return [p for p in pages if p["groups"]]


def parse_po(path: Path) -> dict:
    out = {}
    cur = None
    msgid = msgstr = None
    for line in path.read_text(encoding="utf-8").split("\n"):
        line = line.strip()
        if line.startswith("msgid "):
            if msgid and msgstr:
                out[msgid] = msgstr
            msgid, msgstr, cur = line[7:-1], None, "id"
        elif line.startswith("msgstr "):
            msgstr, cur = line[8:-1], "str"
        elif line.startswith('"') and cur:
            if cur == "id":
                msgid += line[1:-1]
            else:
                msgstr += line[1:-1]
        else:
            cur = None
    if msgid and msgstr:
        out[msgid] = msgstr
    return out


def l_strings(src: str) -> set:
    """Contents of L("..." "...") literals, C-escaped as in the .po file."""
    found = set()
    for m in re.finditer(r'\b_?L\(\s*((?:"(?:[^"\\]|\\.)*"\s*)+)\)', src):
        parts = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
        found.add("".join(parts))
    return found


def main():
    tab = (FORK / "src/slic3r/GUI/Tab.cpp").read_text(encoding="utf-8")
    cfg = (FORK / "src/libslic3r/PrintConfig.cpp").read_text(encoding="utf-8")
    known = set(re.findall(r'this->add(?:_nullable)?\("(\w+)"', cfg))
    # Filament overrides of printer options are generated from this list in PrintConfig.cpp.
    overrides = re.search(r"filament_extruder_override_keys = \{(.*?)\};", cfg, re.S).group(1)
    known |= set(re.findall(r'"(\w+)"', overrides))
    bodies = {
        "build_filament_page": function_body(tab, "void TabFilament::build_filament_page("),
        "add_filament_overrides_page": function_body(tab, "void TabFilament::add_filament_overrides_page("),
    }
    bodies = {k: strip_code(v) for k, v in bodies.items()}
    print_layout = layout(tab, "void TabPrint::build()", known, bodies)
    filament_layout = layout(tab, "void TabFilament::build()", known, bodies)

    po = parse_po(FORK / "bbl/i18n/ja/BambuStudio_ja.po")
    wanted = l_strings(cfg) | l_strings(tab)
    ja = {}
    for s in sorted(wanted):
        if s in po and po[s]:
            try:
                ja[c_unescape(s)] = c_unescape(po[s])
            except UnicodeError:
                pass

    # Handy Slicer's own options (not in the .po file)
    ja.update({
        "Seam tuck": "シームを内側で終える",
        "At the end of an outer wall loop the nozzle goes on into the part, turning off the wall, "
        "so that the retraction happens inside instead of on the visible seam.":
            "外壁の周回の終わりで、ノズルを壁から曲げて部品の内側へ進めます。リトラクトが見える継ぎ目の上ではなく内側で行われるので、継ぎ目が目立ちにくくなります。",
    })

    OUT.write_text(
        json.dumps({"print": print_layout, "filament": filament_layout, "ja": ja}, ensure_ascii=False, indent=0),
        encoding="utf-8",
    )
    for name, lay in (("print", print_layout), ("filament", filament_layout)):
        n = sum(len(g["keys"]) for p in lay for g in p["groups"])
        print(name, [p["page"] for p in lay], n, "options", file=sys.stderr)
    print("ja", len(ja), "strings", OUT.stat().st_size, "bytes", file=sys.stderr)


if __name__ == "__main__":
    main()
