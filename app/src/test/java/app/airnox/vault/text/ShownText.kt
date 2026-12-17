package app.airnox.vault.text

object ShownText {
    /** A resource's text as Android shows it: whitespace runs collapsed, the backslash escapes resolved. */
    fun of(raw: String): String {
        val collapsed = raw.replace(Regex("""\s+"""), " ").trim()
        val out = StringBuilder()
        var i = 0
        while (i < collapsed.length) {
            val c = collapsed[i]
            if (c == '\\' && i + 1 < collapsed.length) {
                out.append(
                    when (val e = collapsed[i + 1]) {
                        'n' -> '\n'
                        't' -> '\t'
                        else -> e
                    },
                )
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}
