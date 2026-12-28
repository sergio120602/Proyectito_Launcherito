package io.github.sergio120602.launcherito.data

import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min

/**
 * Parecido entre lo que se escribe en un buscador y un título o un artista, para encontrar algo
 * aunque esté mal escrito ("nitewich" → "Nightwish"). No distingue mayúsculas, tildes ni signos.
 */
object SimilarText {
    /** Desde este parecido se enseña una canción como «parecida» (0: nada que ver, 1: igual). */
    const val SIMILAR = 0.55

    /**
     * De 0 a 1: cuánto se parecen, de media, las palabras buscadas a la palabra más parecida del texto.
     * También se compara todo junto, por si solo sobra o falta un espacio ("night wish").
     */
    fun score(query: String, text: String): Double {
        val wanted = words(query)
        val words = words(text)
        if (wanted.isEmpty() || words.isEmpty()) return 0.0
        // Las palabras largas dicen más que "de" o "la": cuentan según sus letras.
        val sum = wanted.sumOf { word -> word.length * words.maxOf { wordScore(word, it) } }
        val byWords = sum / wanted.sumOf { it.length }
        return max(byWords, wordScore(wanted.joinToString(""), words.joinToString("")))
    }

    private fun wordScore(wanted: String, word: String): Double {
        val whole = closeness(wanted, word)
        // A medio escribir: se compara con el principio de la palabra, y vale un poco menos.
        return if (wanted.length >= 4 && word.length > wanted.length) max(whole, 0.95 * closeness(wanted, word.take(wanted.length)))
        else whole
    }

    private fun closeness(a: String, b: String): Double = 1 - distance(a, b).toDouble() / max(a.length, b.length)

    /** Letras que hay que cambiar, poner, quitar o intercambiar con la de al lado para pasar de una a otra. */
    private fun distance(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
            if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
        }
        return d[a.length][b.length]
    }

    private fun words(text: String): List<String> = buildString(text.length) {
        for (c in Normalizer.normalize(text, Normalizer.Form.NFD)) {
            if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(if (c.isLetterOrDigit()) c.lowercaseChar() else ' ')
        }
    }.split(' ').filter { it.isNotEmpty() }
}
