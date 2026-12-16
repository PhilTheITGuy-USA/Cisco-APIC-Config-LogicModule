"""Build the Cisco_APIC_Config ConfigSource from its compact definition.

    python build/build.py

modules/<name>.json (compact) + scripts/lib/apic_common.groovy + scripts/<body>.groovy
  -> dist/<name>.json             the importable ConfigSource export
  -> dist/scripts/<body>.groovy    each assembled script, for the compile and test jobs

Exits 1, naming every problem, when the definition or an assembled script breaks a rule the
portal enforces silently. The export shape is the F5 BIG-IP suite's, which comes from a portal
export; collectionMethod "batchscript" and fileFormat "unix" are from LogicMonitor's docs.
"""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SCRIPTS = ROOT / "scripts"
MODULES = ROOT / "modules"
DIST = ROOT / "dist"
PREAMBLE = SCRIPTS / "lib" / "apic_common.groovy"
GROOVY4 = "//!/lib-groovy/v4"

DEFINITION_KEYS = {"name", "displayedAs", "group", "description", "appliesTo", "searchKeywords",
                   "technicalNotes", "collectionInterval", "discoveryInterval", "adScript",
                   "collectScript"}
DISCOVERY_INTERVALS = {"0m", "15m", "60m", "1440m"}
COLLECTION_INTERVALS = {"1h", "4h", "8h", "1d"}
MAX_FIELD_CHARS = 4096          # portal: "Field value cannot contain more than 4096 characters"
MAX_SCRIPT_CHARS = 49135        # portal import API, groovyScript field

CONFIG_CHECKS = [
    # Every change alerts: the ignore rule ignores nothing.
    {"severity": "warn", "triggerInterval": 0, "name": "ConfigChange", "description":
        "Warns on every change to the configuration.", "type": "ignore",
     "attrs": {"clearAfterMin": 1440, "ignore": {"ignoreContain": [], "ignoreRegex": [], "ignoreBlank": False,
                                                 "ignoreStart": [], "ignoreSpaces": False},
               "clearAfterAck": True}},
    # triggerInterval counts the polls after the first: 1 is two failures in a row.
    {"severity": "warn", "triggerInterval": 1, "name": "RetrievalTest", "description":
        "Warns when the configuration cannot be collected twice in a row.", "type": "fetch"},
]


def strip_comments(text: str) -> str:
    """Drop whole-line // comments and blank lines; the first line (the Groovy 4 pin) stays."""
    lines = text.split("\n")
    return "\n".join([lines[0]] + [l for l in lines[1:] if l.strip() and not l.strip().startswith("//")])


def assemble(body_name: str) -> str:
    body = (SCRIPTS / body_name).read_text(encoding="utf-8")
    text = PREAMBLE.read_text(encoding="utf-8").rstrip() + "\n\n" + body
    return strip_comments(text.replace("\r\n", "\n")) + "\n"


def check(defn: dict, scripts: dict[str, str]) -> list[str]:
    problems = [f"unknown key {k!r}" for k in sorted(set(defn) - DEFINITION_KEYS)]
    problems += [f"missing key {k!r}" for k in sorted(DEFINITION_KEYS - set(defn))]
    if defn.get("discoveryInterval") not in DISCOVERY_INTERVALS:
        problems.append(f"discoveryInterval {defn.get('discoveryInterval')!r} not in {sorted(DISCOVERY_INTERVALS)}")
    if defn.get("collectionInterval") not in COLLECTION_INTERVALS:
        problems.append(f"collectionInterval {defn.get('collectionInterval')!r} not in {sorted(COLLECTION_INTERVALS)}")
    for key in DEFINITION_KEYS - {"adScript", "collectScript"}:
        if len(str(defn.get(key, ""))) > MAX_FIELD_CHARS:
            problems.append(f"{key} is {len(defn[key])} characters, over {MAX_FIELD_CHARS}")
    for name, text in scripts.items():
        if not text.startswith(GROOVY4 + "\n"):
            problems.append(f"{name} does not start with {GROOVY4}")
        if len(text) > MAX_SCRIPT_CHARS:
            problems.append(f"{name} is {len(text)} characters, over {MAX_SCRIPT_CHARS}")
    return problems


def export(defn: dict, ad: str, collect: str) -> dict:
    return {
        "name": defn["name"],
        "displayedAs": defn["displayedAs"],
        "description": defn["description"],
        "appliesTo": defn["appliesTo"],
        "group": defn["group"],
        "searchKeywords": defn["searchKeywords"],
        "technicalNotes": defn["technicalNotes"],
        "type": 6,
        "dataSourceType": 2,
        "collectionMethod": "batchscript",
        "collectionInterval": defn["collectionInterval"],
        "multiInstance": True,
        # A ConfigSource refuses true on import: "Wild value as unique identifier not
        # supported", code 1001 [portal, 2026-12-02].
        "useWildValueAsUniqueIdentifier": False,
        "fileFormat": "unix",
        "activeDiscovery": {
            # A removed tenant's instances go after 30 days. The import reads autoDeleteInstances
            # inverted: false is what turns deletion on [skill, portal 2026-11-01].
            "deleteInactiveInstances": False,
            "groupMethod": "none",
            "discoveryMethod": "ad_script",
            "autoDeleteInstances": False,
            "disableDiscoveredInstances": False,
            "filters": [],
            "params": {"type": "groovy", "content": ad},
            "discoveryInterval": defn["discoveryInterval"],
            "enabled": True,
            "showDeletedInstanceDays": 0,
        },
        "collectionAttrs": {"type": "groovy", "content": collect},
        "configChecks": CONFIG_CHECKS,
        "registryMetadata": {},
    }


def main() -> int:
    problems: list[str] = []
    (DIST / "scripts").mkdir(parents=True, exist_ok=True)
    for path in sorted(MODULES.glob("*.json")):
        defn = json.loads(path.read_text(encoding="utf-8"))
        scripts = {defn[k]: assemble(defn[k]) for k in ("adScript", "collectScript") if k in defn}
        found = check(defn, scripts)
        problems += [f"{path.name}: {p}" for p in found]
        if found:
            continue
        for name, text in scripts.items():
            (DIST / "scripts" / name).write_text(text, encoding="utf-8", newline="\n")
        module = export(defn, scripts[defn["adScript"]], scripts[defn["collectScript"]])
        (DIST / f"{defn['name']}.json").write_text(json.dumps(module, indent=2) + "\n", encoding="utf-8",
                                                    newline="\n")
        print(f"built dist/{defn['name']}.json")
    for p in problems:
        print("ERROR  " + p, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
