package com.example.islandfusion

object RelayPolicy {
    private val blocked = setOf("com.android.systemui", "com.xiaomi.xmsf", "com.xiaomi.xmsfkeeper", "android")
    private val sensitive = Regex("验证码|校验码|动态口令|一次性密码|verification code|one[ -]time (password|code|passcode)|\\botp\\b|\\b2fa\\b|\\bpasscode\\b", RegexOption.IGNORE_CASE)
    fun validPackage(pkg: String, self: String): Boolean =
        pkg != self && pkg !in blocked && pkg.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
    fun sensitiveText(text: String): Boolean = sensitive.containsMatchIn(text)
    fun clean(text: String, max: Int): String = text.replace(Regex("\\s+"), " ").trim().take(max)
    fun progress(max: Int, value: Int, indeterminate: Boolean): Int? =
        if (max <= 0 || indeterminate) null else ((value.toLong() * 100 / max).coerceIn(0L, 100L)).toInt()
}

// Single global rate limit, plus short-lived deduplication by original notification key.
class RelayGate(private val interval: Long = 15_000L, private val ttl: Long = 300_000L) {
    private var last: Long? = null
    private val seen = LinkedHashMap<String, Pair<String, Long>>()
    fun accept(key: String, fingerprint: String, now: Long): Boolean {
        seen.entries.removeAll { now - it.value.second >= ttl }
        if (seen[key]?.first == fingerprint) return false
        if (last?.let { now - it < interval } == true) return false
        if (seen.size >= 128) seen.remove(seen.keys.first())
        seen[key] = fingerprint to now
        last = now
        return true
    }
    fun remove(key: String) { seen.remove(key) }
}
