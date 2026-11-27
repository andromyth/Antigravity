package com.antigravity.app.util


object Markdown {
  fun toHtml(text: String): String {
    val sb = StringBuilder()
    val lines = text.split("\n").toTypedArray()
    var i = 0
    while (i < lines.size) {
      val line = lines[i]
      if (line.startsWith("```")) {
        val lang = line.substringAfter("```").trim()
        sb.append("<pre><code>")
        i++
        while (i < lines.size && !lines[i].startsWith("```")) {
          sb.append(escapeHtml(lines[i])).append("\n")
          i++
        }
        sb.append("</code></pre>\n")
        if (i < lines.size) i++
      } else if (line.startsWith("# ")) {
        sb.append("<h1>").append(escapeInline(line.substring(2))).append("</h1>\n")
        i++
      } else if (line.startsWith("## ")) {
        sb.append("<h2>").append(escapeInline(line.substring(3))).append("</h2>\n")
        i++
      } else if (line.startsWith("- ") || line.startsWith("* ")) {
        sb.append("<ul><li>").append(escapeInline(line.substring(2))).append("</li></ul>\n")
        i++
        while (i < lines.size && (lines[i].startsWith("- ") || lines[i].startsWith("* "))) {
          sb.append("<ul><li>").append(escapeInline(lines[i].substring(2))).append("</li></ul>\n")
          i++
        }
      } else if (line.isNotEmpty()) {
        sb.append("<p>").append(escapeInline(line)).append("</p>\n")
        i++
      } else {
        sb.append("<br>\n"); i++
      }
    }
    return sb.toString()
  }

  private fun escapeHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

  private fun escapeInline(s: String): String {
    var out = escapeHtml(s)
    // simple bold **text**
    out = boldPattern.replace(out) { "<b>${it.groupValues[1]}</b>" }
    out = out.replace("`(.+?)`".toRegex()) { "<code>${it.groupValues[1]}</code>" }
    out = out.replace("\\[(.+?)\\]\\((.+?)\\)".toRegex()) { "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>" }
    return out
  }

  private val boldPattern = "\\*\\*(.+?)\\*\\*".toRegex()

  fun toSpan(text: String): android.text.Spanned = android.text.Html.fromHtml(toHtml(text), android.text.Html.FROM_HTML_MODE_LEGACY)
}
