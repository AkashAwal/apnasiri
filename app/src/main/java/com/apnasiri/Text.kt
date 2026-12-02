package com.apnasiri

/** Small text helpers for fuzzy matching (speech recognition often mishears words). */
object Text {
    /** Lowercase letters and digits only, so "Kotak 811" == "kotak811". */
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1); cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    /** 0.0 (unrelated) to 1.0 (same), ignoring spaces, case and punctuation. */
    fun similarity(a: String, b: String): Double {
        val x = norm(a); val y = norm(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0
        if (y.startsWith(x) || x.startsWith(y)) return 0.85
        if (y.contains(x) || x.contains(y)) return 0.7
        return maxOf(0.0, 1.0 - editDistance(x, y).toDouble() / maxOf(x.length, y.length))
    }
}
