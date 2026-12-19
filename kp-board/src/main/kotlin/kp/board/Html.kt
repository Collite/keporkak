package kp.board

/**
 * The one place a text meets the page (T5; contracts.md §13 "For S4.4"): every value from the log, the project and a fact
 * goes through [text] where it is written — as an element's text or as an attribute's value, always between double
 * quotes. Nothing a seat wrote is markup.
 */
object Html {
    /**
     * [value] as the text of an element or of a double-quoted attribute: `&`, `<`, `>`, `"` and `'` as references, and every
     * control character but a line end and a tab as its code point — a page shows it, the browser runs nothing of it.
     */
    fun text(value: String): String = buildString(value.length) {
        for (c in value) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c == '\'' -> append("&#39;")
            c == '\n' || c == '\t' -> append(c)
            c.isISOControl() || c.category in HIDDEN -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
    }

    /**
     * A name from the log as a file's name of the board: a letter, a digit, `-` and `_` as they are, every other byte of its
     * UTF-8 as `.xx`. Never empty, never `.` or `..`, never a `/`: a page's file is always in its folder.
     */
    fun file(name: String): String = buildString {
        append('n')
        for (byte in name.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt().toChar()
            if (byte >= 0 && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_')) append(c) else append(".%02x".format(byte.toInt() and 0xff))
        }
    }

    /**
     * The content policy every page carries and the daemon serves it with: nothing but the board's own style sheet — no
     * script, no form's target, no frame, no address outside the board.
     */
    const val POLICY = "default-src 'none'; style-src 'self'; img-src 'none'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'"

    /** The board's one style sheet, at its folder's root. */
    const val STYLE = "board.css"

    /**
     * A whole page: [title], the links to the four pages, [body] — written already, every value through [text] — and the line
     * that says when it was written and the log's `seq` it shows. [up] is the way from the page's folder to the board's root.
     */
    fun document(title: String, body: String, written: String, seq: Long, up: String = ""): String = buildString {
        append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        append("<meta http-equiv=\"Content-Security-Policy\" content=\"").append(text(POLICY)).append("\">\n")
        append("<meta name=\"referrer\" content=\"no-referrer\">\n")
        append("<meta name=\"kp-seq\" content=\"").append(seq).append("\">\n")
        append("<title>").append(text(title)).append("</title>\n")
        append("<link rel=\"stylesheet\" href=\"").append(up).append(STYLE).append("\">\n</head>\n<body>\n")
        append("<nav>")
        PAGES.forEach { (file, name) -> append("<a href=\"").append(up).append(file).append("\">").append(name).append("</a> ") }
        append("</nav>\n<h1>").append(text(title)).append("</h1>\n")
        append(body)
        append("<footer>written ").append(text(written)).append(" · shows the log at seq <span class=\"seq\">").append(seq).append("</span></footer>\n")
        append("</body>\n</html>\n")
    }

    /** The style sheet: plain, and nothing it names is outside the board. */
    val css: String = """
        body { font-family: ui-monospace, Menlo, monospace; font-size: 13px; margin: 1.5em; color: #1d1d1f; background: #fff; }
        nav a { margin-right: 1em; }
        h1 { font-size: 18px; } h2 { font-size: 15px; margin-top: 1.5em; } h3 { font-size: 13px; }
        table { border-collapse: collapse; margin: .5em 0; } td, th { border: 1px solid #ddd; padding: 2px 6px; vertical-align: top; text-align: left; }
        pre { white-space: pre-wrap; background: #f6f6f6; padding: .5em; }
        .ended { color: #777; } .refused { color: #b00020; } .held { color: #8a5a00; } .unknown { color: #8a5a00; }
        footer { margin-top: 2em; color: #777; }
    """.trimIndent() + "\n"

    /** The four pages, by file and name, as every page links them. */
    val PAGES = listOf("index.html" to "Board", "seats.html" to "Seats", "messages.html" to "Messages", "budgets.html" to "Budgets")

    private val HIDDEN = setOf(CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR)
}
