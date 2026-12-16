// Runs an assembled script from dist/scripts/ the way a Collector does, and keeps the PASS / FAILED
// tally. On the classpath through `groovy -cp tests:tests/stubs`.

import org.codehaus.groovy.runtime.InvokerHelper

// The Collector's hostProps is a ParamMap: get, not a java.util.Map.
class Props {
    private final Map values = [:]
    Props(Map initial) { values.putAll(initial) }
    def get(String key) { values[key] }
    def get(String key, fallback) { values[key] ?: fallback }
}

class ApicTestSupport {
    int failures = 0
    private final Map<String, Class> compiled = [:]

    void check(String name, boolean ok, Object detail = '') {
        println((ok ? 'PASS    ' : 'FAILED  ') + name +
            (ok || !detail ? '' : '\n        ' + String.valueOf(detail).take(1500).replace('\n', '\n        ')))
        if (!ok) { failures++ }
    }

    void same(String name, actual, expected) {
        check(name, actual == expected, "expected ${expected}\nactual   ${actual}")
    }

    Map run(String script, Map props) {
        def type = compiled.computeIfAbsent(script) {
            new GroovyShell(this.class.classLoader).parse(new File('dist/scripts/' + script)).class
        }
        def out = new StringWriter()
        def err = new ByteArrayOutputStream()
        def savedErr = System.err
        System.setErr(new PrintStream(err, true, 'UTF-8'))
        def exit
        try {
            exit = InvokerHelper.createScript(type,
                new Binding([hostProps: new Props(props), out: new PrintWriter(out, true)])).run()
        } finally {
            System.setErr(savedErr)
        }
        [exit: exit, out: out.toString(), err: err.toString('UTF-8')]
    }

    int finish() {
        println(failures ? "\n${failures} FAILED" : '\nALL PASSED')
        failures ? 1 : 0
    }
}
