# Verification record

The one place that says what is proven, and by which layer. Update it when a layer proves (or
disproves) something; nowhere else claims verification.

| What | Local checks | Collector, by hand | Portal import | Live fabric, as a module |
|---|---|---|---|---|
| Export shape | lint 2026-12-16: 0 errors, 2 expected WARNs | -- | imported 2026-12-18 by the customer, no refusal reported; export again not yet done | -- |
| Import keeps every field (export again, diff against `dist/`) | -- | -- | pending | -- |
| Flat config-only query names every object, count matches `totalCount` | harness (fake snippet) | 2026-12-16, all six fabrics | -- | pending |
| Every instance under 3 MiB | -- | 2026-12-16, all six fabrics; largest 1940 KiB before its split | -- | pending |
| Discovery finds every instance | harness | -- | -- | 2026-12-18, UK1: 24 instances (3 tenants) |
| Two reads of an unchanged fabric are identical | harness: whole file, shuffled answers; a Kafka health-check timestamp left out | 2026-12-16, seconds apart, two largest trees of each fabric | -- | 2026-12-18, UK1, hourly: 23 of 24; `aaa` failed on an `aaaKafkaSubscription` timestamp, fixed in the build after it, pending a re-test |
| `cisco.apic` throws on HTTP 400, 403 and a refused connection; empty answer for a missing object | harness copies this | 2026-12-16, one fabric | -- | -- |
| What `getCookie` does on a rejected login | harness: four plausible shapes, one attempt each | not tried, to avoid locking the account | -- | pending |
| A timeout in `cisco.apic` | harness: `SocketTimeoutException` assumed | -- | -- | pending |
| Failover to a learned controller, through ScriptCache | harness | addresses seen 2026-12-16 | -- | pending |
| A leaf or spine is refused (reports no controller) | harness | -- | -- | pending |
| Split into instances, discovery and collection agree | harness | sizes by prefix only; `accbundle` and `accportgrp` not measured apart | -- | pending |
| `unix` format ignores `#` lines | -- | -- | pending | -- |
| A left-out instance raises RetrievalTest for itself only | -- | -- | -- | pending |
| 6.3 MiB in one batch answer is accepted | -- | -- | -- | pending (largest fabric) |
| Collection finishes inside `configcollector.batchscript.timeout` | -- | queries alone took about 19 s on the largest fabric | -- | pending |
