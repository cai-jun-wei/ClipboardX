package com.clipboardx.core

import java.text.Normalizer

/**
 * Small fzf/nucleo-style fuzzy scorer. The desktop uses `nucleo-matcher` with
 * `AtomKind::Fuzzy`, case-insensitive matching and smart normalization; this keeps the same
 * score constants (16 per matched char, boundary/camel/consecutive bonuses, gap penalties)
 * so the desktop's "fuzzy-only hit" threshold (`max(18 * chars, 32)`) behaves the same way.
 */
object FuzzyMatcher {
    private const val SCORE_MATCH = 16
    private const val PENALTY_GAP_START = 3
    private const val PENALTY_GAP_EXTENSION = 1
    private const val BONUS_BOUNDARY = SCORE_MATCH / 2
    private const val BONUS_NON_WORD = SCORE_MATCH / 2
    private const val BONUS_CAMEL123 = BONUS_BOUNDARY - PENALTY_GAP_START
    private const val BONUS_CONSECUTIVE = PENALTY_GAP_START + PENALTY_GAP_EXTENSION
    private const val BONUS_FIRST_CHAR_MULTIPLIER = 2
    private const val BONUS_BOUNDARY_WHITE = BONUS_BOUNDARY + 2
    private const val BONUS_BOUNDARY_DELIMITER = BONUS_BOUNDARY + 1
    private const val MAX_HAYSTACK = 4096

    private enum class CharClass { Whitespace, NonWord, Delimiter, Lower, Upper, Letter, Number }

    private fun classOf(c: Char): CharClass = when {
        c in 'a'..'z' -> CharClass.Lower
        c in 'A'..'Z' -> CharClass.Upper
        c in '0'..'9' -> CharClass.Number
        c.isWhitespace() -> CharClass.Whitespace
        c in "/,:;|" -> CharClass.Delimiter
        c.code < 128 -> CharClass.NonWord
        c.isLowerCase() -> CharClass.Lower
        c.isUpperCase() -> CharClass.Upper
        c.isDigit() -> CharClass.Number
        c.isLetter() -> CharClass.Letter
        else -> CharClass.NonWord
    }

    private fun isWord(c: CharClass) =
        c == CharClass.Lower || c == CharClass.Upper || c == CharClass.Letter || c == CharClass.Number

    private fun bonusFor(prev: CharClass, cur: CharClass): Int {
        if (isWord(cur)) {
            when (prev) {
                CharClass.Whitespace -> return BONUS_BOUNDARY_WHITE
                CharClass.Delimiter -> return BONUS_BOUNDARY_DELIMITER
                CharClass.NonWord -> return BONUS_BOUNDARY
                else -> {}
            }
        }
        if ((prev == CharClass.Lower && cur == CharClass.Upper) ||
            (prev != CharClass.Number && cur == CharClass.Number)
        ) return BONUS_CAMEL123
        return when (cur) {
            CharClass.Whitespace -> BONUS_BOUNDARY_WHITE
            CharClass.NonWord -> BONUS_NON_WORD
            else -> 0
        }
    }

    private fun normalize(c: Char): Char {
        if (c.code < 128) return c.lowercaseChar()
        val d = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        val base = d.firstOrNull { Character.getType(it) != Character.NON_SPACING_MARK.toInt() } ?: c
        return base.lowercaseChar()
    }

    /**
     * Scores [pattern] against [haystack]. The pattern is split on whitespace into atoms; every
     * atom must match as a subsequence, and the result is the sum of the atom scores.
     */
    fun score(pattern: String, haystack: String): Int? {
        val atoms = pattern.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (atoms.isEmpty()) return 0
        val hay = if (haystack.length > MAX_HAYSTACK) haystack.substring(0, MAX_HAYSTACK) else haystack
        val bonus = IntArray(hay.length)
        var prev = CharClass.Whitespace
        for (j in hay.indices) {
            val cls = classOf(hay[j])
            bonus[j] = bonusFor(prev, cls)
            prev = cls
        }
        val norm = CharArray(hay.length) { normalize(hay[it]) }
        var total = 0
        for (atom in atoms) {
            total += scoreAtom(CharArray(atom.length) { normalize(atom[it]) }, norm, bonus) ?: return null
        }
        return total
    }

    private fun scoreAtom(pat: CharArray, hay: CharArray, bonus: IntArray): Int? {
        val m = pat.size
        val n = hay.size
        if (m == 0) return 0
        if (m > n) return null
        // Quick subsequence check.
        var pi = 0
        for (c in hay) if (pi < m && c == pat[pi]) pi++
        if (pi < m) return null

        val neg = Int.MIN_VALUE / 4
        var prevScore = IntArray(n) { neg }
        var prevRun = IntArray(n)
        for (i in 0 until m) {
            val cur = IntArray(n) { neg }
            val run = IntArray(n)
            var gapBest = neg
            for (j in i until n) {
                if (i > 0 && j >= 2) {
                    gapBest = maxOf(gapBest - PENALTY_GAP_EXTENSION, prevScore[j - 2] - PENALTY_GAP_START)
                } else if (i > 0) {
                    gapBest -= PENALTY_GAP_EXTENSION
                }
                if (hay[j] != pat[i]) continue
                if (i == 0) {
                    cur[j] = SCORE_MATCH + bonus[j] * BONUS_FIRST_CHAR_MULTIPLIER
                    run[j] = bonus[j]
                    continue
                }
                var best = neg
                var bestRun = bonus[j]
                if (j >= 1 && prevScore[j - 1] > neg) {
                    val runBonus = maxOf(prevRun[j - 1], BONUS_CONSECUTIVE)
                    val b = maxOf(bonus[j], runBonus)
                    val s = prevScore[j - 1] + SCORE_MATCH + b
                    if (s > best) {
                        best = s
                        bestRun = if (bonus[j] >= BONUS_BOUNDARY && bonus[j] > runBonus) bonus[j] else runBonus
                    }
                }
                if (gapBest > neg) {
                    val s = gapBest + SCORE_MATCH + bonus[j]
                    if (s > best) {
                        best = s
                        bestRun = bonus[j]
                    }
                }
                cur[j] = best
                run[j] = bestRun
            }
            prevScore = cur
            prevRun = run
        }
        val best = prevScore.max()
        return if (best <= neg) null else maxOf(best, 0)
    }
}
