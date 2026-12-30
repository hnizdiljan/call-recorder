package cz.hnizdil.callrecorder.local

import java.text.Normalizer

/**
 * Slova ze slovníčku uživatele, kterým [TdtDecoder] při skládání textu dá přednost. Porovnává po písmenech, protože stejné
 * slovo umí model složit různě („food·ora“, „f·o·od·ora“). Koncová samohláska se nevyžaduje, ať projdou i jiné pády
 * („foodoru“).
 */
class WordBoost(private val tokens: Map<Int, String>, words: List<String>) {
    /** Místo uvnitř slova ze slovníčku. */
    class Node {
        internal val next = HashMap<Char, Node>()
        /** Od tohoto místa už je slovo celé, zbývá nejvýš koncovka. */
        var complete = false
            internal set
        /** Tokeny, kterými slovo odtud pokračuje, a kam vedou. */
        internal val follow = HashMap<Int, Node>()
        internal var ready = false
    }

    private val root = Node()

    init {
        for (word in words.flatMap { it.split(NOT_LETTERS) }) {
            val stem = word.lowercase().let { if (endsWithVowel(it)) it.dropLast(1) else it }
            if (stem.length < MIN_STEM) continue
            var node = root
            for (c in "$WORD_START$stem") node = node.next.getOrPut(c, ::Node)
            node.complete = true
        }
    }

    private fun endsWithVowel(word: String) = Normalizer.normalize(word.takeLast(1), Normalizer.Form.NFD).take(1) in VOWELS

    /** Tokeny, kterými slovo ze slovníčku pokračuje z místa [at], od nejlepšího; jen ty o málo horší než [best]. Null = začíná. */
    fun candidates(logits: FloatArray, best: Int, at: Node?): List<Int> =
        follow(at).keys.filter { logits[it] + STRENGTH > logits[best] }.sortedByDescending { logits[it] }.take(MAX_TRIES)

    /** Kam ve slově ze slovníčku vede token [id] z místa [at], null = od začátku slova; vrací null, když jím slovo nepokračuje. */
    fun after(at: Node?, id: Int): Node? = follow(at)[id]

    private fun follow(at: Node?): Map<Int, Node> {
        val node = at ?: root
        if (!node.ready) {
            for ((id, token) in tokens) {
                var to = node
                var matched = 0
                for (c in token.lowercase()) { to = to.next[c] ?: break; matched++ }
                if (matched == token.length || matched > 0 && to.complete && token.drop(matched).all(Char::isLetter)) node.follow[id] = to
            }
            node.ready = true
        }
        return node.follow
    }

    private companion object {
        /** O kolik smí být token horší než nejlepší; vyzkoušené na hovorech, vyšší hodnoty už přepisují jiná slova. */
        const val STRENGTH = 6f
        const val WORD_START = '\u2581'
        /** Kolik začátků slova se vyzkouší; ten nejlepší nemusí dojít do konce. */
        const val MAX_TRIES = 3
        /** Kratší slova by se našla kdekoli. */
        const val MIN_STEM = 4
        val VOWELS = setOf("a", "e", "i", "o", "u", "y")
        val NOT_LETTERS = Regex("[^\\p{L}]+")
    }
}
