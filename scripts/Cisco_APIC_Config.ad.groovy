// Active Discovery: six instances per tenant and six for the fabric, always the same set, so the
// first object of a type shows as a change instead of starting a new history.
return apicRun { Map session ->
    String fabric = apicFabric()
    def line = { String id, String name, String description, Map props ->
        def text = (props + ['apic.fabric': fabric]).collect { k, v ->
            "auto.${k}=" + URLEncoder.encode(v.toString(), 'UTF-8') }.join('&')
        "${id}##${name.replace('#', '_')}##${description.replace('#', '_')}####${text}"
    }
    def lines = apicTenants(session).collectMany { tenant ->
        APIC_TENANT_TYPES.collect { type ->
            line("tenant-${tenant.id}-${type.id}", "Tenant ${tenant.name}: ${type.label}",
                "${type.label} of tenant ${tenant.name} in fabric ${fabric}",
                ['apic.tenant.name': tenant.name, 'apic.config.type': type.id])
        }
    }
    lines += APIC_FIXED.collect { fixed ->
        line(fixed.id, fixed.label, "${fixed.label} in fabric ${fabric}", ['apic.config.type': fixed.id])
    }
    lines.join('\n')
}
