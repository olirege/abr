package dev.abr

object AnsiNormalizer {
    private val ansi = Regex("""\u001B(?:\[[0-9;?]*[ -/]*[@-~]|\][^\u0007]*(?:\u0007|\u001B\\)|[@-Z\\-_])""")
    private val buildStatus = Regex("""BUILD (SUCCESSFUL|FAILED)(?: in .*)?""")

    fun normalize(raw: String): String {
        val text = raw.replace("\r\n", "\n")
        if (!text.contains('\u001B')) {
            return collapseCarriageReturns(text)
        }
        val replayed = TerminalReplay.replay(text)
        val stripped = stripAnsi(collapseCarriageReturns(text))
        return salvageBuildStatus(replayed, stripped)
    }

    fun stripAnsi(text: String): String = ansi.replace(text, "")

    fun parseCandidates(raw: String): List<String> {
        val normalized = normalize(raw)
        val stripped = stripAnsi(collapseCarriageReturns(raw.replace("\r\n", "\n")))
        return listOf(normalized, stripped).distinct()
    }

    private fun collapseCarriageReturns(text: String): String =
        text.lineSequence().joinToString("\n") { line ->
            if ('\r' in line) line.substringAfterLast('\r') else line
        }

    private fun salvageBuildStatus(replayed: String, stripped: String): String {
        if (buildStatus.containsMatchIn(replayed)) return replayed
        val status = stripped.lineSequence().map { it.trim() }.lastOrNull { buildStatus.containsMatchIn(it) }
            ?: return replayed
        return replayed.trimEnd() + "\n" + status + "\n"
    }
}

internal object TerminalReplay {
    fun replay(text: String): String {
        val term = Screen()
        term.write(text)
        return term.dump()
    }

    private class Screen {
        private val lines = mutableListOf("")
        private var row = 0
        private var col = 0

        fun write(text: String) {
            var i = 0
            while (i < text.length) {
                val ch = text[i]
                when {
                    ch == '\u001B' -> i = escape(text, i)
                    ch == '\n' -> {
                        row += 1
                        col = 0
                        ensure()
                        i += 1
                    }
                    ch == '\r' -> {
                        col = 0
                        i += 1
                    }
                    ch == '\b' -> {
                        col = (col - 1).coerceAtLeast(0)
                        i += 1
                    }
                    ch == '\t' -> {
                        col = (col + 8) / 8 * 8
                        i += 1
                    }
                    ch.code < 32 -> i += 1
                    else -> {
                        put(ch)
                        i += 1
                    }
                }
            }
        }

        fun dump(): String = lines.joinToString("\n").trimEnd() + "\n"

        private fun escape(text: String, start: Int): Int {
            if (start + 1 >= text.length) return text.length
            return when (text[start + 1]) {
                '[' -> csi(text, start)
                ']' -> osc(text, start)
                else -> (start + 2).coerceAtMost(text.length)
            }
        }

        private fun csi(text: String, start: Int): Int {
            var j = start + 2
            while (j < text.length && text[j] !in '@'..'~') j++
            if (j >= text.length) return text.length
            applyCsi(text.substring(start + 2, j), text[j])
            return j + 1
        }

        private fun osc(text: String, start: Int): Int {
            var j = start + 2
            while (j < text.length) {
                if (text[j] == '\u0007') return j + 1
                if (text[j] == '\u001B' && j + 1 < text.length && text[j + 1] == '\\') return j + 2
                j++
            }
            return text.length
        }

        private fun applyCsi(params: String, cmd: Char) {
            val nums = numbers(params)
            when (cmd) {
                'H', 'f' -> {
                    row = ((nums.getOrNull(0) ?: 1) - 1).coerceAtLeast(0)
                    col = ((nums.getOrNull(1) ?: 1) - 1).coerceAtLeast(0)
                    ensure()
                }
                'A' -> row = (row - (nums.firstOrNull() ?: 1)).coerceAtLeast(0)
                'B' -> {
                    row += nums.firstOrNull() ?: 1
                    ensure()
                }
                'C' -> col += nums.firstOrNull() ?: 1
                'D' -> col = (col - (nums.firstOrNull() ?: 1)).coerceAtLeast(0)
                'G' -> col = ((nums.firstOrNull() ?: 1) - 1).coerceAtLeast(0)
                'K' -> eraseLine(if (params.isEmpty()) 0 else nums.firstOrNull() ?: 0)
                'J' -> eraseDisplay(if (params.isEmpty()) 0 else nums.firstOrNull() ?: 0)
            }
        }

        private fun numbers(params: String): List<Int> {
            val cleaned = params.trimStart('?')
            if (cleaned.isEmpty()) return emptyList()
            return cleaned.split(';').map { it.toIntOrNull() ?: 0 }
        }

        private fun eraseLine(mode: Int) {
            ensure()
            val line = lines[row]
            lines[row] = when (mode) {
                1 -> " ".repeat(col.coerceAtMost(line.length)) + line.drop(col)
                2 -> ""
                else -> line.take(col)
            }
        }

        private fun eraseDisplay(mode: Int) {
            ensure()
            when (mode) {
                1 -> {
                    for (r in 0 until row) lines[r] = ""
                    val line = lines[row]
                    lines[row] = " ".repeat((col + 1).coerceAtMost(line.length)) + line.drop(col + 1)
                }
                2, 3 -> {
                    lines.clear()
                    lines += ""
                    row = 0
                    col = 0
                }
                else -> {
                    lines[row] = lines[row].take(col)
                    while (lines.size > row + 1) lines.removeAt(lines.lastIndex)
                }
            }
        }

        private fun put(ch: Char) {
            ensure()
            var line = lines[row]
            if (col > line.length) line += " ".repeat(col - line.length)
            line = if (col == line.length) line + ch else line.substring(0, col) + ch + line.substring(col + 1)
            lines[row] = line
            col += 1
        }

        private fun ensure() {
            while (row >= lines.size) lines += ""
        }
    }
}
