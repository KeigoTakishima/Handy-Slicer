"""Flattens Bambu Studio's BBL system profiles into one JSON file per printer for the app.

Each output file (engine/src/main/assets/profiles/<id>.json) holds:
  {"id", "name", "machine": {...}, "default_process", "default_filament",
   "processes": {name: {...}}, "filaments": {name: {...}}}
where every profile has its "inherits" chain and "include" templates already merged, in the
same order PresetBundle uses: parent, then includes, then the profile's own keys.

Run from the repository root:  python tools/profiles/flatten_profiles.py
"""
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
BBL = os.path.join(ROOT, "native", "bambustudio", "resources", "profiles", "BBL")
OUT = os.path.join(ROOT, "engine", "src", "main", "assets", "profiles")

# app printer id -> machine profile name. Dual-extruder printers (H2D) are not handled yet.
PRINTERS = {
    "a1mini": "Bambu Lab A1 mini 0.4 nozzle",
    "a1": "Bambu Lab A1 0.4 nozzle",
    "p1s": "Bambu Lab P1S 0.4 nozzle",
    "x1c": "Bambu Lab X1 Carbon 0.4 nozzle",
}

# Filament families offered in the app (prefix of the profile name, before " @").
FILAMENTS = [
    "Bambu PLA Basic", "Bambu PLA Matte", "Bambu PLA Silk+", "Bambu PETG HF", "Bambu PETG Basic",
    "Bambu ABS", "Bambu ASA", "Bambu TPU 95A HF",
    "Generic PLA", "Generic PLA Silk", "Generic PETG", "Generic ABS", "Generic ASA", "Generic TPU",
]

# Bookkeeping keys that are not slicing settings.
META = {"type", "name", "inherits", "include", "from", "setting_id", "filament_id", "instantiation",
        "description", "version", "is_custom_defined", "renamed_from", "base_id"}


def load_all():
    by_name = {}
    for dirpath, _, files in os.walk(BBL):
        kind = os.path.relpath(dirpath, BBL).split(os.sep)[0]
        if kind not in ("machine", "process", "filament"):
            continue
        for f in files:
            if not f.endswith(".json"):
                continue
            with open(os.path.join(dirpath, f), encoding="utf-8") as fh:
                data = json.load(fh)
            if "name" in data:
                by_name[(kind, data["name"])] = data
    return by_name


def resolve(kind, name, by_name, cache):
    key = (kind, name)
    if key in cache:
        return cache[key]
    data = by_name[key]
    merged = {}
    if data.get("inherits"):
        merged.update(resolve(kind, data["inherits"], by_name, cache))
    includes = data.get("include") or []
    if isinstance(includes, str):
        includes = [includes]
    for inc in includes:
        merged.update(resolve(kind, inc, by_name, cache))
    merged.update({k: v for k, v in data.items() if k not in META})
    cache[key] = merged
    return merged


def main():
    by_name = load_all()
    cache = {}
    os.makedirs(OUT, exist_ok=True)
    index = []
    for pid, machine_name in PRINTERS.items():
        machine = resolve("machine", machine_name, by_name, cache)
        processes, filaments = {}, {}
        for (kind, name), data in sorted(by_name.items()):
            if data.get("instantiation") != "true" or kind == "machine":
                continue
            flat = resolve(kind, name, by_name, cache)
            if machine_name not in (flat.get("compatible_printers") or []):
                continue
            if kind == "process":
                processes[name] = dict(flat)  # copy: the cache is shared between printers
            elif any(name.startswith(f + " @") for f in FILAMENTS):
                filaments[name] = dict(flat)
        for d in list(processes.values()) + list(filaments.values()):
            for k in ("compatible_printers", "compatible_printers_condition", "compatible_prints",
                      "compatible_prints_condition"):
                d.pop(k, None)
        default_process = machine.get("default_print_profile", "")
        default_filament = (machine.get("default_filament_profile") or [""])[0]
        if default_process not in processes:
            default_process = next(iter(processes), "")
        if default_filament not in filaments:
            default_filament = next(iter(filaments), "")
        out = {
            "id": pid,
            "name": machine_name,
            "machine": machine,
            "default_process": default_process,
            "default_filament": default_filament,
            "processes": processes,
            "filaments": filaments,
        }
        path = os.path.join(OUT, pid + ".json")
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(out, fh, ensure_ascii=False, separators=(",", ":"))
        index.append(pid)
        print(f"{pid}: {len(processes)} processes, {len(filaments)} filaments, "
              f"{os.path.getsize(path) // 1024} KB", file=sys.stderr)


if __name__ == "__main__":
    main()
