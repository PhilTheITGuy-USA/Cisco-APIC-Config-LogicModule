package com.logicmonitor.mod

import groovy.json.JsonOutput
import groovy.json.JsonSlurper

// LogicMonitor's cisco.apic snippet over an in-memory fabric. Its behaviour is what
// tools/apic_probe.txt saw on a real Collector (2026-12-16): getData throws java.lang.Exception
// holding the APIC's JSON on HTTP 400 and 403, ConnectException when refused, and returns an empty
// imdata for an object that does not exist. How getCookie reports a rejected login is NOT known;
// both plausible shapes are covered by loginAnswer.
class FakeApic {
    static Map<String, List> trees          // root dn -> [[class, dn, attributes], ...]
    static List controllers
    static Map<String, Closure> loginAnswer // host -> what getCookie does, instead of a cookie
    static Map<String, Closure> dataAnswer  // url fragment -> what getData does, instead of the data
    static List<String> log
    static boolean shuffle

    static void reset() {
        trees = [:]; controllers = []; loginAnswer = [:]; dataAnswer = [:]; log = []; shuffle = false
    }

    static List<String> logins() { log.findAll { it.startsWith('login ') }*.substring(6) }
    static int logouts() { log.count { it.startsWith('logout ') } as int }

    def getCookie(url, body) {
        def host = new URI(url.toString()).host
        log << 'login ' + host
        assert url.toString().endsWith('/api/aaaLogin.json')
        if (loginAnswer[host]) { return loginAnswer[host].call() }
        def sent = new JsonSlurper().parseText(body.toString()).aaaUser.attributes
        assert sent.keySet() == ['name', 'pwd'] as Set
        'APIC-Cookie=TOKEN-' + host
    }

    def getData(url, cookie) {
        String u = url.toString()
        assert cookie.toString() == 'APIC-Cookie=TOKEN-' + new URI(u.replaceAll(/[\[\]]/, '_')).host
        log << 'get ' + u.replaceFirst(/^https:\/\/[^\/]+/, '')
        def special = dataAnswer.find { u.contains(it.key) }
        if (special) { return special.value.call() }
        List objects
        if (u.contains('/class/topSystem.json')) {
            objects = controllers.collect { ['topSystem', it.dn, it] }
        } else if (u.contains('/class/fvTenant.json')) {
            objects = trees.keySet().findAll { it.startsWith('uni/tn-') }
                .collect { ['fvTenant', it, [name: it.substring(7)]] }
        } else {
            def m = u =~ /\/api\/mo\/(.+)\.json\?query-target=subtree&rsp-prop-include=config-only$/
            assert m.find(): "unexpected query ${u}"
            objects = trees[m.group(1)] ?: []
        }
        if (shuffle) { objects = objects.shuffled() }
        def answer = [totalCount: objects.size().toString(),
                      imdata: objects.collect { [(it[0]): [attributes: [dn: it[1]] + it[2]]] }]
        new JsonSlurper().parseText(JsonOutput.toJson(answer))   // the parser's own types, as in life
    }

    def logoutSession(url, cookie) {
        log << 'logout ' + new URI(url.toString()).host
        'ok'
    }
}
