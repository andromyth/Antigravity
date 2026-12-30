package com.antigravity.app.util

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.style.ClickableSpan
import android.text.style.URLSpan
import android.view.View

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
    val links = mutableListOf<String>()
    out = "\\[(.+?)\\]\\((.+?)\\)".toRegex().replace(out) {
      val token = "\u0001L${links.size}\u0001"
      links += "<a href=\"${it.groupValues[2]}\">${it.groupValues[1]}</a>"
      token
    }
    out = apkPathPattern.replace(out) { match ->
      val url = match.value
      "<a href=\"$url\">$url</a>"
    }
    links.forEachIndexed { index, html ->
      out = out.replace("\u0001L$index\u0001", html)
    }
    return out
  }

  private val boldPattern = "\\*\\*(.+?)\\*\\*".toRegex()
  private val apkPathPattern =
    Regex("""(?<![\w:/="'>])(?:file://)?/[^\s<>"'()]+\.apk\b""", RegexOption.IGNORE_CASE)

  fun toSpan(
    text: String,
    onLink: ((View, String) -> Unit)? = null
  ): Spanned {
    val spanned = android.text.Html.fromHtml(
      toHtml(text),
      android.text.Html.FROM_HTML_MODE_LEGACY
    )
    val builder = SpannableStringBuilder(spanned)
    val urlSpans = builder.getSpans(0, builder.length, URLSpan::class.java)
    for (span in urlSpans) {
      val start = builder.getSpanStart(span)
      val end = builder.getSpanEnd(span)
      val flags = builder.getSpanFlags(span)
      builder.removeSpan(span)
      if (start >= 0 && end > start) {
        builder.setSpan(SafeUrlSpan(span.url, onLink), start, end, flags)
      }
    }
    return builder
  }

  private class SafeUrlSpan(
    val url: String,
    private val onLink: ((View, String) -> Unit)?
  ) : ClickableSpan() {
    override fun onClick(widget: View) {
      val handler = onLink
      if (handler != null) handler(widget, url)
      else LinkHandler.open(widget.context, url)
    }

    override fun updateDrawState(ds: TextPaint) {
      super.updateDrawState(ds)
      ds.isUnderlineText = true
    }
  }
}
