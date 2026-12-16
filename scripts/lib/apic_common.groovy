//!/lib-groovy/v4
// Shared by discovery and collection: build/build.py puts this whole file in front of each body.
// Read only: one login, GETs one at a time, one logout.
import com.logicmonitor.mod.Snippets
import com.santaba.agent.groovy.utils.GroovyScriptHelper as GSH
import groovy.json.JsonOutput
import java.security.MessageDigest

APIC_MODULE = 'Cisco_APIC_Config v1.0.0'
APIC_QUERY = 'query-target=subtree&rsp-prop-include=config-only'
APIC_MAX_BYTES = 2936012                 // 2.8 MiB; LogicMonitor refuses a config over 3 MiB
APIC_LOGIN_TRIES = 4                     // only for HTTP 503, the APIC's login throttle
APIC_CACHE_MS = 30L * 24 * 3600 * 1000   // how long a learned controller list is kept

// The split, by the fixed prefix of the top-level object's name (BD-Web -> BD). These ids are
// part of every wildvalue: changing one orphans the history of that instance everywhere.
APIC_TENANT_TYPES = [
    [id: 'l3outs', label: 'L3Outs', prefixes: ['out', 'l2out']],
    [id: 'routing', label: 'Routing', prefixes: ['subj', 'prof', 'attr']],
    [id: 'apps', label: 'Apps and EPGs', prefixes: ['ap']],
    [id: 'networks', label: 'Networks', prefixes: ['BD', 'ctx']],
    [id: 'contracts', label: 'Contracts', prefixes: ['brc', 'flt', 'oobbrc', 'taboo', 'cif']],
    [id: 'other', label: 'Other', prefixes: []],
]
APIC_FIXED = [
    [id: 'infra-bundles', label: 'Access policies: port channel and vPC groups'],
    [id: 'infra-accessports', label: 'Access policies: access port groups'],
    [id: 'infra-profiles', label: 'Access policies: interface and switch profiles'],
    [id: 'infra-other', label: 'Access policies: other'],
    [id: 'fabric', label: 'Fabric policies'],
    [id: 'aaa', label: 'Users and security'],
]
APIC_INFRA_PROFILES = ['accportprof', 'nprof', 'spaccportprof', 'spprof']

def apicProp = { String key, String fallback = null ->
    def value = hostProps.get(key)
    value != null && value.toString().trim() ? value.toString().trim() : fallback
}

def apicList = { String key -> (apicProp(key) ?: '').split(',').collect { it.trim() }.findAll() }

def apicPattern = { String key, String text ->
    try {
        java.util.regex.Pattern.compile(text)
    } catch (java.util.regex.PatternSyntaxException e) {
        throw new IllegalArgumentException("property ${key} is not a valid regular expression: ${e.description}")
    }
}

// One line on stderr, without the password or the session.
def apicWarn = { String text ->
    String safe = text.replaceAll(/APIC-Cookie=[^\s"]*/, 'APIC-Cookie=***')
    String pass = apicProp('apic.api.pass')
    if (pass) { safe = safe.replace(pass, '***') }
    System.err.println('Cisco_APIC_Config: ' + safe.replaceAll(/\s+/, ' ').take(500))
}

def apicFabric = { ->
    String shown = apicProp('system.displayname', apicProp('system.hostname'))
    def found = apicPattern('apic.config.fabric.regex', apicProp('apic.config.fabric.regex', '(?i)^(.+?)[-_.]?apic'))
        .matcher(shown)
    apicProp('apic.config.fabric') ?: (found.find() && found.groupCount() ? found.group(1) : shown)
}

// The Collector's ScriptCache, or null where it is not available: failover then knows only
// system.hostname and apic.config.hosts.
def apicCache = { ->
    try {
        this.class.classLoader.loadClass('com.santaba.agent.util.script.ScriptCache').getCache()
    } catch (Throwable ignored) {
        null
    }
}

// Log in to the first controller that answers. Only a connection problem moves on to the next:
// a rejected login is never repeated, because three controllers an hour could lock the account.
def apicLogin = { ->
    String host = apicProp('system.hostname'), user = apicProp('apic.api.user'), pass = apicProp('apic.api.pass')
    if (!host || !user || !pass) {
        throw new IllegalStateException('system.hostname, apic.api.user and apic.api.pass must be set')
    }
    def snippet = GSH.getInstance(GroovySystem.version)
        .getScript('Snippets', Snippets.getLoader()).withBinding(getBinding()).load('cisco.apic', '0')
    String cacheKey = 'Cisco_APIC_Config.controllers.' + host
    def hosts = apicList('apic.config.hosts') ?:
        [host] + (apicCache()?.get(cacheKey) ?: '').split(',').findAll { it && it != host }
    String login = JsonOutput.toJson([aaaUser: [attributes: [name: user, pwd: pass]]])
    def problems = []
    for (String address : hosts) {
        String base = "https://${address}:${apicProp('apic.api.port', '443')}"
        for (int attempt = 1; ; attempt++) {
            try {
                def cookie = snippet.getCookie(base + '/api/aaaLogin.json', login)
                if (!cookie || cookie.toString().length() <= 'APIC-Cookie='.length()) {
                    throw new IllegalStateException('no token in the answer')
                }
                return [snippet: snippet, base: base, address: address, cookie: cookie.toString(), cacheKey: cacheKey]
            } catch (Exception e) {
                String why = e.message ?: e.class.simpleName
                if (why =~ /\b503\b/ && attempt < APIC_LOGIN_TRIES) { sleep(1000L * attempt); continue }
                if (e instanceof IOException && !(why =~ /\b40[0-9]\b/)) {
                    problems << "${address}: ${why}"
                    break
                }
                throw new IllegalStateException("login to ${address} failed: ${why}")
            }
        }
    }
    throw new IllegalStateException('login failed, no controller reachable: ' + problems.join('; '))
}

// A GET that either returns every object, as [type, dn, attrs], or throws.
def apicGet = { Map session, String path ->
    def answer = session.snippet.getData(session.base + path, session.cookie)
    def data = answer instanceof Map ? answer.imdata : null
    if (!(data instanceof List) || data.isEmpty()) {
        throw new IllegalStateException('empty answer from the APIC')
    }
    if (data[0].error) { throw new IllegalStateException("APIC error: ${data[0].error.attributes?.text}") }
    if (answer.totalCount.toString() != data.size().toString()) {
        throw new IllegalStateException("incomplete answer: totalCount ${answer.totalCount}, received ${data.size()}")
    }
    data.collect { node ->
        def entry = node.entrySet().iterator().next()
        def attrs = entry.value.attributes ?: [:]
        if (!attrs.dn) { throw new IllegalStateException("${entry.key} object without a dn") }
        [type: entry.key, dn: attrs.dn.toString(), attrs: attrs]
    }
}

// Proves this is an APIC (a leaf or spine answers the same API) and learns the failover addresses.
def apicControllers = { Map session ->
    def found
    try {
        found = apicGet(session, '/api/class/topSystem.json?query-target-filter=eq(topSystem.role,%22controller%22)')
    } catch (IllegalStateException e) {
        throw new IllegalStateException("${session.address} reports no controller, is it an APIC? ${e.message}")
    }
    def addresses = found*.attrs.collect { a ->
        [a.oobMgmtAddr, a.inbMgmtAddr].find { it && it != '0.0.0.0' }
    }.findAll().sort()
    if (addresses) { apicCache()?.set(session.cacheKey, addresses.join(','), APIC_CACHE_MS) }
    session.version = found*.attrs*.version.findAll().min() ?: 'unknown version'
}

// The tenants to collect, as [name, id]. The id is the name folded to safe characters; a name that
// folding changed gets a hash of the original, so a.b and a:b stay two tenants.
def apicTenants = { Map session ->
    def include = apicPattern('apic.config.tenant.include', apicProp('apic.config.tenant.include', '.*'))
    def exclude = apicProp('apic.config.tenant.exclude') ?
        apicPattern('apic.config.tenant.exclude', apicProp('apic.config.tenant.exclude')) : null
    def found
    try {
        found = apicGet(session, '/api/node/class/fvTenant.json')
    } catch (IllegalStateException e) {
        throw new IllegalStateException("tenant list (fvTenant): ${e.message}")
    }
    found.collect { it.dn.substring('uni/tn-'.length()) }.sort()
        .findAll { include.matcher(it).matches() && !exclude?.matcher(it)?.matches() }
        .collect { String name ->
            String safe = name.replaceAll(/[^A-Za-z0-9_-]/, '_')
            if (safe != name) {
                safe += '_' + MessageDigest.getInstance('SHA-256').digest(name.getBytes('UTF-8')).encodeHex().toString().take(6)
            }
            [name: name, id: safe]
        }
}

// Run work with a session, print what it returns, log out. Exits 2 and prints nothing on failure.
def apicRun = { Closure work ->
    def session = null
    try {
        session = apicLogin()
        apicControllers(session)
        println(work(session))
        return 0
    } catch (Throwable e) {
        apicWarn(e.message ?: e.class.name)
        return 2
    } finally {
        if (session) {
            try {
                session.snippet.logoutSession(session.base + '/api/aaaLogout.json', session.cookie)
            } catch (Throwable ignored) {
                // The session expires by itself after ten minutes.
            }
        }
    }
}
