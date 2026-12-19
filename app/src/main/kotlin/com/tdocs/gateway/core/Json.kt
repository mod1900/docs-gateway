package com.tdocs.gateway.core

/**
 * 轻量 JSON 模型与解析器。
 *
 * 只依赖 Kotlin/JVM，不依赖 org.json，便于纯 JVM 单元测试，也避免大请求体解析时的额外开销。
 * 对象保留插入顺序；数字保留原始字面量，序列化时不改写精度。
 */
sealed class J {
    object Null : J()
    data class Bool(val value: Boolean) : J()
    data class Num(val raw: String) : J()
    data class Str(val value: String) : J()
    data class Arr(val items: MutableList<J> = ArrayList()) : J()
    data class Obj(val fields: MutableMap<String, J> = LinkedHashMap()) : J()

    fun toJson(): String {
        val sb = StringBuilder(256)
        writeTo(sb)
        return sb.toString()
    }

    fun writeTo(sb: StringBuilder) {
        when (this) {
            is Null -> sb.append("null")
            is Bool -> sb.append(if (value) "true" else "false")
            is Num -> sb.append(raw)
            is Str -> writeString(sb, value)
            is Arr -> {
                sb.append('[')
                for (i in items.indices) {
                    if (i > 0) sb.append(',')
                    items[i].writeTo(sb)
                }
                sb.append(']')
            }
            is Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in fields) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    v.writeTo(sb)
                }
                sb.append('}')
            }
        }
    }

    companion object {
        private fun writeString(sb: StringBuilder, value: String) {
            sb.append('"')
            for (ch in value) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    '\b' -> sb.append("\\b")
                    '\u000C' -> sb.append("\\f")
                    else -> if (ch < ' ') {
                        sb.append("\\u")
                        val hex = ch.code.toString(16)
                        repeat(4 - hex.length) { sb.append('0') }
                        sb.append(hex)
                    } else {
                        sb.append(ch)
                    }
                }
            }
            sb.append('"')
        }
    }
}

class JsonParseException(message: String) : Exception(message)

object JsonParser {
    fun parse(text: String): J {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.skipSpace()
        if (!reader.atEnd()) throw JsonParseException("JSON 末尾有多余字符（位置 ${reader.index}）")
        return value
    }

    fun parseOrNull(text: String): J? = try {
        parse(text)
    } catch (_: Exception) {
        null
    }

    private class Reader(val text: String) {
        var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipSpace() {
            while (index < text.length) {
                when (text[index]) {
                    ' ', '\t', '\n', '\r' -> index++
                    else -> return
                }
            }
        }

        fun value(depth: Int): J {
            if (depth > 200) throw JsonParseException("JSON 嵌套过深")
            skipSpace()
            if (atEnd()) throw JsonParseException("JSON 意外结束")
            return when (val ch = text[index]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> J.Str(string())
                't' -> literal("true", J.Bool(true))
                'f' -> literal("false", J.Bool(false))
                'n' -> literal("null", J.Null)
                else -> if (ch == '-' || ch in '0'..'9') number() else
                    throw JsonParseException("JSON 非法字符 '$ch'（位置 $index）")
            }
        }

        fun obj(depth: Int): J {
            index++
            val fields = LinkedHashMap<String, J>()
            skipSpace()
            if (!atEnd() && text[index] == '}') {
                index++
                return J.Obj(fields)
            }
            while (true) {
                skipSpace()
                if (atEnd() || text[index] != '"') throw JsonParseException("JSON 对象缺少键（位置 $index）")
                val key = string()
                skipSpace()
                if (atEnd() || text[index] != ':') throw JsonParseException("JSON 对象缺少冒号（位置 $index）")
                index++
                fields[key] = value(depth + 1)
                skipSpace()
                if (atEnd()) throw JsonParseException("JSON 对象未结束")
                when (text[index]) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return J.Obj(fields)
                    }
                    else -> throw JsonParseException("JSON 对象分隔符非法（位置 $index）")
                }
            }
        }

        fun arr(depth: Int): J {
            index++
            val items = ArrayList<J>()
            skipSpace()
            if (!atEnd() && text[index] == ']') {
                index++
                return J.Arr(items)
            }
            while (true) {
                items.add(value(depth + 1))
                skipSpace()
                if (atEnd()) throw JsonParseException("JSON 数组未结束")
                when (text[index]) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return J.Arr(items)
                    }
                    else -> throw JsonParseException("JSON 数组分隔符非法（位置 $index）")
                }
            }
        }

        fun literal(word: String, value: J): J {
            if (!text.startsWith(word, index)) throw JsonParseException("JSON 非法字面量（位置 $index）")
            index += word.length
            return value
        }

        fun number(): J {
            val start = index
            if (index < text.length && text[index] == '-') index++
            if (index >= text.length) throw JsonParseException("JSON 数字不完整")
            if (text[index] == '0') {
                index++
            } else if (text[index] in '1'..'9') {
                while (index < text.length && text[index] in '0'..'9') index++
            } else {
                throw JsonParseException("JSON 数字格式错误（位置 $index）")
            }
            if (index < text.length && text[index] == '.') {
                index++
                if (index >= text.length || text[index] !in '0'..'9') throw JsonParseException("JSON 小数不完整")
                while (index < text.length && text[index] in '0'..'9') index++
            }
            if (index < text.length && (text[index] == 'e' || text[index] == 'E')) {
                index++
                if (index < text.length && (text[index] == '+' || text[index] == '-')) index++
                if (index >= text.length || text[index] !in '0'..'9') throw JsonParseException("JSON 指数不完整")
                while (index < text.length && text[index] in '0'..'9') index++
            }
            return J.Num(text.substring(start, index))
        }

        fun string(): String {
            index++
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw JsonParseException("JSON 字符串未结束")
                when (val ch = text[index]) {
                    '"' -> {
                        index++
                        return sb.toString()
                    }
                    '\\' -> {
                        index++
                        if (atEnd()) throw JsonParseException("JSON 转义未结束")
                        when (val esc = text[index]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (index + 4 >= text.length) throw JsonParseException("JSON \\u 转义不完整")
                                val hex = text.substring(index + 1, index + 5)
                                val code = hex.toIntOrNull(16) ?: throw JsonParseException("JSON \\u 转义非法")
                                sb.append(code.toChar())
                                index += 4
                            }
                            else -> throw JsonParseException("JSON 非法转义 '\\$esc'")
                        }
                        index++
                    }
                    else -> {
                        if (ch < ' ') throw JsonParseException("JSON 字符串含控制字符")
                        sb.append(ch)
                        index++
                    }
                }
            }
        }
    }
}

// ------------------------------ 访问器 ------------------------------

fun J?.objOrNull(): J.Obj? = this as? J.Obj
fun J?.arrOrNull(): J.Arr? = this as? J.Arr

fun J?.field(name: String): J? = (this as? J.Obj)?.fields?.get(name)

fun J?.asStringOrNull(): String? = when (this) {
    is J.Str -> value
    is J.Num -> raw
    is J.Bool -> if (value) "true" else "false"
    else -> null
}

fun J?.asStr(field: String): String? = field(field).asStringOrNull()

fun J?.str(field: String, fallback: String = ""): String = asStr(field) ?: fallback

fun J?.asLongOrNull(): Long? = when (this) {
    is J.Num -> raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
    is J.Str -> value.trim().toLongOrNull()
    else -> null
}

fun J?.asIntOrNull(): Int? = asLongOrNull()?.toInt()

fun J?.int(field: String, fallback: Int = 0): Int = field(field).asIntOrNull() ?: fallback

fun J?.long(field: String, fallback: Long = 0L): Long = field(field).asLongOrNull() ?: fallback

fun J?.asDoubleOrNull(): Double? = when (this) {
    is J.Num -> raw.toDoubleOrNull()
    is J.Str -> value.trim().toDoubleOrNull()
    else -> null
}

fun J?.asBoolOrNull(): Boolean? = when (this) {
    is J.Bool -> value
    is J.Str -> when (value.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> null
    }
    is J.Num -> raw == "1"
    else -> null
}

fun J?.bool(field: String, fallback: Boolean = false): Boolean = field(field).asBoolOrNull() ?: fallback

fun J?.arrayItems(): List<J> = (this as? J.Arr)?.items ?: emptyList()

fun J?.objectEntries(): Map<String, J> = (this as? J.Obj)?.fields ?: emptyMap()

fun J?.isNullish(): Boolean = this == null || this is J.Null

// ------------------------------ 构造器 ------------------------------

fun jstr(value: String): J = J.Str(value)
fun jnum(value: Number): J = J.Num(value.toString())
fun jbool(value: Boolean): J = J.Bool(value)
fun jnull(): J = J.Null

fun jobj(vararg pairs: Pair<String, J>): J.Obj {
    val obj = J.Obj(LinkedHashMap())
    for ((k, v) in pairs) obj.fields[k] = v
    return obj
}

fun jarr(vararg items: J): J.Arr = J.Arr(ArrayList(items.toList()))

fun J.Obj.put(name: String, value: J?): J.Obj {
    if (value == null) fields.remove(name) else fields[name] = value
    return this
}
