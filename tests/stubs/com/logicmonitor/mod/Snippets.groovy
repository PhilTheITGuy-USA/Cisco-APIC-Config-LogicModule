package com.logicmonitor.mod

// Test stub of the Collector class: the loader serves the fake cisco.apic snippet.
class Snippets {
    static getLoader() { new Snippets() }
    def withBinding(binding) { this }
    def load(String name, String version) {
        if (name == 'cisco.apic') { return new FakeApic() }
        throw new IllegalArgumentException("no fake for snippet ${name}")
    }
}
