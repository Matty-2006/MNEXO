package ec.mnexo.listening

import ec.mnexo.understanding.TextMatching

/**
 * Reconoce cuándo la persona llama al asistente por su nombre ("Oye MNEXO", "MNEXO, repite"...).
 * El oído no conoce la palabra "MNEXO" y la escribe de varias formas ("nexo", "mi nexo", "emnexo"),
 * así que se compara con tolerancia. El nombre tiene que estar al comienzo de la frase: si alguien
 * lo menciona a mitad de una conversación, no cuenta como llamado.
 */
object WakeWord {

    /** [command] = lo que dijo después del nombre (vacío si solo lo llamó). */
    data class Call(val command: String)

    /** Cuántas palabras se aceptan antes del nombre ("oye", "hola", "a ver"...). */
    private const val MAX_WORDS_BEFORE = 2

    /** Qué tan parecida tiene que ser la palabra oída al nombre (1 = idéntica). */
    private const val MIN_SIMILARITY = 0.79f

    fun find(text: String, assistantName: String): Call? {
        // Palabras originales (para devolver la orden tal cual) y su forma comparable.
        val original = text.split(Regex("\\s+")).filter { TextMatching.normalize(it).isNotEmpty() }
        val words = original.map { TextMatching.normalize(it).replace(" ", "") }
        val forms = spokenForms(assistantName)
        if (forms.isEmpty()) return null

        for (start in 0..minOf(MAX_WORDS_BEFORE, words.lastIndex)) {
            // El nombre puede llegar partido en varias palabras ("mi nexo"): se prueban 1 a 3 juntas.
            for (length in 1..3) {
                if (start + length > words.size) break
                val candidate = words.subList(start, start + length).joinToString("")
                if (forms.any { TextMatching.similarity(candidate, it) >= MIN_SIMILARITY }) {
                    val command = original.drop(start + length).joinToString(" ")
                        .trimStart(',', '.', ' ', ';', ':').trim()
                    return Call(command)
                }
            }
        }
        return null
    }

    /** Formas en que se pronuncia el nombre. "MNEXO" se dice "emnexo" (y el oído a veces solo oye "nexo"). */
    internal fun spokenForms(assistantName: String): List<String> {
        val name = TextMatching.normalize(assistantName).replace(" ", "")
        if (name.length < 3) return emptyList()
        return buildList {
            add(name)
            // Nombres que empiezan con dos consonantes que no se pronuncian juntas en español: se dice una "e" antes.
            if (name.length > 2 && name[0] !in VOWELS && name[1] !in VOWELS && name.take(2) !in SPANISH_CLUSTERS) {
                add("e$name")
                add(name.drop(1))
            }
        }
    }

    private const val VOWELS = "aeiou"

    /** Pares de consonantes con los que sí empiezan palabras en español ("Bruno", "Clara", "Pedro"...). */
    private val SPANISH_CLUSTERS = setOf(
        "bl", "br", "cl", "cr", "dr", "fl", "fr", "gl", "gr", "pl", "pr", "tr", "ch", "ll",
    )
}
