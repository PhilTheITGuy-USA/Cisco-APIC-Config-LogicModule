# Cisco APIC ConfigSource module: research, plan and spec

Dec 15, 2026 @Phillip

**Revised Dec 16, 2026** after two read-only tests against one real fabric (APIC 6.0(8f)) and a review of LogicMonitor's own APIC modules. Phase 1 was built the same day. The module spec below describes what was built; the research sections are as first written, except where marked.

## Summary and recommendation

Build one Groovy **BATCHSCRIPT, multi-instance ConfigSource** named `Cisco_APIC_Config` that logs in once per run, pulls configuration-only managed objects (MOs) from the APIC REST API, and emits one normalized, sorted, line-per-object text file per instance: each tenant split by type into up to six instances, plus `infra` (access policies, split by type), `fabric` (fabric policies) and `aaa` (users and security). LogicMonitor's **Any Change** config check then alerts on real changes, and a **Config cannot be retrieved** check alerts on collection failures.

The decisions that make or break this module:

- **No existing module to start from.** LogicMonitor's official Cisco APIC package (17 modules) has DataSources and a PropertySource but no ConfigSource, and no public APIC ConfigSource turned up on LM Exchange, the LM community or GitHub.
- **Query with `query-target=subtree&rsp-prop-include=config-only`.** This returns a flat list of objects with only configurable properties, each carrying its `dn`. The nested form (`rsp-subtree=full`) returns children with neither `dn` nor `rn`, so nothing says which object a setting belongs to. The script sorts everything so the output is deterministic.
- **Always split tenants by type.** In the tested fabric nearly everything is in tenant `common`, which comes to 3,514 KiB, over LogicMonitor's 3 MiB limit.
- **Respect the login throttle.** APIC rate-limits `/api/aaaLogin` and `/api/aaaRefresh` to 2 requests per second (burst 4) per client IP, and Cisco says 40+ API requests per second sustained degrades NGINX. One login per run, one GET per tenant or policy tree, then logout keeps the module far below both.
- **Collect from one APIC per cluster.** Configuration is replicated across all controllers, so collecting from every APIC triples the alerts. A property marks the one resource that collects, with a fallback list of controller addresses.
- **Fail loudly, never store a partial config.** If a query fails or comes back incomplete, that tenant or policy tree is left out of the run, as LogicMonitor's own batch ConfigSource does, instead of storing a half file that produces a huge false diff. The run exits non-zero if nothing was collected.
- **Use the `unix` file format.** It must be chosen at creation and cannot be changed later. It ignores `#` comment lines in diffs. Even so, the header holds nothing that varies between runs: an unchanged fabric gives a byte-identical file, so no new version is stored every hour.

A later phase adds an audit-log source (`aaaModLR`) so an alert can say *who* made a change, which the config diff alone cannot.

## Research findings: the APIC REST API

Everything the module needs is available read-only over HTTPS with a read-only APIC user. Items marked **(verify)** come from memory or a single community post and should be checked against a lab or the DevNet sandbox before relying on them.

### Authentication

| Method | How it works | Fit for this module |
| --- | --- | --- |
| Password login | `POST /api/aaaLogin.json` with `{"aaaUser":{"attributes":{"name":"<user>","pwd":"<pass>"}}}`. The response carries a token (in `imdata[0].aaaLogin.attributes.token`) and sets the `APIC-cookie` cookie, which every later request sends. | Default. Simple, works with the `apic.api.user` / `apic.api.pass` properties LogicMonitor's APIC package already uses. |
| Token refresh | `GET /api/aaaRefresh.json` with the cookie extends the session. Default token lifetime is 600 seconds (10 minutes), set by `webtokenTimeoutSeconds` on `uni/userext/pkiext/webtokendata` ([Cisco Community](https://community.cisco.com/t5/controllers/extend-apic-api-token-timeout/td-p/4762123)). | Optional. A one-hour collection interval outlives the token, so the script usually logs in once per run and reuses the token only within the run. |
| Signature (certificate) auth | An X.509 certificate is attached to the local user (`aaaUserCert`). Each request carries four cookies: `APIC-Request-Signature` (base64 RSA-SHA256 signature of method + URI + body, no trailing newline), `APIC-Certificate-DN`, `APIC-Certificate-Algorithm=v1.0`, `APIC-Certificate-Fingerprint` ([Cisco Community, Postman walkthrough](https://community.cisco.com/t5/data-center-documents/cisco-apic-signature-based-transactions-rest-api-using-postman/m-p/3388216)). | Optional mode. Cisco [recommends it for production code](https://developer.cisco.com/site/aci/docs/guides/getting-started/) because it skips login and its throttle. Costs a private key stored as a LogicMonitor property. |
| Remote (TACACS, RADIUS, LDAP) users | Username form `apic#<loginDomain>\\<user>` **(verify)**. | Supported through an optional `apic.config.login.domain` property. |

### Queries that return configuration

- **Config-only subtree (tested Dec 16: children come back without `dn` or `rn`, so use `query-target=subtree` instead):** `GET /api/mo/<dn>.json?rsp-subtree=full&rsp-prop-include=config-only` returns the object and every configurable descendant, with only configurable properties ([Cisco Community accepted answer](https://community.cisco.com/t5/application-centric-infrastructure/rest-call-moquery-equivalent-for-all-properties/m-p/4136365)). This is the same as the GUI's "Only Configuration" JSON export.
- **Discovery of tenants:** `GET /api/class/fvTenant.json?rsp-prop-include=naming-only` **(verify the `naming-only` value)**, or the plain class query.
- **Responses** are `{"totalCount":"N","imdata":[{"<class>":{"attributes":{…},"children":[…]}}]}`. Children may carry only `rn`, not `dn`, so the script builds each child's `dn` as parent `dn` + `/` + `rn` **(verify)**.
- **Large responses:** APIC has a maximum response size, and very large class queries fail; the [aci-exporter project](https://github.com/opsdis/aci-exporter/issues/37) pages with `page-size` (max 1000) and adds `order-by=<class>.dn` because pages are otherwise inconsistent. Subtree queries per tenant normally stay well under the limit, but the script needs a size guard.
- **Passwords and secrets** are not returned in readable form by REST reads **(verify per class)**.

### Configuration subtrees to collect

| Instance | DN queried | What it covers |
| --- | --- | --- |
| `tenant-<name>` (one per tenant, including `common`, `infra`, `mgmt`) | `uni/tn-<name>` | VRFs, bridge domains, subnets, application profiles, EPGs, contracts, filters, L3Outs, service graphs |
| `infra` | `uni/infra` | Access policies: VLAN pools, domains, AAEPs, interface and switch profiles, policy groups, interface policies |
| `fabric` | `uni/fabric` | Fabric policies: pod policies, NTP, DNS, SNMP, syslog, BGP route reflectors, monitoring, firmware groups |
| `aaa` | `uni/userext` | Local users, security domains, roles, login domains, TACACS/RADIUS/LDAP providers |
| `controller` (optional) | `uni/controller` and `uni/fabric/...` node identity **(verify DN)** | Fabric membership (node IDs, names, serials) so node add and remove shows as a change |

### Native snapshots and export, and why not to use them here

APIC can export its whole configuration as a JSON or XML archive through an export policy (`configExportP`, with `snapshot=true` to keep it on the controller), and the GUI can compare two snapshots ([Ansible `aci_config_export_policy` docs](https://docs.ansible.com/projects/ansible/latest/collections/cisco/aci/aci_config_export_policy_module.html), [Cisco Community](https://community.cisco.com/t5/application-centric/methods-to-compare-configuration-between-two-apic-controllers/m-p/3993919)). It is the wrong source for this module: triggering an export needs write privileges, creates jobs and snapshot clutter on the APIC, and produces a compressed archive the script would have to fetch and unpack. Direct config-only queries need read-only rights and give the same content.

### Rate limits and load

From Cisco's [Troubleshoot a Slow APIC GUI](https://www.cisco.com/c/en/us/support/docs/cloud-systems-management/application-policy-infrastructure-controller-apic/217879-troubleshoot-a-slow-apic-gui.html) tech note (updated January 22, 2026):

- `/api/aaaLogin` and `/api/aaaRefresh` have a fixed throttle of **2 requests per second, burst 4**, per client IP. Excess requests get HTTP 503.
- An optional user-configured NGINX request throttle applies to all `/api/` calls, per client IP. From ACI 6.1(2) its maximum is 40 r/s or 2,400 r/min.
- **40+ requests per second sustained** degrades NGINX; each APIC runs its own NGINX, so load lands only on the controller queried.
- Cisco's guidance for scripts: don't log in and out for each request, reuse and refresh the session, and collapse many small queries into one parent query.
- Requests that run longer than 90 seconds time out.

The planned load is about 4 + (number of tenants) GETs plus one login per hour per fabric, which is negligible.

### Multi-APIC clusters

A fabric usually has 3 APICs with a replicated, sharded database, so every controller returns the same configuration. LogicMonitor users often add each APIC as its own resource for the existing performance DataSources. The ConfigSource must run against only one of them, or the same change raises three alerts.

## Research findings: LogicMonitor ConfigSources

### What the platform offers

From [ConfigSource Configuration](https://www.logicmonitor.com/support/configsource-configuration) (updated August 12, 2026) and [Config Checks](https://www.logicmonitor.com/support/logicmodules/articles/config-checks):

| Setting | Options and limits | Choice for this module |
| --- | --- | --- |
| Collection method | `SCRIPT` (single or multi-instance) or `BATCHSCRIPT` (multi-instance, one run returns all instances) | `BATCHSCRIPT`: one login and one run per fabric |
| Script language | Embedded Groovy or embedded PowerShell | Groovy |
| Collection schedule | 1 hour (default), 4 hours, 8 hours, 1 day | 1 hour |
| File size | 3 MiB maximum per config file (per instance) | Size guard in the script, split large tenants |
| File format | `arbitrary` (default), `unix`, `java-properties`; fixed once the module is saved | `unix`: `#` lines are comments and ignored by Any Change, blank lines and extra spaces ignored |
| Instance key in BATCHSCRIPT | `##WILDVALUE##`; values containing `:`, `#`, `\`, or a space return NoData | Sanitize tenant names (ACI allows `:` and `.` in names) |
| Retention | Config files viewable until the LMES data view period ends; download through the API to keep longer | No change |
| Local collector | Required | Collector needs HTTPS to the APICs |

BATCHSCRIPT output must be JSON shaped as `{"data":{"<wildvalue>":{"configuration":"<text>"}}}`. Active Discovery returns the instance list in the usual `wildvalue##wildalias##description####auto.prop=value` line format ([ConfigSource Active Discovery script](https://www.logicmonitor.com/support/configsource-active-discovery-script)).

### Config check types

| Check | Fires when | Use here |
| --- | --- | --- |
| Config cannot be retrieved | The collection script fails | Yes, warning, with an alert trigger interval of 2 polls |
| Any Change | Any line differs from the previous version, after ignore filters; can clear on acknowledge, after a set time, or whichever comes first | Yes, the main alert |
| Missing Field | A string or regex is absent | Optional, for example a required NTP or syslog policy |
| Value | A captured value fails a comparison, or changes | Optional, for watching one setting more strictly |
| Groovy script | A script that receives the text in `config` returns 1 (collector 25.200+) | Optional, for policy checks such as "no EPG without a contract" |

### Collector helpers

- **ScriptCache** (collector 29.100+) stores strings between runs on the same collector: `ScriptCache.getCache()`, `set(key, value, expireInMs)`, `get(key)`, `remove(key)`. Load it through the class loader in a try block so older collectors fall back cleanly ([Collector Script Caching](https://www.logicmonitor.com/support/collectors/collector-configurations/collector-script-caching)).
- **Properties** come from `hostProps.get("name")`. LogicMonitor's own APIC package uses `apic.api.user`, `apic.api.pass` and `apic.api.port` (default 443), with a read-only APIC user ([Cisco APIC Monitoring](https://www.logicmonitor.com/support/monitoring/networking-firewalls/cisco-apic-monitoring)). Reusing these names means no new credentials for customers who run that package.
- **Category:** the package's `addCategory_Cisco_APIC` PropertySource tests the API (class `procEntity`) and adds the system category `CiscoAPIC`, confirmed in Phillip's portal.

### Existing APIC modules

The official package covers APIC releases 3.2 to 6.0 and contains 16 DataSources (tenants, EPGs, bridge domains, BGP, fabric health, cluster status and more) plus one PropertySource. It has no ConfigSource. Searches of LM Exchange, the LM community and the web found no community APIC ConfigSource either, so this module is new work.

## Community lessons

Practitioners who track ACI changes land on the same pattern: pull JSON per tenant plus `infra` and `fabric`, store it, and diff text. The lessons that shape this spec:

- **Split by tenant, infra and fabric.** Cisco's open-source [acitoolkit Snapback](https://acitoolkit.readthedocs.io/en/latest/snapback.html) saves `fabric.json`, `infra.json` and one `tenant-<name>.json` per tenant into git and diffs by line. Per-tenant files keep diffs readable and each file small.
- **"Only Configuration" JSON plus a text diff works.** A [Cisco Community thread](https://community.cisco.com/t5/application-centric/methods-to-compare-configuration-between-two-apic-controllers/m-p/3993919) compares fabrics by exporting objects as config-only JSON and diffing, or by scripting the same GETs in Python.
- **Sort before diffing.** The [aci-exporter project](https://github.com/opsdis/aci-exporter/issues/37) found APIC result order inconsistent across pages without `order-by`. Diff noise from reordering is the most common failure of naive config tracking, so the script sorts objects by DN and attributes by name.
- **Diffs say what, the audit log says who.** The APIC audit log (class `aaaModLR`, shown under System > Audit Log) records user, time and the changed object; one community user pulls a daily report with `api/node/class/aaaModLR.json?query-target-filter=wcard(aaaModLR.created,"YYYY-MM-DD")` ([Cisco Community](https://community.cisco.com/t5/application-networking/track-config-changes-in-aci-logs/td-p/3340549)).
- **Scripts are the usual cause of APIC slowness.** Cisco TAC's [slow GUI tech note](https://www.cisco.com/c/en/us/support/docs/cloud-systems-management/application-policy-infrastructure-controller-apic/217879-troubleshoot-a-slow-apic-gui.html) leads with "high rate of API requests sourced from a script" and names login-per-request as the top mistake.
- **`show running-config` is not a substitute.** It is too large to be useful on a big fabric ([ipSpace.net](https://blog.ipspace.net/2018/06/automation-win-document-cisco-aci/)), and a recent community post reports it deprecated after the move to 6.1 **(unverified)**.

Gaps in the research: Reddit blocked automated access, and GitHub code search needs a linked GitHub account, so neither was searched directly. Web searches that cover both found no LogicMonitor APIC ConfigSource.

## Module spec: Cisco\_APIC\_Config ConfigSource

### Identity

| Field | Value |
| --- | --- |
| Name | `Cisco_APIC_Config` |
| Display name | Cisco APIC Configuration |
| Group | Cisco APIC |
| Collection method | `BATCHSCRIPT`, multi-instance, Active Discovery on |
| Script type | Embedded Groovy (discovery and collection) |
| Schedule | 1 hour; Active Discovery every 1 hour |
| File format | `unix` |
| Automatically delete instances | On, delete after 30 days (keeps history if a tenant is removed by mistake) |
| Minimum collector | 35.003, as LogicMonitor's own `cisco.apic` modules state. Target APIC: 6.0(8f) and later |

### AppliesTo

```
hasCategory("CiscoAPIC") && apic.api.user && apic.api.pass && apic.config.collect == "true"
```

The CiscoAPIC category is confirmed on the APIC resources of all six fabrics. `apic.config.collect` is set on exactly one APIC per fabric (set on the resource itself, never on a group), which is how the module avoids triple alerts.

### Fabric layout: one collector APIC per fabric

The portal has 6 fabrics: FabA, FabB, FabC, FabD, UK1 and UK2, with 3 APICs each, 18 in all. Every APIC is its own resource with the `CiscoAPIC` category and the APIC package applied. Without a selector, the ConfigSource would run on every APIC and raise 3 alerts per change.

| Fabric | APIC resources | Set on one resource: `apic.config.collect=true` | Failover controllers | Fabric name |
| --- | --- | --- | --- | --- |
| FabA | 3 with the `FabA` prefix | The first FabA APIC | Learned from the fabric | `FabA`, from the name prefix |
| FabB | 3 with the `FabB` prefix | The first FabB APIC | Learned from the fabric | `FabB`, from the name prefix |
| FabC | 3 with the `FabC` prefix | The first FabC APIC | Learned from the fabric | `FabC`, from the name prefix |
| FabD | 3 with the `FabD` prefix | The first FabD APIC | Learned from the fabric | `FabD`, from the name prefix |
| UK1 | 3 with the `UK1` prefix | The first UK1 APIC | Learned from the fabric | `UK1`, from the name prefix |
| UK2 | 3 with the `UK2` prefix | The first UK2 APIC | Learned from the fabric | `UK2`, from the name prefix |

The first 12 APICs sit in one shared resource group, so nothing fabric-specific can be set on the group. Shared settings (`apic.api.user`, `apic.api.pass`, `apic.api.port`, include and exclude regexes) go on the group; the only per-resource setting is the collect flag, on one resource per fabric. UK1 and UK2 are each in a group of that name under a UK folder, so the shared settings must reach that folder too.

The UK1 and UK2 groups hold more than APICs: 3 CIMC resources (the APIC servers' hardware management), 2 leaf and 2 spine switches each. The other four fabrics have leaf and spine resources too, scattered among other LogicMonitor groups. None of them need to be found or moved: the module applies only where the collect flag is set. **So never set `apic.config.collect` on a group**, only on one APIC. As a safeguard, discovery and collection exit non-zero unless the controller query returns at least one controller, which stops a run pointed at anything else **(verify on a leaf)**.

How it works:

- **One resource per fabric collects.** Set `apic.config.collect=true` only on the chosen APIC in each fabric, so AppliesTo matches exactly one resource per fabric. Config history and alerts stay on that one resource.
- **Failover learned from the fabric, not typed in.** After each successful login, the script reads the fabric's controller list (`GET /api/class/topSystem.json?query-target-filter=eq(topSystem.role,"controller")`, using `oobMgmtAddr`, or `inbMgmtAddr` if out-of-band is empty) **(verify attribute names)** and saves it in ScriptCache under the resource's hostname. If `system.hostname` fails next time, the script tries those addresses in order. `apic.config.hosts` stays as an optional per-resource override. The configuration is the same on all three APICs, so files stay comparable and no instance moves to another resource.
- **Fabric name worked out, not typed in.** The script takes the fabric name in this order: `apic.config.fabric` if set on the resource; else the first match of `apic.config.fabric.regex` (default `(?i)^(.+?)[-_.]?apic`) against `system.displayname`, which turns `FabAapic001` into `FabA` and `UK1apic001` into `UK1`. (The first default, letters only, gave `FabAapic` and `LD`.) The header line and alert message use it. The APIC's own fabric domain name could be a third source **(verify which class holds it)**.
- **Where to set them.** On the shared group: credentials and any regex settings. On one APIC per fabric: `apic.config.collect=true`. Nothing else is needed per resource unless the display names stop following the prefix pattern.
- **Considered and rejected:** automatic leader election on every APIC. When the leader changes, instances and their config history would move to a different resource and old instances would raise retrieval alerts.
- **Collector load.** Point the collecting resources at collectors near each fabric; each run is about 4 + (tenants) GETs per fabric per hour.

### Properties

| Property | Required | Default | Purpose |
| --- | --- | --- | --- |
| `apic.api.user` | Yes | none | Read-only APIC user (shared with LogicMonitor's APIC package) |
| `apic.api.pass` | Yes, unless cert auth | none | Password |
| `apic.api.port` | No | 443 | HTTPS port |
| `apic.config.collect` | Yes | none | `true` on the one resource per fabric that collects |
| `apic.config.hosts` | No | `system.hostname` | Optional override. By default the script tries system.hostname, then the controller list it learned from the fabric |
| `apic.config.auth` (phase 2) | No | `password` | `password` or `certificate` |
| `apic.config.cert.dn` (phase 2) | If certificate | none | DN of the `aaaUserCert`, for example `uni/userext/user-lm/usercert-lm` |
| `apic.config.cert.credential` (phase 2) | If certificate | none | PKCS#8 PEM private key. The `.credential` ending is what makes the portal mask it |
| `apic.config.tenant.include` | No | `.*` | Regex of tenant names to collect |
| `apic.config.tenant.exclude` | No | none | Regex of tenant names to skip |
| `apic.config.ignore.attrs` | No | none | Comma-separated attribute names to leave out |
| `apic.config.ignore.classes` | No | none | Comma-separated class-name regexes to leave out. Related: apic.config.fabric (optional fabric name override) and apic.config.fabric.regex (default `(?i)^(.+?)[-_.]?apic`, applied to system.displayname) |

The `cisco.apic` snippet takes no login domain, certificate check or timeout setting, so the first draft's properties for those were dropped. A remote user can be entered in `apic.api.user` as `apic#<domain>\\<user>` **(verify)**.

### Instances

The split is fixed and applies to every tenant whatever its size: an instance ID that changed when a tenant grew would leave its history behind.

| Instance | Top-level objects (`rn` prefix) | Size in the tested fabric (tenant `common`) |
| --- | --- | --- |
| `tenant-<name>-l3outs` | `out`, `l2out` | 1,717 KiB |
| `tenant-<name>-routing` | `subj`, `prof`, `attr` (route maps, match and set rules) | 837 KiB |
| `tenant-<name>-apps` | `ap` (application profiles, EPGs) | 545 KiB |
| `tenant-<name>-networks` | `BD`, `ctx` (bridge domains, subnets, VRFs) | 231 KiB |
| `tenant-<name>-contracts` | `brc`, `flt`, `oobbrc`, `taboo`, `cif` | 43 KiB |
| `tenant-<name>-other` | The tenant itself and everything not listed above | about 140 KiB |
| `infra-bundles` | `funcprof/accbundle` (port channel and vPC policy groups) | Part of `funcprof`, 1,940 KiB in all |
| `infra-accessports` | `funcprof/accportgrp` (access port policy groups) | Part of `funcprof` |
| `infra-profiles` | `accportprof`, `nprof`, `spaccportprof`, `spprof` (interface and switch profiles) | 549 KiB |
| `infra-other` | Everything else under `uni/infra` | about 156 KiB, plus the rest of `funcprof` |
| `fabric` | All of `uni/fabric` | 224 KiB |
| `aaa` | All of `uni/userext` | 21 KiB |

The `-other` instances catch any type not listed, so nothing is dropped silently.

**Measured on all six fabrics, Dec 16** (KiB; every fabric has only the tenants `common`, `infra` and `mgmt`, and the last two total 19 to 31 KiB). The limit is 3,072 per instance:

| Fabric | l3outs | routing | apps | networks | contracts | other | `funcprof` | All of `uni/infra` | Whole fabric |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| FabA | 1,717 | 837 | 545 | 231 | 43 | 141 | 1,940 | 2,645 | 6,435 |
| FabB | 1,228 | 533 | 510 | 219 | 41 | 142 | 1,771 | 2,377 | 5,315 |
| FabD | 1,231 | 613 | 146 | 84 | 35 | 158 | 894 | 1,241 | 3,747 |
| FabC | 796 | 342 | 109 | 74 | 34 | 157 | 759 | 1,040 | 2,800 |
| UK2 | 496 | 109 | 64 | 62 | 24 | 183 | under 390 | 390 | 1,577 |
| UK1 | 525 | 100 | 57 | 58 | 13 | 199 | under 267 | 267 | 1,420 |

So the split is final. The largest piece, `funcprof` in FabA, is 63% of the limit even before it is divided in two.

**Wildvalue.** Replace every character of the tenant name outside `[A-Za-z0-9_-]` with `_`. If that changed the name, add `_` and the first 6 hex digits of the original name's SHA-256, so `a.b` and `a:b` stay distinct.

### Talking to the APIC

Use LogicMonitor's `cisco.apic` Collector snippet, as its own APIC DataSources do: `getCookie`, `getData`, `logoutSession`. Log in once per run, make every query on that cookie one at a time, and log out in a `finally`. No token is cached: an hourly run outlives the 10-minute token.

`getData` throws on HTTP 400 and 403 and on a refused connection. It returns an empty `imdata`, with no error, for an object that does not exist. So the script accepts an answer only if `imdata` is not empty, its size equals `totalCount`, every object has a `dn`, and the queried object itself is present. Timeout behaviour is untested.

### Active Discovery

1. Log in and `GET /api/node/class/fvTenant.json`; apply the include and exclude regexes.
2. Emit all six instances for every tenant, with `auto.apic.tenant.name=<original name>`. They exist even when a type has no objects, so the first contract a tenant ever gets shows as a change instead of starting a new history.
3. Emit the fixed `infra-*`, `fabric` and `aaa` instances.
4. On any failure, or an empty tenant list, print nothing and exit non-zero so existing instances are not removed.

### Collection run

1. **Pick a controller.** Try `system.hostname`, then the learned or configured addresses; use the first that completes login.
2. **Query each tenant, `uni/infra`, `uni/fabric` and `uni/userext` in turn, never in parallel.** One GET each, with `query-target=subtree&rsp-prop-include=config-only`; the script then divides each answer into its instances.
3. **Normalize** (rules below).
4. **Size guard.** An instance over 2.8 MiB is left out with a clear message, never truncated. The others are kept.
5. **Emit** the BATCHSCRIPT JSON. A tenant or tree that failed is left out and named on stderr; a lost connection ends the run with what was read. Exit 0 if anything was collected, non-zero otherwise. A type with no objects gets a file saying `(no objects)`.

A rejected login is never repeated on another controller, so a wrong password cannot lock the account. Only a connection problem moves on to the next controller, and only HTTP 503 (the login throttle) is retried.

### Normalization rules

These turn APIC JSON into stable, line-diffable text.

1. Take each object's `dn` and write it relative to the object queried (`BD-Web`, not `uni/tn-Prod/BD-Web`), which saves about 7%. The header names the root.
2. Drop only classes matching `apic.config.ignore.classes`. There is no built-in class deny list: under `config-only` the original one (`^fault`, `^health`, `^stats`, `Rt`) matched real configuration such as route summarization (`bgpRtSummPol`) and statistics policies (`statsColl`).
3. Strip `dn`, `rn` and anything in `apic.config.ignore.attrs`. Of the attributes first listed as volatile, only `state` came back, on `commCipher`, `latencyPtpMode`, `pkiCertReq` and `pkiCsyncPolicy`. Keep it: on a cipher it is the enabled setting.
   - Values the fabric itself rewrites on a schedule are left out by a short fixed list in the collection script (`VOLATILE`), each matched on class, attribute and value so a description someone typed is still a change. The one entry so far, seen on UK1 on 2026-12-18: an `aaaKafkaSubscription` (a Kafka export subscriber, here Nexus Dashboard) has its `descr` rewritten hourly as `kafka health check at timestamp <epoch>`, which stored a new `aaa` version and raised a change alert on every poll.
4. Drop attributes whose value is an empty string, so the file shows only what is set.
5. Sort objects by `dn` and attributes by name.
6. Write one line per object: `<relative dn> [<class>] attr1=value1 attr2=value2 …`. Quote values with spaces as `attr="value"`, and escape line breaks.
7. Start the file with `#` header lines: module version, fabric, APIC version, root `dn`, object count. No time and no controller name, so the whole file is identical until something changes.

Example output for one instance, `tenant-Prod-networks`:

```
# Cisco_APIC_Config v1.0.0 | fabric FabA | APIC 6.0(8f) | uni/tn-Prod | 4 objects
BD-Web [fvBD] arpFlood=yes name=Web unicastRoute=yes unkMacUcastAct=proxy
BD-Web/rsctx [fvRsCtx] tnFvCtxName=Prod-VRF
BD-Web/subnet-[10.1.1.1/24] [fvSubnet] ip=10.1.1.1/24 scope=public
ctx-Prod-VRF [fvCtx] name=Prod-VRF pcEnfPref=enforced
```

In the tested fabric one line per object averages 125 to 205 bytes.

### Config checks and alerts

| Check | Severity | Settings |
| --- | --- | --- |
| Config cannot be retrieved | Warning | Alert trigger interval 2 (two failed hourly runs) |
| Any Change | Warning | Clear after 24 hours or on acknowledge, whichever comes first; no extra filters needed because the header is in comments |

Alert message should name the fabric, instance and controller and tell the reader to open the config diff in the resource's Configs tab. Whether the alert message can include the diff text through a token is an open question.

## Implementation plan for Claude Code

Built in this repository; see `CLAUDE.md` for the layout and commands.

### Phases

1. **Phase 1, core module.** Password auth through `cisco.apic`, controller failover, tenants and `infra` split by type, `fabric` and `aaa` instances, normalization, size guard, the two main config checks, README. Done when it runs clean in the collector's Test Script against a real APIC and two consecutive runs with no APIC change produce identical files.
2. **Phase 2, hardening.** Certificate auth, optional `controller` instance for node membership, optional `attr` output format, Groovy check examples.
3. **Phase 3, who changed it.** A separate scripted EventSource (or LogSource) that polls `aaaModLR` since its last run and raises an event with user, object and change description, so an Any Change alert can be matched to a person. Polling `aaaModLR` as a ConfigSource would change every run, so it does not belong in this module.

### Testing

- **Unit tests** on the normalizer using fixtures: deterministic output from shuffled input, every object landing in exactly one instance, folded wildvalues staying distinct, size guard.
- **Stability test:** collect twice from a live APIC with no changes; the files must match byte for byte below the header. Any difference reveals an attribute missing from the deny list.
- **Change test:** make one change (for example, a BD description) and confirm the diff is exactly one line.
- **Failure tests:** wrong password, unreachable first controller, 503 from the throttle, a response cut short. None may store a partial file.
- **Lab:** Cisco DevNet offers an always-on ACI simulator sandbox **(verify it is still available and read-only access is enough)**; a customer lab APIC is better for the stability test.

## Open questions

- [ ] Answered: APIC 6.0(8f) and later. Test against 6.0(8f) and at least one 6.1(2)+ release, where the NGINX throttle maximum dropped to 40 r/s.
- [ ] Answered: each APIC is its own resource, fabrics FabA, FabB, FabC and FabD with 3 each, sharing one resource group, plus UK1 and UK2; see Fabric layout, and the first APIC in each fabric collects.
- [ ] Should infra tenants (`infra`, `mgmt`, `common`) alert at a higher severity than customer tenants?
- [ ] Answered: username and password, from the existing apic.api.user and apic.api.pass properties. Certificate auth stays an optional phase 2 item.
- [ ] Answered: the category is `CiscoAPIC`.
- [ ] Does LogicMonitor mask a property named `apic.config.cert.key`?
- [ ] In BATCHSCRIPT, does omitting one instance raise "cannot be retrieved" for just that instance? LogicMonitor's own batch ConfigSource omits failed instances; the alert is still to be seen in the portal.
- [ ] Can an Any Change alert message include the diff text through a token?
- [ ] Is there a BATCHSCRIPT output size limit beyond 3 MiB per instance?
- [x] Answered: one. Two reads seconds apart were identical for the two largest trees; an hour apart (UK1, 2026-12-18, as a module) 23 of 24 instances stayed unchanged and `aaa` changed on every poll through an `aaaKafkaSubscription` timestamp, now left out (see Normalization rules, step 3). Other fabrics may have subscribers of their own.
- [x] Answered: all six fabrics fit; see Instances.
- [x] Answered: UK1 and UK2 have 3 APICs each with the `CiscoAPIC` category, in their own groups under a UK folder, beside CIMC, leaf and spine resources.
- [ ] Can the finished module be imported through the LogicMonitor REST API, or only pasted in the UI?

## Sources

- [Cisco APIC Monitoring](https://www.logicmonitor.com/support/monitoring/networking-firewalls/cisco-apic-monitoring), LogicMonitor
- [ConfigSource Configuration](https://www.logicmonitor.com/support/configsource-configuration), LogicMonitor
- [Config Checks](https://www.logicmonitor.com/support/logicmodules/articles/config-checks), LogicMonitor
- [ConfigSource Active Discovery script](https://www.logicmonitor.com/support/configsource-active-discovery-script), LogicMonitor
- [Collector Script Caching](https://www.logicmonitor.com/support/collectors/collector-configurations/collector-script-caching), LogicMonitor
- [Troubleshoot a Slow APIC GUI](https://www.cisco.com/c/en/us/support/docs/cloud-systems-management/application-policy-infrastructure-controller-apic/217879-troubleshoot-a-slow-apic-gui.html), Cisco TAC tech note 217879
- [Getting Started with Cisco ACI Programmability](https://developer.cisco.com/site/aci/docs/guides/getting-started/), Cisco DevNet
- [APIC signature-based transactions with Postman](https://community.cisco.com/t5/data-center-documents/cisco-apic-signature-based-transactions-rest-api-using-postman/m-p/3388216), Cisco Community
- [Extend APIC API token timeout](https://community.cisco.com/t5/controllers/extend-apic-api-token-timeout/td-p/4762123), Cisco Community
- [moquery equivalent for all properties](https://community.cisco.com/t5/application-centric-infrastructure/rest-call-moquery-equivalent-for-all-properties/m-p/4136365), Cisco Community
- [Methods to compare configuration between two APIC controllers](https://community.cisco.com/t5/application-centric/methods-to-compare-configuration-between-two-apic-controllers/m-p/3993919), Cisco Community
- [Track config changes in ACI logs](https://community.cisco.com/t5/application-networking/track-config-changes-in-aci-logs/td-p/3340549), Cisco Community
- [cisco.aci.aci\_config\_export\_policy](https://docs.ansible.com/projects/ansible/latest/collections/cisco/aci/aci_config_export_policy_module.html), Ansible docs
- [Snapback: Configuration Snapshot and Rollback](https://acitoolkit.readthedocs.io/en/latest/snapback.html), acitoolkit
- [aci-exporter issue 37: pagination](https://github.com/opsdis/aci-exporter/issues/37), GitHub
- [Automation Win: Document Cisco ACI Configuration](https://blog.ipspace.net/2018/06/automation-win-document-cisco-aci/), ipSpace.net
