package com.nezhlabs.nezh.library.playlist.exports

import java.io.Reader

// A strict JSON (RFC 8259) reader for a backup's manifest, read as it streams: the caller says what
// it expects (an object, a string…) and anything else is an error, so a manifest of any length is
// never held as a tree. No dependency: org.json is not available to JVM tests. Pure.

/** The manifest is not JSON, or not what the caller expected there. */
internal class JsonError(message: String) : Exception(message)

/** [input], read as JSON; strings longer than [maxString] UTF-16 units are refused, and so is nesting deeper than [MAX_DEPTH]. */
internal class JsonPull(private val input: Reader, private val maxString: Int) {
    private var peeked = NOTHING

    private fun peek(): Int {
        if (peeked == NOTHING) peeked = input.read()
        return peeked
    }

    private fun take(): Int = peek().also { peeked = NOTHING }

    private fun whitespace() {
        while (peek() == ' '.code || peek() == '\t'.code || peek() == '\n'.code || peek() == '\r'.code) take()
    }

    private fun expect(c: Char) {
        whitespace()
        if (take() != c.code) fail("'$c' expected")
    }

    fun fail(why: String): Nothing = throw JsonError(why)

    /** An object: [value] gets each key and must read its value. A key twice is an error. */
    fun obj(value: (String) -> Unit) {
        expect('{')
        val seen = HashSet<String>()
        whitespace()
        if (peek() == '}'.code) {
            take()
            return
        }
        while (true) {
            val key = string()
            if (!seen.add(key)) fail("\"$key\" twice")
            expect(':')
            value(key)
            whitespace()
            when (take()) {
                ','.code -> Unit
                '}'.code -> return
                else -> fail("',' or '}' expected")
            }
        }
    }

    /** An array: [item] reads each element. */
    fun arr(item: () -> Unit) {
        expect('[')
        whitespace()
        if (peek() == ']'.code) {
            take()
            return
        }
        while (true) {
            item()
            whitespace()
            when (take()) {
                ','.code -> Unit
                ']'.code -> return
                else -> fail("',' or ']' expected")
            }
        }
    }

    /** Whether the next value is `null` (then it is read). */
    fun isNull(): Boolean {
        whitespace()
        if (peek() != 'n'.code) return false
        literal("null")
        return true
    }

    fun string(): String {
        whitespace()
        if (take() != '"'.code) fail("a string expected")
        val out = StringBuilder()
        while (true) {
            val c = take()
            when {
                c < 0 -> fail("unterminated string")
                c == '"'.code -> return out.toString()
                c == '\\'.code -> out.append(escape())
                c < 0x20 -> fail("a control character in a string")
                else -> out.append(c.toChar())
            }
            if (out.length > maxString) fail("a string too long")
        }
    }

    private fun escape(): Char = when (take()) {
        '"'.code -> '"'
        '\\'.code -> '\\'
        '/'.code -> '/'
        'b'.code -> '\b'
        'f'.code -> '\u000C'
        'n'.code -> '\n'
        'r'.code -> '\r'
        't'.code -> '\t'
        'u'.code -> {
            var code = 0
            repeat(4) {
                val digit = Character.digit(take(), 16)
                if (digit < 0) fail("a bad \\u escape")
                code = code * 16 + digit
            }
            code.toChar() // a lone surrogate too: the exporter writes them so (json())
        }
        else -> fail("a bad escape")
    }

    fun stringOrNull(): String? = if (isNull()) null else string()

    /** An integer that fits a Long: no fraction, no exponent. */
    fun long(): Long {
        whitespace()
        val digits = StringBuilder()
        if (peek() == '-'.code) digits.append(take().toChar())
        while (peek() in '0'.code..'9'.code) digits.append(take().toChar())
        if (peek() == '.'.code || peek() == 'e'.code || peek() == 'E'.code) fail("an integer expected")
        return digits.toString().toLongOrNull() ?: fail("an integer expected")
    }

    /** Reads whatever value comes (a field this reader does not know), within [MAX_DEPTH]. */
    fun skip(depth: Int = 0) {
        if (depth > MAX_DEPTH) fail("nested too deep")
        whitespace()
        when (peek()) {
            '{'.code -> obj { skip(depth + 1) }
            '['.code -> arr { skip(depth + 1) }
            '"'.code -> string()
            't'.code -> literal("true")
            'f'.code -> literal("false")
            'n'.code -> literal("null")
            else -> number()
        }
    }

    private fun number() {
        if (peek() == '-'.code) take()
        if (!digits()) fail("a value expected")
        if (peek() == '.'.code) {
            take()
            if (!digits()) fail("a bad number")
        }
        if (peek() == 'e'.code || peek() == 'E'.code) {
            take()
            if (peek() == '+'.code || peek() == '-'.code) take()
            if (!digits()) fail("a bad number")
        }
    }

    private fun digits(): Boolean {
        var any = false
        while (peek() in '0'.code..'9'.code) {
            take()
            any = true
        }
        return any
    }

    private fun literal(word: String) {
        for (c in word) if (take() != c.code) fail("'$word' expected")
    }

    /** Nothing but whitespace may follow the value. */
    fun end() {
        whitespace()
        if (peek() >= 0) fail("text after the value")
    }

    private companion object {
        const val NOTHING = -2
        const val MAX_DEPTH = 32
    }
}
