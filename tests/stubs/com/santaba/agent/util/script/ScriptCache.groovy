package com.santaba.agent.util.script

// Test stub of the Collector's ScriptCache: string values, shared by every run.
class ScriptCache {
    static final ScriptCache CACHE = new ScriptCache()
    static Map<String, String> values = [:]
    static ScriptCache getCache() { CACHE }
    String get(String key) { values[key] }
    void set(String key, String value, long expireInMs) { values[key] = value }
    void remove(String key) { values.remove(key) }
}
