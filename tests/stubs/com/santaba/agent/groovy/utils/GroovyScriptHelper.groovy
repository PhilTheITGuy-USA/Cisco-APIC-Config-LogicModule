package com.santaba.agent.groovy.utils

// Test stub of the Collector class: getScript("Snippets", loader) hands back the snippet loader.
class GroovyScriptHelper {
    static GroovyScriptHelper getInstance(version) { new GroovyScriptHelper() }
    def getScript(String name, loader) { loader }
}
