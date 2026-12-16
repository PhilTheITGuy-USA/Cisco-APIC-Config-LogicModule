# Cisco APIC ConfigSource for LogicMonitor

`Cisco_APIC_Config` collects the configuration of a Cisco ACI fabric from the APIC REST API once an
hour and alerts on every change. It is read only: one login, one query at a time, one logout.

## Requirements

- LogicMonitor's Cisco APIC package, or at least its `addCategory_Cisco_APIC` PropertySource, which
  gives a resource the `CiscoAPIC` category.
- `apic.api.user` and `apic.api.pass` on the APIC resource, for an APIC user with the read-only role.
  `apic.api.port` is optional (443).
- A Collector at 35.003 or later that can reach the APIC over HTTPS.

## Install

1. Download `dist/Cisco_APIC_Config.json`. (After changing the source, `python build/build.py`
   rebuilds it.)
2. In the portal: Modules > My Module Toolbox > Add, and import that file. Nothing is collected yet.
3. On **one** APIC in **one** fabric, set the property `apic.config.collect` to `true`. Set it on the
   resource itself, never on a group: groups can also hold leaf, spine and CIMC resources, and every
   controller of a fabric holds the same configuration.
4. Check the first fabric (below) before adding the others.

## What you get

| Instances | Contents |
| --- | --- |
| Six per tenant | L3Outs; Routing (route maps, match and set rules); Apps and EPGs; Networks (bridge domains, subnets, VRFs); Contracts; Other |
| Four for access policies | Port channel and vPC groups; access port groups; interface and switch profiles; other |
| Two for the fabric | Fabric policies; users and security |

Each file has one line per object: its name, its class, and the settings that have a value.

```
BD-Web [fvBD] arpFlood=yes name=Web unicastRoute=yes
BD-Web/subnet-[198.51.100.1/24] [fvSubnet] ip=198.51.100.1/24 scope=public
```

Every instance exists from the start, with `(no objects)` if the type is unused, so the first object
of a type shows as a change.

## Alerts

- **ConfigChange** (warning): anything changed. Clears when acknowledged or after 24 hours.
- **RetrievalTest** (warning): a configuration could not be collected twice in a row.

## Optional properties

| Property | Purpose |
| --- | --- |
| `apic.config.hosts` | Comma-separated controller addresses to use instead of the resource's own |
| `apic.config.tenant.include`, `apic.config.tenant.exclude` | Regular expressions that match the whole tenant name |
| `apic.config.ignore.attrs` | Comma-separated settings to leave out |
| `apic.config.ignore.classes` | Comma-separated regular expressions of classes to leave out |
| `apic.config.fabric` | The fabric's name. By default, the part of the display name before `apic` |
| `apic.config.fabric.regex` | Another way to take it from the display name: the first group |

## If something fails

- **The APIC is unreachable:** the run uses another controller, learned from an earlier run.
- **The login is rejected:** it is tried once and not repeated elsewhere, so it cannot lock the account.
- **One tenant or policy tree cannot be read in full:** it is left out of that run and the others are
  kept. A partial configuration is never stored.
- **A file passes 2.8 MiB:** it is not collected. LogicMonitor's limit is 3 MiB.
- **A tenant is deleted:** its instances stop collecting, and go after 30 days.

Anyone who can view configurations in the portal can read these, including user names and addresses.

## First check on a real fabric

1. Run Active Discovery: 6 instances for the fabric, plus 6 for every tenant. A fabric with only the
   three built-in tenants has 24.
2. Poll Now on a few instances: the text is complete and readable.
3. Leave it for two hourly polls with no change on the fabric: no alert and no new version.
4. Change one description: one alert, and a difference of one line.
5. Do the same on the **largest** fabric next. It sends about 6.3 MiB in one run, and whether
   LogicMonitor limits the total is not known.
