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
    /** Cerebro en la nube (Gemini): el más inteligente, si hay internet, clave y la persona no lo apagó. */
    private val cloud: GeminiBrain? = null,
    private val cloudEnabled: () -> Boolean = { false },
    private val assistantName: () -> String = { "MNEXO" },
    private val nowMs: () -> Long = { 0L },
    /** La IA del equipo (nivel 2) está encendida en Ajustes. Va al final para poder escribirla como `{ ... }`. */
    private val enabled: () -> Boolean,
) {
    fun willAskLocalAi(quick: Understanding): Boolean =
        needsHelp(quick) && enabled() && localAi.status.value is LocalAiStatus.Ready

    /**
     * ¿Se consultará la nube? Si las reglas dudan, o si es una pregunta abierta (la nube la responde
     * mejor que Wikipedia). "Para" y las órdenes claras nunca esperan a internet.
     */
    fun willAskCloud(quick: Understanding): Boolean =
        (needsHelp(quick) || quick.intent == IntentType.GENERAL_QUESTION) &&
            cloud != null && cloudEnabled() && cloud.isAvailable(nowMs())

    /** ¿La respuesta tardará (se consultará alguna IA)? Sirve para mostrar "Pensando…" solo cuando hace falta. */
    fun willThink(quick: Understanding): Boolean = willAskCloud(quick) || willAskLocalAi(quick)

    fun quick(text: String): Understanding = basic.understand(text)

    suspend fun understand(text: String): Understanding = refine(quick(text))

    /**
     * Completa la respuesta del nivel 1: primero la nube (si se puede), luego la IA del equipo,
     * y si ninguna responde, queda lo que dijeron las reglas.
     */
    suspend fun refine(quick: Understanding, recent: List<RecentTurn> = emptyList()): Understanding {
        if (willAskCloud(quick)) {
            cloud?.interpret(quick.text, recent, assistantName(), nowMs())?.let { return it }
        }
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
