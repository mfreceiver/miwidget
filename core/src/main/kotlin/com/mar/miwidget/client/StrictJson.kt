package com.mar.miwidget.client

/**
 * 严格 RFC 8259 JSON 词法/语法校验（在 `Json.parseToJsonElement` 之前扫描全部 token），
 * 拒绝未加引号裸字面量（如 `["a",broken]`）、重复键被覆盖的非法字面量、前导零或尾部残留内容。
 */
object StrictJson {
    fun validate(raw: String) {
        Validator(raw).validate()
    }

    private class Validator(private val s: String) {
        private var i = 0

        fun validate() {
            skipWs()
            parseValue(depth = 0)
            skipWs()
            if (i != s.length) fail("trailing content")
        }

        private fun parseValue(depth: Int) {
            if (depth > 256) fail("nesting too deep")
            skipWs()
            if (i >= s.length) fail("unexpected EOF")
            when (s[i]) {
                '{' -> parseObject(depth)
                '[' -> parseArray(depth)
                '"' -> parseString()
                't' -> expectLiteral("true")
                'f' -> expectLiteral("false")
                'n' -> expectLiteral("null")
                '-', in '0'..'9' -> parseNumber()
                else -> fail("unexpected token '${s[i]}'")
            }
        }

        private fun parseObject(depth: Int) {
            i++
            skipWs()
            if (i < s.length && s[i] == '}') {
                i++
                return
            }
            while (true) {
                skipWs()
                if (i >= s.length || s[i] != '"') fail("expected string key")
                parseString()
                skipWs()
                if (i >= s.length || s[i] != ':') fail("expected ':'")
                i++
                parseValue(depth + 1)
                skipWs()
                if (i >= s.length) fail("unterminated object")
                when (s[i]) {
                    ',' -> i++
                    '}' -> {
                        i++
                        return
                    }
                    else -> fail("expected ',' or '}'")
                }
            }
        }

        private fun parseArray(depth: Int) {
            i++
            skipWs()
            if (i < s.length && s[i] == ']') {
                i++
                return
            }
            while (true) {
                parseValue(depth + 1)
                skipWs()
                if (i >= s.length) fail("unterminated array")
                when (s[i]) {
                    ',' -> i++
                    ']' -> {
                        i++
                        return
                    }
                    else -> fail("expected ',' or ']'")
                }
            }
        }

        private fun parseString() {
            i++ // opening '"'
            while (i < s.length) {
                val c = s[i++]
                when {
                    c == '"' -> return
                    c == '\\' -> {
                        if (i >= s.length) fail("unterminated escape")
                        when (s[i++]) {
                            '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> Unit
                            'u' -> {
                                if (i + 4 > s.length) fail("short unicode escape")
                                repeat(4) {
                                    val h = s[i++]
                                    if (h !in '0'..'9' && h !in 'a'..'f' && h !in 'A'..'F') fail("bad unicode escape")
                                }
                            }
                            else -> fail("invalid escape")
                        }
                    }
                    c.code < 0x20 -> fail("unescaped control char")
                }
            }
            fail("unterminated string")
        }

        private fun parseNumber() {
            if (s[i] == '-') i++
            if (i >= s.length) fail("incomplete number")
            if (s[i] == '0') {
                i++
            } else if (s[i] in '1'..'9') {
                while (i < s.length && s[i] in '0'..'9') i++
            } else {
                fail("invalid number")
            }
            if (i < s.length && s[i] == '.') {
                i++
                if (i >= s.length || s[i] !in '0'..'9') fail("invalid fraction")
                while (i < s.length && s[i] in '0'..'9') i++
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i >= s.length || s[i] !in '0'..'9') fail("invalid exponent")
                while (i < s.length && s[i] in '0'..'9') i++
            }
        }

        private fun expectLiteral(lit: String) {
            if (!s.startsWith(lit, i)) fail("invalid literal")
            i += lit.length
        }

        private fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\r' || s[i] == '\n')) i++
        }

        private fun fail(reason: String): Nothing = throw IllegalArgumentException(reason)
    }
}
