# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this repo is

One ConfigSource, `Cisco_APIC_Config`: it reads the configuration of a Cisco ACI fabric from the APIC
REST API and alerts on every change. Phase 1 was built 2026-12-16; the customer imported it 2026-12-18 and runs it on one UK1 APIC.

- `README.md` -- setup and properties
- `docs/design.md` -- research, spec, fabric layout, measured sizes, open questions, later phases
- **The one verification record:** `docs/verification.md`

**Custom work, public repo** (user, 2026-12-21; private until then). Scrub before every push. Real fabric
and APIC names go only in the gitignored `CLAUDE.local.md` and in `..\lab-scrub\scrub.py`'s map;
tracked files use `FabA` to `FabD`, `UK1` and `UK2`.

## Layout

- `modules/Cisco_APIC_Config.json` -- compact definition; `build/build.py` expands it to the export
  shape and holds the fixed values (config checks, discovery settings).
- `scripts/lib/apic_common.groovy` -- prepended whole to both bodies, comments stripped: login and
  failover, checked GETs, the tenant list, the instance split. `scripts/*.ad.groovy` and
  `*.collect.groovy` are the bodies.
- `tests/` -- `harness.groovy` runs the built scripts against `stubs/`, where `FakeApic.groovy` is an
  in-memory fabric behind a fake `cisco.apic` snippet. It copies what the probes saw on a Collector;
  change it only when a real APIC shows something else.
- `reference/` -- LogicMonitor's exported `addCategory_Cisco_APIC` and `Cisco_APIC_Tenants`, local only:
  gitignored and removed from history when the repo went public (2026-12-21). Never edit, ship or commit. **Trust them: many customers run them without failures** (user, 2026-12-16). Where they and
  the design differ on how to talk to the APIC, follow them.
- `tools/apic_probe*.txt` -- the read-only probes, pasted by hand into a Test Script.
- `dist/` is generated, never edited by hand, and **committed here** (user, 2026-12-16), unlike the
  other suites: rebuild and commit it with every change to `modules/`, `scripts/` or `build/`.

## Commands

From the repo root; the folder name contains spaces. Rebuild first: every check reads `dist/`.

```sh
python build/build.py
docker compose -f tests/docker-compose.yml run --rm compile
docker compose -f tests/docker-compose.yml run --rm tests      # no per-case filter; read FAILED lines
python ../logicmonitor-modules-skill/skill/scripts/lm_lint_module.py dist
python ../lab-scrub/check.py                                   # before any push
```

Lint must show 0 errors and exactly two WARNs: ConfigSource shared-checks-only, and the
`autoDeleteInstances is false` note (deletion after 30 days is wanted here).

## Rules that bite

- **Never change an instance id or the split** (`APIC_TENANT_TYPES`, `APIC_FIXED`, the fold in
  `apicTenants`) once released: it orphans that instance's history. The split is fixed and by type for
  every tenant (user, 2026-12-16), never triggered by size, because ids must not change as a tenant
  grows. Nearly all configuration is in tenant `common`, too large for one file.
- **Nothing that varies between runs goes in the text**, not even in the `#` header: no time, no
  controller name. An unchanged fabric must give a byte-identical file.
- **Never store a partial config.** `apicGet` throws unless the answer is complete; a failed tree is
  left out of the output, as LogicMonitor's own batch ConfigSource does. `cisco.apic` returns an empty
  answer, not an error, for a missing object.
- **Discovery prints nothing and exits 2 on any failure**; a partial list would retire instances.
- **A rejected login is tried once.** Only connection problems fail over, and only HTTP 503 is retried:
  trying a wrong password on three controllers every hour could lock the account.
- **No class deny list.** Classes that look like statistics or health (`statsColl`, `bgpRtSummPol`) are
  real configuration under `config-only`, and so is `state` on a cipher.
- **Values the fabric rewrites by itself go in `VOLATILE`** in the collection script, matched on class,
  attribute and value, never a whole attribute everywhere: an hourly Kafka health-check timestamp in
  `aaaKafkaSubscription` `descr` made `aaa` store a version every poll (UK1, 2026-12-18).
- **Never put `v1.0.0` (`APIC_MODULE`) up casually**: it is in every header, so a new value stores a
  version and raises a change alert on every instance of every fabric.
- `query-target=subtree` gives every object its `dn`; `rsp-subtree=full` gives children none.
- `apic.config.collect=true` goes on one APIC, never on a group: some hold leaf, spine and CIMC too.
