package com.clipboardx.core

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** Output of lightweight deterministic content inspection (desktop `InspectionResult`). */
data class InspectionResult(
    val subtype: SmartSubtype,
    val detectedLang: String? = null,
    val colorHex: String? = null,
)

/**
 * Port of `crates/clipboardx-core/src/inspector.rs`. The rules, their order and their
 * thresholds are kept identical so a clip gets the same badge on every device.
 */
object Inspector {
    private const val MAX_INSPECT_BYTES = 512 * 1024

    fun inspectText(raw: String): InspectionResult {
        if (utf8Len(raw) > MAX_INSPECT_BYTES) return InspectionResult(SmartSubtype.Plain)
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return InspectionResult(SmartSubtype.Plain)

        parseHexColorNormalized(trimmed)?.let { return InspectionResult(SmartSubtype.Color, null, it) }
        if (isJwt(trimmed)) return InspectionResult(SmartSubtype.Jwt, "json")
        if (isUnixTimestamp(trimmed)) return InspectionResult(SmartSubtype.Timestamp)
        if (isUrl(trimmed)) return InspectionResult(SmartSubtype.Url)
        if (isJson(trimmed)) return InspectionResult(SmartSubtype.Json, "json")
        detectCodeLanguage(trimmed)?.let { return InspectionResult(SmartSubtype.Code, it) }
        if (isBase64Candidate(trimmed)) return InspectionResult(SmartSubtype.Base64)
        return InspectionResult(SmartSubtype.Plain)
    }

    /**
     * Parses `#RGB`, `#RGBA`, `#RRGGBB`, `#RRGGBBAA`, `rgb()/rgba()`, `hsl()/hsla()` or `oklch()`
     * into normalized uppercase `#RRGGBB`.
     */
    fun parseHexColorNormalized(s: String): String? {
        val trimmed = s.trim().trimEnd(';').trim()
        if (trimmed.contains('\n') || utf8Len(trimmed) > 64) return null

        if (trimmed.startsWith("#")) {
            val hex = trimmed.substring(1)
            if (hex.length in setOf(3, 4, 6, 8) && hex.all { isAsciiHex(it) }) {
                return if (hex.length <= 4) {
                    "#${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}".uppercase()
                } else {
                    "#${hex.substring(0, 6)}".uppercase()
                }
            }
        }

        val lower = asciiLower(trimmed)
        val rgbInner = lower.removePrefixOrNull("rgb(") ?: lower.removePrefixOrNull("rgba(")
        if (rgbInner != null) {
            val inner = rgbInner.removeSuffixOrNull(")")
            if (inner != null) {
                val parts = splitColorArgs(inner)
                if (parts.size >= 3) {
                    val r = parseRgbChannel(parts[0]) ?: return null
                    val g = parseRgbChannel(parts[1]) ?: return null
                    val b = parseRgbChannel(parts[2]) ?: return null
                    return hex3(r, g, b)
                }
            }
        }

        val hslInner = lower.removePrefixOrNull("hsl(") ?: lower.removePrefixOrNull("hsla(")
        if (hslInner != null) {
            val inner = hslInner.removeSuffixOrNull(")")
            if (inner != null) {
                val parts = splitColorArgs(inner)
                if (parts.size >= 3) {
                    val h = parseHueDegrees(parts[0]) ?: return null
                    val sPct = parts[1].removeSuffixOrNull("%")?.let(::parseF64) ?: return null
                    val lPct = parts[2].removeSuffixOrNull("%")?.let(::parseF64) ?: return null
                    if (!(sPct in 0.0..100.0) || !(lPct in 0.0..100.0)) return null
                    val (r, g, b) = hslToSrgb(h, sPct / 100.0, lPct / 100.0)
                    return hex3(r, g, b)
                }
            }
        }

        val okInner = lower.removePrefixOrNull("oklch(")?.removeSuffixOrNull(")")
        if (okInner != null) {
            val parts = splitColorArgs(okInner)
            if (parts.size >= 3) {
                val okL = if (parts[0].endsWith("%")) {
                    (parseF64(parts[0].dropLast(1)) ?: return null) / 100.0
                } else {
                    parseF64(parts[0]) ?: return null
                }
                val okC = parseF64(parts[1]) ?: return null
                val okH = parseHueDegrees(parts[2]) ?: return null
                if (!(okL in 0.0..1.0) || !(okC in 0.0..0.5)) return null
                val (r, g, b) = oklchToSrgb(okL, okC, okH)
                return hex3(r, g, b)
            }
        }
        return null
    }

    private fun splitColorArgs(inner: String): List<String> =
        inner.split(',', ' ', '/').filter { it.isNotEmpty() }

    private fun hex3(r: Int, g: Int, b: Int) = "#%02X%02X%02X".format(r, g, b)

    private fun parseRgbChannel(raw: String): Int? {
        val pct = raw.removeSuffixOrNull("%")
        return if (pct != null) {
            val v = parseF64(pct) ?: return null
            if (!(v in 0.0..100.0)) return null
            roundU8((v / 100.0) * 255.0)
        } else {
            val v = parseU8(raw) ?: return null
            v
        }
    }

    private fun parseHueDegrees(raw: String): Double? {
        val deg = when {
            raw.endsWith("deg") -> parseF64(raw.removeSuffix("deg")) ?: return null
            raw.endsWith("turn") -> (parseF64(raw.removeSuffix("turn")) ?: return null) * 360.0
            raw.endsWith("rad") -> Math.toDegrees(parseF64(raw.removeSuffix("rad")) ?: return null)
            else -> parseF64(raw) ?: return null
        }
        if (!deg.isFinite()) return null
        return remEuclid(deg, 360.0)
    }

    private fun hslToSrgb(hDeg: Double, s: Double, l: Double): Triple<Int, Int, Int> {
        val c = (1.0 - abs(2.0 * l - 1.0)) * s
        val hPrime = hDeg / 60.0
        val x = c * (1.0 - abs(remEuclid(hPrime, 2.0) - 1.0))
        val (r1, g1, b1) = when {
            hPrime < 1.0 -> Triple(c, x, 0.0)
            hPrime < 2.0 -> Triple(x, c, 0.0)
            hPrime < 3.0 -> Triple(0.0, c, x)
            hPrime < 4.0 -> Triple(0.0, x, c)
            hPrime < 5.0 -> Triple(x, 0.0, c)
            else -> Triple(c, 0.0, x)
        }
        val m = l - c / 2.0
        return Triple(
            roundU8((r1 + m).coerceIn(0.0, 1.0) * 255.0),
            roundU8((g1 + m).coerceIn(0.0, 1.0) * 255.0),
            roundU8((b1 + m).coerceIn(0.0, 1.0) * 255.0),
        )
    }

    private fun oklchToSrgb(okL: Double, okC: Double, okHDeg: Double): Triple<Int, Int, Int> {
        val rad = Math.toRadians(okHDeg)
        val a = okC * cos(rad)
        val b = okC * sin(rad)
        val l_ = okL + 0.3963377774 * a + 0.2158037573 * b
        val m_ = okL - 0.1055613458 * a - 0.0638541728 * b
        val s_ = okL - 0.0894841775 * a - 1.2914855480 * b
        val l3 = l_ * l_ * l_
        val m3 = m_ * m_ * m_
        val s3 = s_ * s_ * s_
        val lr = 4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3
        val lg = -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3
        val lb = -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
        fun gamma(u: Double): Int {
            val clamped = u.coerceIn(0.0, 1.0)
            val enc = if (clamped <= 0.0031308) 12.92 * clamped else 1.055 * clamped.pow(1.0 / 2.4) - 0.055
            return roundU8(enc.coerceIn(0.0, 1.0) * 255.0)
        }
        return Triple(gamma(lr), gamma(lg), gamma(lb))
    }

    fun isJwt(s: String): Boolean {
        if (s.any { it.isWhitespace() } || s.length < 24) return false
        val parts = s.split('.')
        if (parts.size != 3) return false
        val (h, p, sig) = parts
        return h.startsWith("eyJ") && p.startsWith("eyJ") && sig.isNotEmpty() &&
            parts.all { seg -> seg.all { isAsciiAlnum(it) || it == '-' || it == '_' } }
    }

    fun isUnixTimestamp(s: String): Boolean {
        if (!(s.length == 10 || s.length == 13) || !s.all { it in '0'..'9' }) return false
        val v = s.toLongOrNull() ?: return false
        return if (s.length == 10) v in 1_000_000_000L..4_102_444_800L
        else v in 1_000_000_000_000L..4_102_444_800_000L
    }

    fun isUrl(s: String): Boolean {
        if (s.any { it.isWhitespace() } || utf8Len(s) > 4096) return false
        val lower = asciiLower(s)
        return (lower.startsWith("https://") || lower.startsWith("http://")) && utf8Len(s) > 10
    }

    fun isJson(s: String): Boolean {
        val braced = (s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]"))
        return braced && isStrictJson(s)
    }

    /** Strict RFC 8259 validation, like `serde_json::from_str::<Value>`. */
    fun isStrictJson(s: String): Boolean = try {
        JsonReader(StringReader(s)).use { r ->
            r.setStrictness(Strictness.STRICT)
            r.skipValue()
            r.peek() == JsonToken.END_DOCUMENT
        }
    } catch (_: Exception) {
        false
    }

    fun detectCodeLanguage(s: String): String? {
        val lineList = rustLines(s)
        val lines = lineList.size
        val lower = asciiLower(s)

        if ((lower.startsWith("select ") && lower.contains(" from ")) ||
            lower.startsWith("insert into ") ||
            (lower.startsWith("update ") && lower.contains(" set ")) ||
            lower.startsWith("create table ") ||
            lower.startsWith("alter table ") ||
            lower.startsWith("delete from ")
        ) return "sql"

        if (s.startsWith("#!/") || s.startsWith("cargo ") || s.startsWith("git ") ||
            s.startsWith("docker ") || s.startsWith("kubectl ") || s.startsWith("npm ") ||
            s.startsWith("pnpm ") || s.startsWith("curl ")
        ) return "shell"

        if (lower.startsWith("<!doctype html") || lower.startsWith("<html") || lower.startsWith("<?xml") ||
            (s.startsWith("<") && s.endsWith(">") && s.contains("</"))
        ) return "html"

        if ((s.contains("fn ") && (s.contains("->") || s.contains("let ") || s.contains("pub "))) ||
            s.contains("impl ") || s.startsWith("use std::") || s.startsWith("#[derive(")
        ) return "rust"

        if (s.startsWith("package ") || (s.contains("func ") && (s.contains(":=") || s.contains("fmt.")))) return "go"

        if (s.contains("#include <") || s.contains("#include \"") || s.contains("std::") || s.contains("int main(")) return "cpp"

        if (s.contains("public class ") || s.contains("private class ") || s.contains("public static void main") ||
            (s.startsWith("namespace ") && s.contains('{'))
        ) return "java"

        if ((s.contains("def ") && s.contains(':')) || (s.startsWith("from ") && s.contains(" import ")) ||
            s.contains("if __name__ ==")
        ) return "python"

        if (s.contains("function ") || s.contains("const ") || s.contains("export interface ") ||
            s.contains("export type ") ||
            (lines >= 2 && s.contains("=>") && (s.contains('{') || s.contains(';'))) ||
            (s.startsWith("import ") && (s.contains(" from ") || s.contains(';')))
        ) return "typescript"

        if (lines >= 2 && s.contains('{') && s.contains('}') &&
            (lower.contains("display:") || lower.contains("background:") || lower.contains("color:") ||
                lower.contains("padding:") || lower.contains("margin:") || lower.contains("border-radius:"))
        ) return "css"

        if (lines >= 2 &&
            lineList.any { l ->
                val t = l.trim()
                t.startsWith("[") && t.endsWith("]") && utf8Len(t) >= 3 && !t.contains(' ')
            } &&
            lineList.any { it.contains(" = ") }
        ) return "toml"

        return null
    }

    fun isBase64Candidate(s: String): Boolean {
        parseDataImageUri(s)?.let { return it.second.isNotEmpty() }
        val len = utf8Len(s)
        if (len < 20 || len % 4 != 0 || s.any { it.isWhitespace() }) return false
        val stripped = s.trimEnd('=')
        val padLen = s.length - stripped.length
        if (padLen > 2 || stripped.isEmpty()) return false
        if (!stripped.all { isAsciiAlnum(it) || it == '+' || it == '/' }) return false
        if (padLen == 0 && stripped.all { isAsciiHex(it) }) return false
        val hasPunct = stripped.any { it == '+' || it == '/' }
        if (padLen == 0 && !hasPunct) {
            val upper = stripped.any { it in 'A'..'Z' }
            val lowerC = stripped.any { it in 'a'..'z' }
            val digit = stripped.any { it in '0'..'9' }
            if (!(upper && lowerC && digit)) return false
        }
        val sampleLen = minOf(s.length, 512) and 3.inv()
        val decoded = decodeStandardB64(s.substring(0, sampleLen)) ?: return false
        if (decoded.size < 8) return false
        if (hasKnownBinaryMagic(decoded)) return true
        val text = strictUtf8(decoded) ?: return false
        val cps = text.codePoints().toArray()
        val total = maxOf(cps.size, 1)
        val printable = cps.count { c ->
            !Character.isISOControl(c) || c == '\n'.code || c == '\r'.code || c == '\t'.code
        }
        return printable * 10 >= total * 9
    }

    fun decodeStandardB64(input: String): ByteArray? {
        val out = java.io.ByteArrayOutputStream(input.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (ch in input) {
            if (ch == '=') break
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+' -> 62
                '/' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    private fun hasKnownBinaryMagic(b: ByteArray): Boolean {
        fun starts(vararg sig: Int) = b.size >= sig.size && sig.indices.all { (b[it].toInt() and 0xFF) == sig[it] }
        return starts(0x89, 'P'.code, 'N'.code, 'G'.code) ||
            starts(0xFF, 0xD8, 0xFF) ||
            starts('G'.code, 'I'.code, 'F'.code, '8'.code) ||
            (b.size >= 12 && String(b, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(b, 8, 4, Charsets.ISO_8859_1) == "WEBP") ||
            starts('%'.code, 'P'.code, 'D'.code, 'F'.code) ||
            starts('P'.code, 'K'.code, 3, 4) ||
            starts(0x1F, 0x8B)
    }

    /** Extracts `(mimeSubtype, base64Body)` from a `data:image/...;base64,...` URI. */
    fun parseDataImageUri(s: String): Pair<String, String>? {
        val rest = s.removePrefixOrNull("data:image/") ?: return null
        val idx = rest.indexOf(";base64,")
        if (idx < 0) return null
        val mime = rest.substring(0, idx)
        val payload = rest.substring(idx + ";base64,".length)
        return if (mime in setOf("png", "jpeg", "jpg", "webp", "gif") && payload.isNotEmpty()) mime to payload else null
    }

    /** Strips tracking query parameters (`utm_*`, `fbclid`, `gclid`, `spm`, `igshid`, `ref`). */
    fun stripTrackingParams(rawUrl: String): String {
        val q = rawUrl.indexOf('?')
        if (q < 0) return rawUrl
        val base = rawUrl.substring(0, q)
        val query = rawUrl.substring(q + 1)
        val hash = query.indexOf('#')
        val queryPart = if (hash >= 0) query.substring(0, hash) else query
        val fragment = if (hash >= 0) query.substring(hash + 1) else null
        val kept = queryPart.split('&').filter { pair ->
            val key = asciiLower(pair.split('=').firstOrNull() ?: "")
            key.isNotEmpty() && !key.startsWith("utm_") &&
                key !in setOf("fbclid", "gclid", "spm", "igshid", "ref")
        }
        val sb = StringBuilder(if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}")
        if (fragment != null) sb.append('#').append(fragment)
        return sb.toString()
    }

    // ---- helpers mirroring Rust std semantics ----

    /** `str::lines()`: split on `\n`, drop one trailing empty line, strip a trailing `\r`. */
    fun rustLines(s: String): List<String> {
        if (s.isEmpty()) return emptyList()
        val parts = s.split('\n').toMutableList()
        if (parts.last().isEmpty()) parts.removeAt(parts.size - 1)
        return parts.map { it.removeSuffix("\r") }
    }

    fun utf8Len(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.code < 0x80 -> n += 1
                c.code < 0x800 -> n += 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                    n += 4; i++
                }
                else -> n += 3
            }
            i++
        }
        return n
    }

    fun asciiLower(s: String): String {
        val chars = CharArray(s.length) { i -> val c = s[i]; if (c in 'A'..'Z') (c + 32) else c }
        return String(chars)
    }

    private fun strictUtf8(b: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun isAsciiHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
    private fun isAsciiAlnum(c: Char) = c in '0'..'9' || c in 'a'..'z' || c in 'A'..'Z'

    /** Rust `f64::from_str` accepts a narrower grammar than Java; reject hex floats and type suffixes. */
    private fun parseF64(raw: String): Double? {
        if (raw.isEmpty() || raw.any { it.isWhitespace() }) return null
        val low = raw.lowercase()
        if (low.endsWith("d") || low.endsWith("f") || low.contains("x")) {
            if (low != "inf" && low != "infinity") return null
        }
        return when (low.trimStart('+', '-')) {
            "inf", "infinity" -> if (low.startsWith("-")) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
            "nan" -> Double.NaN
            else -> raw.toDoubleOrNull()
        }
    }

    private fun parseU8(raw: String): Int? {
        val body = raw.removePrefix("+")
        if (body.isEmpty() || !body.all { it in '0'..'9' }) return null
        val v = body.toIntOrNull() ?: return null
        return if (v in 0..255) v else null
    }

    /** Rust `f64::round() as u8`: half away from zero, saturating cast. */
    private fun roundU8(v: Double): Int {
        if (v.isNaN()) return 0
        val r = if (v >= 0) Math.floor(v + 0.5) else Math.ceil(v - 0.5)
        return r.coerceIn(0.0, 255.0).toInt()
    }

    private fun remEuclid(a: Double, b: Double): Double {
        val r = a % b
        return if (r < 0) r + abs(b) else r
    }

    private fun String.removePrefixOrNull(p: String): String? = if (startsWith(p)) substring(p.length) else null
    private fun String.removeSuffixOrNull(p: String): String? = if (endsWith(p)) substring(0, length - p.length) else null
}
