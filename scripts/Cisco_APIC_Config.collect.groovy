// Collection: one GET per tenant or policy tree, divided into instances, one sorted line per
// object. A tree that cannot be read in full is left out of the answer, never stored in part.

// The fixed prefix of one name in a relative dn: BD-Web/subnet-[..] -> BD.
def prefixOf = { String rel -> (rel =~ /^[A-Za-z0-9]*/)[0] }

def tenantPart = { String rel ->
    String prefix = prefixOf(rel)
    APIC_TENANT_TYPES.find { prefix in it.prefixes }?.id ?: 'other'
}

def infraPart = { String rel ->
    String prefix = prefixOf(rel)
    if (prefix in APIC_INFRA_PROFILES) { return 'infra-profiles' }
    String group = rel.startsWith('funcprof/') ? prefixOf(rel.substring('funcprof/'.length())) : ''
    group == 'accbundle' ? 'infra-bundles' : group == 'accportgrp' ? 'infra-accessports' : 'infra-other'
}

// Values the fabric rewrites by itself on a schedule, never a person: left out, or every poll would
// store a new version. Each is narrow, so a description someone typed is still a change.
def VOLATILE = [
    // A Kafka export subscriber (Nexus Dashboard) stamps its health check into the description hourly.
    [type: 'aaaKafkaSubscription', attr: 'descr', value: ~/kafka health check at timestamp \d+/],
]
def rewritten = { String type, String name, String value ->
    VOLATILE.any { it.type == type && it.attr == name && it.value.matcher(value).matches() }
}

def quoted = { String value ->
    if (!(value =~ /[\s"\\]/)) { return value }
    '"' + value.replace('\\', '\\\\').replace('"', '\\"').replace('\n', '\\n').replace('\r', '\\r').replace('\t', '\\t') + '"'
}

return apicRun { Map session ->
    def skipAttrs = (apicList('apic.config.ignore.attrs') + ['dn', 'rn']) as Set
    def skipClasses = apicList('apic.config.ignore.classes').collect { apicPattern('apic.config.ignore.classes', it) }
    String fabric = apicFabric()

    // Each tree: the object to read, the instances it fills, and which one an object belongs to.
    def trees = apicTenants(session).collect { tenant ->
        [dn: 'uni/tn-' + tenant.name, ids: APIC_TENANT_TYPES.collect { "tenant-${tenant.id}-${it.id}".toString() },
         idOf: { String rel -> "tenant-${tenant.id}-${tenantPart(rel)}".toString() }]
    }
    trees << [dn: 'uni/infra', ids: APIC_FIXED*.id.findAll { it.startsWith('infra-') }, idOf: infraPart]
    trees << [dn: 'uni/fabric', ids: ['fabric'], idOf: { String rel -> 'fabric' }]
    trees << [dn: 'uni/userext', ids: ['aaa'], idOf: { String rel -> 'aaa' }]

    def data = [:]
    for (Map tree : trees) {
        try {
            def objects = apicGet(session, "/api/mo/${tree.dn}.json?${APIC_QUERY}")
            if (!objects.any { it.dn == tree.dn }) { throw new IllegalStateException('the answer lacks the object itself') }
            def parts = tree.ids.collectEntries { [it, []] }
            objects.each { object ->
                if (skipClasses.any { it.matcher(object.type).matches() }) { return }
                String rel = object.dn.startsWith(tree.dn + '/') ? object.dn.substring(tree.dn.length() + 1) : ''
                def text = new StringBuilder(rel ?: '.').append(' [').append(object.type).append(']')
                object.attrs.keySet().sort().each { String name ->
                    String value = object.attrs[name] == null ? '' : object.attrs[name].toString()
                    if (value && !(name in skipAttrs) && !rewritten(object.type, name, value)) { text.append(' ').append(name).append('=').append(quoted(value)) }
                }
                parts[tree.idOf(rel)] << text.toString()
            }
            parts.each { String id, List lines ->
                // Nothing here may vary between runs (no time, no controller): an unchanged
                // fabric must give an identical file.
                String config = "# ${APIC_MODULE} | fabric ${fabric} | APIC ${session.version} | ${tree.dn} | ${lines.size()} objects\n" +
                    (lines ? lines.sort().join('\n') : '(no objects)') + '\n'
                int size = config.getBytes('UTF-8').length
                if (size > APIC_MAX_BYTES) {
                    apicWarn("${id} is ${size.intdiv(1024)} KiB, too close to LogicMonitor's 3 MiB limit: not collected")
                    return
                }
                data[id] = [configuration: config]
            }
        } catch (ConnectException | NoRouteToHostException | UnknownHostException e) {
            apicWarn("${tree.dn}: ${e.message}; connection lost, the rest of this run is skipped")
            break
        } catch (Exception e) {
            apicWarn("${tree.dn} not collected: ${e.message ?: e.class.name}")
        }
    }
    if (!data) { throw new IllegalStateException('nothing could be collected') }
    JsonOutput.toJson([data: data])
}
