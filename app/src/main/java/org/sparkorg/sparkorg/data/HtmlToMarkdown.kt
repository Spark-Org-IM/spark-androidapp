package org.sparkorg.sparkorg.data

/**
 * Turns Flarum's rendered HTML back into Markdown for the composer.
 *
 * Flarum's API exposes only `contentHtml` — never the Markdown source — so
 * editing a post used to start from [forumPlainText]: every bold word, link,
 * list and quote was silently dropped the moment the author pressed save.
 * This walks the HTML and restores the Markdown equivalents Flarum accepts
 * (bold, italic, strike, links, images, headings, lists, quotes, code blocks,
 * inline code and horizontal rules). Unknown wrappers (`<r>`, `<e>`, spans…)
 * are transparent so nothing is ever discarded.
 */
internal object HtmlToMarkdown {

    fun convert(html: String?): String {
        if (html.isNullOrBlank()) return ""
        val root = parse(html)
        val out = StringBuilder()
        renderChildren(root, out)
        return cleanup(out.toString())
    }

    /* ── HTML tree ─────────────────────────────────────────────────────── */

    private class Node(
        val tag: String?,
        val attrs: Map<String, String> = emptyMap(),
        val text: String? = null
    ) {
        val children = ArrayList<Node>()
    }

    private val voidTags = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr"
    )

    private val nameRegex = Regex("^([a-zA-Z][a-zA-Z0-9:-]*)")
    private val attrRegex = Regex(
        "([a-zA-Z_:][-a-zA-Z0-9_:.]*)(?:\\s*=\\s*(\"([^\"]*)\"|'([^']*)'|([^\\s\"'>`=]+)))?"
    )

    private fun parse(html: String): Node {
        val root = Node(null)
        val stack = ArrayDeque<Node>()
        stack.addLast(root)
        var i = 0
        val n = html.length
        while (i < n) {
            val lt = html.indexOf('<', i)
            if (lt < 0) {
                appendText(stack.last(), html.substring(i))
                break
            }
            if (lt > i) appendText(stack.last(), html.substring(i, lt))

            if (html.startsWith("<!--", lt)) {
                val end = html.indexOf("-->", lt + 4)
                i = if (end < 0) n else end + 3
                continue
            }
            val gt = html.indexOf('>', lt + 1)
            if (gt < 0) {
                appendText(stack.last(), html.substring(lt))
                break
            }
            val raw = html.substring(lt + 1, gt).trim()
            i = gt + 1
            if (raw.isEmpty() || raw.startsWith("!") || raw.startsWith("?")) continue

            if (raw.startsWith("/")) {
                val name = raw.drop(1).trim().lowercase()
                // Close the nearest matching open element; ignore strays.
                for (k in stack.size - 1 downTo 1) {
                    if (stack[k].tag == name) {
                        while (stack.size > k) stack.removeLast()
                        break
                    }
                }
                continue
            }

            val selfClosing = raw.endsWith("/")
            val body = if (selfClosing) raw.dropLast(1).trim() else raw
            val name = nameRegex.find(body)?.groupValues?.get(1)?.lowercase() ?: continue
            val attrs = HashMap<String, String>()
            for (m in attrRegex.findAll(body.substring(name.length))) {
                val key = m.groupValues[1].lowercase()
                val value = m.groupValues[3]
                    .ifEmpty { m.groupValues[4] }
                    .ifEmpty { m.groupValues[5] }
                    .ifEmpty { "" }
                if (key.isNotEmpty()) attrs[key] = decodeEntities(value)
            }
            val node = Node(name, attrs)
            stack.last().children.add(node)
            if (!selfClosing && name !in voidTags) stack.addLast(node)
        }
        return root
    }

    private fun appendText(parent: Node, raw: String) {
        if (raw.isEmpty()) return
        val last = parent.children.lastOrNull()
        if (last != null && last.tag == null) {
            parent.children[parent.children.size - 1] =
                Node(null, text = (last.text ?: "") + raw)
        } else {
            parent.children.add(Node(null, text = raw))
        }
    }

    /* ── Markdown rendering ────────────────────────────────────────────── */

    private fun renderChildren(node: Node, out: StringBuilder) {
        for (child in node.children) renderNode(child, out)
    }

    private fun renderNode(node: Node, out: StringBuilder) {
        val tag = node.tag
        if (tag == null) {
            out.append(inlineText(node.text.orEmpty()))
            return
        }
        when (tag) {
            "br" -> out.append('\n')
            "p", "div", "section", "article", "header", "footer" -> {
                blockBreak(out)
                renderChildren(node, out)
                blockBreak(out)
            }
            "h1", "h2", "h3", "h4", "h5", "h6" -> {
                blockBreak(out)
                val level = tag[1].digitToInt()
                out.append("#".repeat(level)).append(' ')
                renderInlineChildren(node, out)
                blockBreak(out)
            }
            "strong", "b" -> wrapInline(node, out, "**", "**")
            "em", "i" -> wrapInline(node, out, "*", "*")
            "del", "s", "strike" -> wrapInline(node, out, "~~", "~~")
            "code" -> out.append(inlineCode(rawText(node)))
            "pre" -> renderCodeBlock(node, out)
            "a" -> renderLink(node, out)
            "img" -> renderImage(node, out)
            "ul" -> renderList(node, out, ordered = false)
            "ol" -> renderList(node, out, ordered = true)
            "blockquote" -> renderQuote(node, out)
            "hr" -> {
                blockBreak(out)
                out.append("---")
                blockBreak(out)
            }
            // Flarum's TextFormatter wrappers (r, s, e, t), spans and any
            // tag we do not know: keep the content, drop the wrapper.
            else -> renderChildren(node, out)
        }
    }

    /** Inline children never introduce block blank lines (headings, marks). */
    private fun renderInlineChildren(node: Node, out: StringBuilder) {
        for (child in node.children) {
            if (child.tag == null) {
                out.append(inlineText(child.text.orEmpty()))
            } else {
                renderNode(child, out)
            }
        }
    }

    private fun wrapInline(node: Node, out: StringBuilder, open: String, close: String) {
        val inner = StringBuilder()
        renderChildren(node, inner)
        val raw = inner.toString()
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        if (raw.first().isWhitespace() && out.isNotEmpty() && !out.last().isWhitespace()) {
            out.append(' ')
        }
        out.append(open).append(trimmed).append(close)
        if (raw.last().isWhitespace()) out.append(' ')
    }

    private fun renderLink(node: Node, out: StringBuilder) {
        val href = node.attrs["href"].orEmpty().trim()
        val inner = StringBuilder()
        renderChildren(node, inner)
        val label = inner.toString().trim()
        if (href.isEmpty()) {
            out.append(label)
            return
        }
        // Autolinks: the label is the address itself, so Markdown needs no
        // [text](url) wrapper — Flarum renders the bare URL back to the same
        // anchor.
        if ((href.startsWith("http://") || href.startsWith("https://")) &&
            (label.isEmpty() || label == href)
        ) {
            out.append(href)
            return
        }
        if (href.startsWith("mailto:", ignoreCase = true)) {
            val address = href.substring(7)
            if (label.isEmpty() || label == address) {
                out.append(address)
                return
            }
        }
        val text = label.ifEmpty { href }
        out.append('[')
            .append(text.replace("[", "\\[").replace("]", "\\]").replace("\n", " "))
            .append("](")
            .append(href.replace(" ", "%20").replace(")", "%29"))
            .append(')')
    }

    private fun renderImage(node: Node, out: StringBuilder) {
        val src = node.attrs["src"].orEmpty().trim()
        if (src.isEmpty()) return
        out.append('!').append('[')
            .append(node.attrs["alt"].orEmpty().replace("]", "\\]"))
            .append("](")
            .append(src.replace(" ", "%20").replace(")", "%29"))
            .append(')')
    }

    private fun renderList(node: Node, out: StringBuilder, ordered: Boolean) {
        blockBreak(out)
        var index = 1
        for (child in node.children) {
            if (child.tag != "li") {
                // Pretty-printed HTML leaves whitespace between <li> siblings.
                if (child.tag != null || !child.text.isNullOrBlank()) renderNode(child, out)
                continue
            }
            val marker = if (ordered) "${index++}. " else "- "
            val inner = StringBuilder()
            for (part in child.children) {
                when (part.tag) {
                    "ul" -> renderList(part, inner, ordered = false)
                    "ol" -> renderList(part, inner, ordered = true)
                    else -> renderNode(part, inner)
                }
            }
            val lines = cleanup(inner.toString()).split('\n')
            out.append(marker).append(lines.firstOrNull().orEmpty()).append('\n')
            for (line in lines.drop(1)) {
                if (line.isBlank()) continue
                out.append("  ").append(line).append('\n')
            }
        }
        blockBreak(out)
    }

    private fun renderQuote(node: Node, out: StringBuilder) {
        val inner = StringBuilder()
        renderChildren(node, inner)
        val body = cleanup(inner.toString())
        if (body.isEmpty()) return
        blockBreak(out)
        for (line in body.split('\n')) {
            if (line.isBlank()) out.append(">\n") else out.append("> ").append(line).append('\n')
        }
        blockBreak(out)
    }

    private fun renderCodeBlock(node: Node, out: StringBuilder) {
        val code = rawText(node).trim('\n')
        if (code.isEmpty()) return
        val lang = codeLanguage(node)
        val longest = Regex("`+").findAll(code).maxOfOrNull { it.value.length } ?: 0
        val fence = "`".repeat(maxOf(3, longest + 1))
        blockBreak(out)
        out.append(fence).append(lang).append('\n')
        out.append(code.replace("\r\n", "\n").replace('\r', '\n')).append('\n')
        out.append(fence)
        blockBreak(out)
    }

    private fun codeLanguage(pre: Node): String {
        fun fromClass(value: String?): String? {
            val cls = value.orEmpty()
            return Regex("(?:language|lang)-([A-Za-z0-9_+-]+)").find(cls)?.groupValues?.get(1)
        }
        fromClass(pre.attrs["class"])?.let { return it }
        fromClass(pre.attrs["data-lang"])?.let { return it }
        val code = pre.children.firstOrNull { it.tag == "code" }
        return fromClass(code?.attrs?.get("class")).orEmpty()
    }

    private fun inlineCode(raw: String): String {
        val text = decodeEntities(raw).replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return ""
        val ticks = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
        val fence = "`".repeat(ticks + 1)
        val pad = if (text.startsWith("`") || text.endsWith("`")) " " else ""
        return fence + pad + text + pad + fence
    }

    /** Text inside [node] with entities decoded and `<br>` as a newline. */
    private fun rawText(node: Node): String {
        if (node.tag == null) return decodeEntities(node.text.orEmpty())
        if (node.tag == "br") return "\n"
        val out = StringBuilder()
        for (child in node.children) out.append(rawText(child))
        return out.toString()
    }

    /* ── text and whitespace ───────────────────────────────────────────── */

    /** HTML collapses runs of whitespace in normal text to one space. */
    private fun inlineText(raw: String): String =
        decodeEntities(raw).replace(Regex("[ \\t\\r\\n]+"), " ")

    /** Ensures a blank line before the next block without trailing spaces. */
    private fun blockBreak(out: StringBuilder) {
        var end = out.length
        while (end > 0 && (out[end - 1] == '\n' || out[end - 1] == ' ')) end--
        if (end == 0) {
            out.setLength(0)
            return
        }
        if (end < out.length) out.setLength(end)
        out.append("\n\n")
    }

    private fun cleanup(raw: String): String {
        val normalized = raw.replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n').map { it.trimEnd() }
        val result = ArrayList<String>(lines.size)
        var previousBlank = false
        for (line in lines) {
            val blank = line.isBlank()
            if (blank) {
                if (result.isNotEmpty() && !previousBlank) {
                    result.add("")
                    previousBlank = true
                }
            } else {
                result.add(line)
                previousBlank = false
            }
        }
        while (result.isNotEmpty() && result.last().isEmpty()) result.removeAt(result.size - 1)
        return result.joinToString("\n")
    }

    private fun decodeEntities(input: String): String {
        if ('&' !in input) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (c != '&') {
                out.append(c)
                i++
                continue
            }
            val semi = input.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 10) {
                out.append(c)
                i++
                continue
            }
            val entity = input.substring(i + 1, semi)
            val decoded = when {
                entity.equals("amp", true) -> "&"
                entity.equals("lt", true) -> "<"
                entity.equals("gt", true) -> ">"
                entity.equals("quot", true) -> "\""
                entity.equals("apos", true) -> "'"
                entity.equals("nbsp", true) -> " "
                entity.startsWith("#x", true) || entity.startsWith("#X", true) ->
                    codePoint(entity.substring(2).toIntOrNull(16))
                entity.startsWith("#") ->
                    codePoint(entity.substring(1).toIntOrNull())
                else -> null
            }
            if (decoded != null) {
                out.append(decoded)
                i = semi + 1
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun codePoint(value: Int?): String? {
        if (value == null || value <= 0 || !Character.isValidCodePoint(value)) return null
        return String(Character.toChars(value))
    }
}
