// The whole test suite: both assembled scripts against a fake cisco.apic. Read the FAILED lines.

import com.logicmonitor.mod.FakeApic
import com.santaba.agent.util.script.ScriptCache
import groovy.json.JsonSlurper

def t = new ApicTestSupport()
def AD = 'Cisco_APIC_Config.ad.groovy', COLLECT = 'Cisco_APIC_Config.collect.groovy'
def PROPS = ['system.hostname': 'apic1.example.net', 'system.displayname': 'FabAapic001',
             'apic.api.user': 'svc-lm', 'apic.api.pass': 'PASSVALUE']
def refuse = { -> throw new ConnectException('Connection refused') }
def apicError = { String code, String text -> { ->
    throw new Exception('{"totalCount":"1","imdata":[{"error":{"attributes":{"code":"' + code + '","text":"' + text + '"}}}]}')
} }

// One small fabric with at least one object for every instance.
def fabric = { ->
    FakeApic.reset()
    ScriptCache.values.clear()
    FakeApic.controllers = (1..3).collect {
        [dn: "topology/pod-1/node-${it}/sys".toString(), role: 'controller', version: '6.0(8f)',
         oobMgmtAddr: "192.0.2.1${it}".toString(), inbMgmtAddr: '0.0.0.0'] }
    FakeApic.trees = [
        'uni/tn-common': [
            ['fvTenant', 'uni/tn-common', [name: 'common', descr: '']],
            ['fvBD', 'uni/tn-common/BD-Web', [name: 'Web', unicastRoute: 'yes', arpFlood: 'yes']],
            ['fvSubnet', 'uni/tn-common/BD-Web/subnet-[198.51.100.1/24]', [ip: '198.51.100.1/24', scope: 'public']],
            ['fvCtx', 'uni/tn-common/ctx-Prod', [name: 'Prod', pcEnfPref: 'enforced']],
            ['fvAp', 'uni/tn-common/ap-Shop', [name: 'Shop']],
            ['fvAEPg', 'uni/tn-common/ap-Shop/epg-Web', [name: 'Web', descr: 'front end "blue"\nline 2 \\ end']],
            ['vzBrCP', 'uni/tn-common/brc-Web', [name: 'Web']],
            ['vzFilter', 'uni/tn-common/flt-Http', [name: 'Http']],
            ['vzOOBBrCP', 'uni/tn-common/oobbrc-Mgmt', [name: 'Mgmt']],
            ['vzTaboo', 'uni/tn-common/taboo-No', [name: 'No']],
            ['vzCPIf', 'uni/tn-common/cif-Imp', [name: 'Imp']],
            ['l3extOut', 'uni/tn-common/out-Core', [name: 'Core']],
            ['bgpRtSummPol', 'uni/tn-common/out-Core/bgprtsum-x', [name: 'x']],
            ['l2extOut', 'uni/tn-common/l2out-Old', [name: 'Old']],
            ['rtctrlProfile', 'uni/tn-common/prof-Out', [name: 'Out']],
            ['rtctrlSubjP', 'uni/tn-common/subj-Nets', [name: 'Nets']],
            ['rtctrlAttrP', 'uni/tn-common/attr-Set', [name: 'Set']],
            ['monEPGPol', 'uni/tn-common/monepg-default', [name: 'default']],
            ['statsColl', 'uni/tn-common/monepg-default/coll-5min', [granularity: '5min']],
        ],
        'uni/tn-mgmt': [['fvTenant', 'uni/tn-mgmt', [name: 'mgmt']]],
        'uni/infra': [
            ['infraInfra', 'uni/infra', [name: '']],
            ['infraFuncP', 'uni/infra/funcprof', [name: 'default']],
            ['infraAccBndlGrp', 'uni/infra/funcprof/accbundle-Vpc1', [name: 'Vpc1']],
            ['infraAccPortGrp', 'uni/infra/funcprof/accportgrp-Srv', [name: 'Srv']],
            ['infraBrkoutPortGrp', 'uni/infra/funcprof/brkoutportgrp-B', [name: 'B']],
            ['infraAccPortP', 'uni/infra/accportprof-L101', [name: 'L101']],
            ['infraNodeP', 'uni/infra/nprof-L101', [name: 'L101']],
            ['infraSpAccPortP', 'uni/infra/spaccportprof-S201', [name: 'S201']],
            ['infraSpineP', 'uni/infra/spprof-S201', [name: 'S201']],
            ['fvnsVlanInstP', 'uni/infra/vlanns-[Pool]-static', [name: 'Pool', allocMode: 'static']],
        ],
        'uni/fabric': [['fabricInst', 'uni/fabric', [:]],
                       ['commCipher', 'uni/fabric/comm-default/https/cph-X', [id: 'X', state: 'enabled']]],
        'uni/userext': [['aaaUserEp', 'uni/userext', [pwdStrengthCheck: 'yes']],
                        ['aaaUser', 'uni/userext/user-admin', [name: 'admin']],
                        ['aaaKafkaSubscription', 'uni/userext/kafkaext/kafkaSubID-subid_vision',
                         [descr: 'kafka health check at timestamp 1797534128', subExpirySecs: '90000']],
                        ['aaaKafkaSubscription', 'uni/userext/kafkaext/kafkaSubID-subid_ops',
                         [descr: 'set by hand', subExpirySecs: '90000']]],
    ]
}
def configs = { Map r -> r.out.trim() ? new JsonSlurper().parseText(r.out).data.collectEntries { k, v -> [k, v.configuration] } : [:] }
def body = { String text -> (text ?: '').readLines().findAll { !it.startsWith('#') } }
def instances = { Map r -> r.out.readLines().findAll { it.trim() }.collect { it.split('##')[0] } }
def TENANT_TYPES = ['l3outs', 'routing', 'apps', 'networks', 'contracts', 'other']
def FIXED = ['infra-bundles', 'infra-accessports', 'infra-profiles', 'infra-other', 'fabric', 'aaa']
def expectedIds = (['common', 'mgmt'].collectMany { n -> TENANT_TYPES.collect { "tenant-${n}-${it}".toString() } } + FIXED) as Set

println '--- discovery'
fabric()
def r = t.run(AD, PROPS)
t.same('discovery exits 0', r.exit, 0)
t.same('every tenant gets all six types, plus the fixed instances', instances(r) as Set, expectedIds)
t.check('discovery lines have wildvalue, name, description and properties',
    r.out.readLines().findAll { it }.every { it ==~ /[A-Za-z0-9_-]+##[^#]+##[^#]+####auto\.[^#]+/ }, r.out)
t.check('a tenant instance carries its tenant, type and fabric',
    r.out.readLines().any { it.startsWith('tenant-common-l3outs##') && it.contains('auto.apic.tenant.name=common') &&
        it.contains('auto.apic.config.type=l3outs') && it.contains('auto.apic.fabric=FabA') }, r.out)
t.same('discovery logs in once and out once', [FakeApic.logins().size(), FakeApic.logouts()], [1, 1])
t.check('discovery reads no configuration', !FakeApic.log.any { it.contains('/api/mo/') }, FakeApic.log)

FakeApic.trees = FakeApic.trees + ['uni/tn-a.b': [], 'uni/tn-a:b': [], 'uni/tn-a_b': []]
def folded = instances(t.run(AD, PROPS))
t.same('tenant names that fold alike stay distinct', folded.findAll { it.startsWith('tenant-a_b') }.unique().size(), 18)
t.check('a plain tenant name is used unchanged', folded.contains('tenant-a_b-apps'), folded)
t.check('every wildvalue is safe', folded.every { it ==~ /[A-Za-z0-9_-]+/ }, folded)

fabric()
t.same('include keeps only matching tenants',
    instances(t.run(AD, PROPS + ['apic.config.tenant.include': 'com.*'])).findAll { it.startsWith('tenant-') }.size(), 6)
t.same('exclude drops matching tenants',
    instances(t.run(AD, PROPS + ['apic.config.tenant.exclude': 'mgmt|infra'])).findAll { it.startsWith('tenant-mgmt') }, [])

println '--- discovery failures print nothing and exit non-zero'
def fails = { String name, String script, Map props, String mention ->
    def x = t.run(script, props)
    t.check(name, x.exit != 0 && !x.out.trim() && x.err.contains(mention), "exit=${x.exit}\nout=${x.out.take(300)}\nerr=${x.err}")
    x
}
fabric(); fails('no credentials', AD, PROPS - ['apic.api.pass': 'PASSVALUE'], 'apic.api.pass')
fabric(); fails('a bad include pattern', AD, PROPS + ['apic.config.tenant.include': '('], 'apic.config.tenant.include')
fabric(); FakeApic.dataAnswer['fvTenant'] = { -> [totalCount: '0', imdata: []] }
fails('an empty tenant list', AD, PROPS, 'fvTenant')
fabric(); FakeApic.dataAnswer['fvTenant'] = { -> [totalCount: '9', imdata: [[fvTenant: [attributes: [dn: 'uni/tn-common', name: 'common']]]]] }
fails('a tenant list cut short', AD, PROPS, 'totalCount')
fabric(); FakeApic.dataAnswer['fvTenant'] = apicError('403', 'Token was invalid')
fails('a refused tenant query', AD, PROPS, 'Token was invalid')
t.same('a failed run still logs out', FakeApic.logouts(), 1)
fabric(); FakeApic.controllers = []
fails('an address that reports no controllers (a leaf)', AD, PROPS, 'controller')

println '--- collection'
fabric()
r = t.run(COLLECT, PROPS)
def got = configs(r)
t.same('collection exits 0', r.exit, 0)
t.same('collection covers exactly the discovered instances', got.keySet() as Set, expectedIds)
t.same('nothing on stderr after a good run', r.err, '')
t.same('one login, one logout, one query per tree',
    [FakeApic.logins().size(), FakeApic.logouts(), FakeApic.log.count { it.contains('/api/mo/') } as int], [1, 1, 5])
t.same('networks: relative names, sorted lines and attributes, empty values dropped', body(got['tenant-common-networks']), [
    'BD-Web [fvBD] arpFlood=yes name=Web unicastRoute=yes',
    'BD-Web/subnet-[198.51.100.1/24] [fvSubnet] ip=198.51.100.1/24 scope=public',
    'ctx-Prod [fvCtx] name=Prod pcEnfPref=enforced'])
t.same('spaces, quotes, backslashes and line breaks stay on one line', body(got['tenant-common-apps'])[1],
    'ap-Shop/epg-Web [fvAEPg] descr="front end \\"blue\\"\\nline 2 \\\\ end" name=Web')
def classesOf = { String id -> body(got[id]).collect { (it =~ / \[(\w+)\]/)[0][1] } as Set }
t.same('l3outs', classesOf('tenant-common-l3outs'), ['l3extOut', 'bgpRtSummPol', 'l2extOut'] as Set)
t.same('routing', classesOf('tenant-common-routing'), ['rtctrlProfile', 'rtctrlSubjP', 'rtctrlAttrP'] as Set)
t.same('contracts', classesOf('tenant-common-contracts'), ['vzBrCP', 'vzFilter', 'vzOOBBrCP', 'vzTaboo', 'vzCPIf'] as Set)
t.same('other: the tenant itself and unlisted types', classesOf('tenant-common-other'), ['fvTenant', 'monEPGPol', 'statsColl'] as Set)
t.same('infra bundles', classesOf('infra-bundles'), ['infraAccBndlGrp'] as Set)
t.same('infra access ports', classesOf('infra-accessports'), ['infraAccPortGrp'] as Set)
t.same('infra profiles', classesOf('infra-profiles'), ['infraAccPortP', 'infraNodeP', 'infraSpAccPortP', 'infraSpineP'] as Set)
t.same('infra other', classesOf('infra-other'), ['infraInfra', 'infraFuncP', 'infraBrkoutPortGrp', 'fvnsVlanInstP'] as Set)
t.same('a cipher state is kept', body(got['fabric'])[1], 'comm-default/https/cph-X [commCipher] id=X state=enabled')
t.same('every object lands in exactly one instance',
    got.values().sum(0) { text -> body(text).count { it != '(no objects)' } } as int, FakeApic.trees.values()*.size().sum())
t.same('a type with no objects says so', body(got['tenant-mgmt-contracts']), ['(no objects)'])
t.check('the header names the fabric, the root and the APIC version',
    ['FabA', 'uni/tn-common', '6.0(8f)'].every { got['tenant-common-apps'].readLines()[0].contains(it) }, got['tenant-common-apps'])

FakeApic.shuffle = true
t.same('a shuffled answer gives identical text', configs(t.run(COLLECT, PROPS)), got)
sleep 1100
t.same('a later run gives identical text, header included', configs(t.run(COLLECT, PROPS)), got)

fabric()
FakeApic.trees['uni/tn-common'][1][2].arpFlood = 'no'
def after = configs(t.run(COLLECT, PROPS))
t.same('one change touches one instance', after.findAll { k, v -> got[k] != v }.keySet() as List, ['tenant-common-networks'])
t.same('one change touches one line',
    (body(after['tenant-common-networks']) - body(got['tenant-common-networks'])).size(), 1)

fabric()
FakeApic.trees['uni/userext'][2][2].descr = 'kafka health check at timestamp 1797537759'
t.same('a Kafka subscriber\'s health-check timestamp is not a change', configs(t.run(COLLECT, PROPS)), got)
t.same('the subscription is kept without its stamp; a real description stays', body(got['aaa']).findAll { it.contains('kafka') }, [
    'kafkaext/kafkaSubID-subid_ops [aaaKafkaSubscription] descr="set by hand" subExpirySecs=90000',
    'kafkaext/kafkaSubID-subid_vision [aaaKafkaSubscription] subExpirySecs=90000'])

fabric()
def ignored = configs(t.run(COLLECT, PROPS + ['apic.config.ignore.attrs': 'scope, arpFlood', 'apic.config.ignore.classes': 'fvC.*']))
t.same('ignored attributes and classes are left out', body(ignored['tenant-common-networks']), [
    'BD-Web [fvBD] name=Web unicastRoute=yes', 'BD-Web/subnet-[198.51.100.1/24] [fvSubnet] ip=198.51.100.1/24'])

println '--- collection failures never store a partial config'
def MGMT = ~/tenant-mgmt-.*/
def omits = { String name, Closure answer, String mention ->
    fabric(); FakeApic.dataAnswer['uni/tn-mgmt'] = answer
    def x = t.run(COLLECT, PROPS), c = configs(x)
    t.check(name, x.exit == 0 && c.size() == 12 && !c.keySet().any { it ==~ MGMT } && x.err.contains('uni/tn-mgmt') &&
        x.err.contains(mention), "exit=${x.exit} ids=${c.keySet()}\nerr=${x.err}")
}
def root = [fvTenant: [attributes: [dn: 'uni/tn-mgmt', name: 'mgmt']]]
omits('a refused query leaves out only that tenant', apicError('400', 'Result dataset is too big'), 'Result dataset is too big')
omits('an empty answer is a failure', { -> [totalCount: '0', imdata: []] }, 'empty')
omits('a null answer is a failure', { -> null }, 'empty')
omits('a truncated answer is a failure', { -> [totalCount: '2', imdata: [root]] }, 'totalCount')
omits('an error object is a failure', { -> [totalCount: '1', imdata: [[error: [attributes: [code: '1', text: 'boom']]]]] }, 'boom')
omits('an object without a dn is a failure', { -> [totalCount: '2', imdata: [root, [fvBD: [attributes: [name: 'x']]]]] }, 'dn')
omits('an answer without the tenant itself is a failure',
    { -> [totalCount: '1', imdata: [[fvBD: [attributes: [dn: 'uni/tn-mgmt/BD-x']]]]] }, 'itself')

fabric(); FakeApic.dataAnswer['uni/infra'] = { -> throw new SocketTimeoutException('Read timed out') }
r = t.run(COLLECT, PROPS)
t.check('a timeout leaves out that tree and keeps the rest',
    r.exit == 0 && !configs(r).keySet().any { it.startsWith('infra-') } && configs(r).containsKey('aaa') && r.err.contains('timed out'), r.err)
fabric(); FakeApic.dataAnswer['uni/infra'] = refuse
r = t.run(COLLECT, PROPS)
t.check('a lost connection stops the run instead of trying every tree',
    !FakeApic.log.any { it.contains('uni/userext') } && r.err.contains('refused'), FakeApic.log)
fabric(); FakeApic.dataAnswer['/api/mo/'] = apicError('403', 'Token was invalid')
fails('every tree failing exits non-zero', COLLECT, PROPS, 'Token was invalid')

fabric()
FakeApic.trees['uni/tn-common'] += (1..16000).collect { ['l3extSubnet', "uni/tn-common/out-Core/subnet-${it}".toString(), [descr: 'x' * 180]] }
r = t.run(COLLECT, PROPS)
t.check('an instance near 3 MiB is left out and named; the rest are kept',
    r.exit == 0 && configs(r).keySet() as Set == expectedIds - ['tenant-common-l3outs'] &&
        r.err.contains('tenant-common-l3outs') && r.err.contains('3 MiB'), r.err)

println '--- controllers and login'
fabric(); t.run(COLLECT, PROPS)
FakeApic.log.clear(); FakeApic.loginAnswer['apic1.example.net'] = refuse
r = t.run(COLLECT, PROPS)
t.same('an unreachable APIC fails over to a learned controller', [r.exit, FakeApic.logins()], [0, ['apic1.example.net', '192.0.2.11']])
t.same('failover does not change the text', configs(r), got)
fabric(); FakeApic.loginAnswer['apic1.example.net'] = refuse
fails('unreachable with nothing learned yet', COLLECT, PROPS, 'refused')
fabric(); t.run(COLLECT, PROPS + ['apic.config.hosts': '192.0.2.12, 192.0.2.13'])
t.same('apic.config.hosts replaces the address', FakeApic.logins(), ['192.0.2.12'])
[['an error', apicError('401', 'TACACS+ Server Authentication DENIED')],
 ['an IOException with 401', { -> throw new IOException('Server returned HTTP response code: 401') }],
 ['a cookie with no token', { -> 'APIC-Cookie=' }], ['null', { -> null }]].each { String shape, Closure answer ->
    fabric(); t.run(COLLECT, PROPS); FakeApic.log.clear()
    FakeApic.loginAnswer['apic1.example.net'] = answer
    fails("a rejected login (${shape})", COLLECT, PROPS, 'login')
    t.same("a rejected login (${shape}) is tried once only, so it cannot lock the account", FakeApic.logins().size(), 1)
}
fabric(); int tries = 0
FakeApic.loginAnswer['apic1.example.net'] = { -> if (++tries < 3) { throw new Exception('HTTP 503 Service Temporarily Unavailable') }; 'APIC-Cookie=TOKEN-apic1.example.net' }
t.same('a throttled login (503) is retried', [t.run(COLLECT, PROPS).exit, tries], [0, 3])
fabric(); FakeApic.dataAnswer['uni/tn-mgmt'] = { -> throw new Exception('PASSVALUE and APIC-Cookie=TOKEN-apic1.example.net') }
r = t.run(COLLECT, PROPS)
t.check('the password and the session never reach the log', r.err && !r.err.contains('PASSVALUE') && !r.err.contains('TOKEN-'), r.err)

println '--- fabric name'
[['FabAapic001', 'FabA'], ['UK1apic001', 'UK1'], ['fab-b-apic02', 'fab-b'], ['controller9', 'controller9']].each { String shown, String want ->
    fabric()
    t.check("${shown} is fabric ${want}", t.run(AD, PROPS + ['system.displayname': shown]).out.contains("auto.apic.fabric=${want}"))
}
fabric()
t.check('apic.config.fabric overrides it', t.run(AD, PROPS + ['apic.config.fabric': 'London 1']).out.contains('auto.apic.fabric=London+1'))

System.exit(t.finish())
