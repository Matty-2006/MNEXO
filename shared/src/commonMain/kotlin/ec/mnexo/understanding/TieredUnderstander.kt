package ec.mnexo.understanding

/**
 * Comprensión escalonada (§3.3 del plan):
 * 1. El nivel 1 (reglas) responde al instante. Si está seguro, se usa su respuesta y la IA ni se consulta.
 * 2. Si duda, se pregunta a la IA local (nivel 2), si está lista y la persona no la apagó.
 * 3. Si la IA falla, tarda o responde algo inválido, se usa lo que dijo el nivel 1.
 * Así la persona nunca queda bloqueada.
 *
 * @param enabled la persona o el familiar pueden apagar la IA en Ajustes.
 */
class TieredUnderstander(
    private val basic: Understander,
    private val localAi: LocalAi,
    private val enabled: () -> Boolean,
) {
    /** ¿La respuesta tardará (se consultará la IA)? Sirve para mostrar "Pensando…" solo cuando hace falta. */
    fun willAskLocalAi(quick: Understanding): Boolean =
        needsHelp(quick) && enabled() && localAi.status.value is LocalAiStatus.Ready

    fun quick(text: String): Understanding = basic.understand(text)

    suspend fun understand(text: String): Understanding = refine(quick(text))

    /** Completa la respuesta del nivel 1 con la IA, si hace falta y se puede. */
    suspend fun refine(quick: Understanding): Understanding {
        if (!willAskLocalAi(quick)) return quick
        return localAi.understand(quick.text) ?: quick
    }

    companion object {
        /**
         * Desde qué confianza se confía en las reglas sin preguntar a la IA. Con 0,5 la regla explicó al
         * menos la mitad de la frase ("repite lo que dijiste"); por debajo suele ser una palabra suelta
         * dentro de una frase larga ("mi nieto trajo pollo para el almuerzo").
         */
        const val RULES_ARE_SURE = 0.5f

        fun needsHelp(quick: Understanding): Boolean = when {
            // "Para", "cállate": se obedece al instante, sin esperar a ninguna IA.
            quick.intent == IntentType.STOP -> false
            quick.intent == IntentType.UNKNOWN -> true
            else -> quick.confidence < RULES_ARE_SURE
        }
    }
}
