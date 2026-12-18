package ec.mnexo.conversation

import ec.mnexo.data.settings.TextSize
import ec.mnexo.data.settings.UserSettings
import ec.mnexo.knowledge.KnowledgeService
import ec.mnexo.knowledge.Question
import ec.mnexo.understanding.IntentType
import ec.mnexo.understanding.Understander
import ec.mnexo.understanding.Understanding
import ec.mnexo.understanding.UnderstandingSource

/**
 * Acciones que la app ejecuta tras entender a la persona. Las de riesgo bajo se hacen al instante; las
 * delicadas ([IntentType.sensitive]) solo llegan aquí después de un «sí» claro (ver [ConversationEngine]).
 */
sealed interface AppAction {
    data object None : AppAction
    data object StopSpeaking : AppAction
    data object RepeatLast : AppAction

    /** Baja un nivel la velocidad, la guarda y repite la última frase. */
    data object RepeatSlower : AppAction
    data object OpenSettings : AppAction

    /** Guardar un cambio de preferencias (letra, contraste, velocidad). */
    data class UpdateSettings(val settings: UserSettings) : AppAction

    /** Averiguar algo en internet (fútbol, Wikipedia) y decir la respuesta. Solo lee: no cambia nada. */
    data class LookUp(val question: Question) : AppAction

    /** Borrar el historial de la conversación. Delicada: solo tras confirmar. */
    data object ClearHistory : AppAction
}

/**
 * Una acción delicada a la espera del «sí» de la persona.
 * @param askedAtMs cuándo se preguntó: pasado [ConversationEngine.CONFIRMATION_TIMEOUT_MS] ya no vale.
 */
data class PendingConfirmation(
    val understanding: Understanding,
    val action: AppAction,
    /** Lo que se hará, para la pregunta y para avisar si se cancela ("borre nuestra conversación"). */
    val description: String,
    val doneReply: String,
    val askedAtMs: Long,
)

/**
 * Respuesta de la conversación.
 * @param reply lo que el asistente dice (null = no hablar, por ejemplo tras "cállate").
 */
data class Outcome(val understanding: Understanding, val reply: String?, val action: AppAction)

/** Lo que el asistente recuerda de la conversación para entender frases como "un poco más". */
data class ConversationContext(
    /** Último ajuste hecho (letra más grande, más despacio...), para repetirlo con "más". */
    val lastAdjustment: IntentType? = null,
    /** Acción delicada que espera un «sí» o un «no». */
    val pending: PendingConfirmation? = null,
)

/**
 * Decide qué hacer con cada frase: entiende la intención, prepara la acción y la respuesta.
 * No ejecuta nada por sí mismo (la app lo hace), así se puede probar sin pantalla ni voz.
 */
class ConversationEngine(
    private val understander: Understander,
    private val time: TimeProvider = SystemTime,
    /** Reloj en milisegundos para que la confirmación caduque (en las pruebas se usa uno fijo). */
    private val nowMs: () -> Long = ::currentEpochMillis,
) {
    fun respond(text: String, settings: UserSettings, context: ConversationContext): Pair<Outcome, ConversationContext> =
        respond(understander.understand(text), settings, context)

    /** Igual, pero con una frase ya entendida (por ejemplo, por la IA local del nivel 2). */
    fun respond(
        understanding: Understanding,
        settings: UserSettings,
        context: ConversationContext,
    ): Pair<Outcome, ConversationContext> {
        val pending = context.pending
        if (pending != null) return answerPending(pending, understanding, settings, context)

        // "Un poco más" repite el último ajuste (por ejemplo, agrandar otra vez la letra).
        val intent = if (understanding.intent == IntentType.AGAIN) context.lastAdjustment ?: IntentType.AGAIN else understanding.intent
        val outcome = outcomeFor(intent, understanding, settings)
        val newContext = if (intent in ADJUSTMENTS) context.copy(lastAdjustment = intent) else context

        // Acción delicada: no se hace todavía; se pregunta y se espera el «sí».
        if (intent.sensitive && outcome.action != AppAction.None) {
            val ask = PendingConfirmation(
                understanding = understanding,
                action = outcome.action,
                description = describeSensitive(intent),
                doneReply = outcome.reply ?: "Listo.",
                askedAtMs = nowMs(),
            )
            return Outcome(understanding, question(ask), AppAction.None) to newContext.copy(pending = ask)
        }
        return outcome to newContext
    }

    /**
     * Hay una acción delicada esperando respuesta. Reglas de seguridad:
     * - Solo un «sí» claro entendido por las reglas del equipo la confirma. Si el «sí» vino de una IA
     *   (que pudo adivinar mal) o la frase era dudosa, se vuelve a preguntar.
     * - «No», «para» o «cancela» la cancelan.
     * - Si pasó demasiado tiempo, ya no vale: hay que pedirla otra vez.
     * - Cualquier otra cosa la cancela y se atiende lo nuevo (nunca se queda una acción delicada colgada).
     */
    private fun answerPending(
        pending: PendingConfirmation,
        understanding: Understanding,
        settings: UserSettings,
        context: ConversationContext,
    ): Pair<Outcome, ConversationContext> {
        val cleared = context.copy(pending = null)
        val expired = nowMs() - pending.askedAtMs > CONFIRMATION_TIMEOUT_MS
        fun say(reply: String?, action: AppAction = AppAction.None, ctx: ConversationContext = cleared) =
            Outcome(understanding, reply, action) to ctx

        return when (understanding.intent) {
            IntentType.YES -> when {
                expired -> say("Pasó mucho tiempo y no lo hice. Si todavía quieres que ${pending.description}, pídemelo otra vez.")
                understanding.source == UnderstandingSource.RULES && understanding.confidence >= CLEAR_YES ->
                    say(pending.doneReply, pending.action)
                else -> say(
                    "Para estar seguro, dime solo «sí» o «no». ¿Quieres que ${pending.description}?",
                    ctx = context.copy(pending = pending.copy(askedAtMs = nowMs())),
                )
            }
            IntentType.NO -> say("Está bien, no lo hice.")
            IntentType.STOP -> say(null, AppAction.StopSpeaking)
            // "¿Qué dijiste?": se repite la pregunta y se sigue esperando.
            IntentType.REPEAT, IntentType.REPEAT_SLOWER ->
                if (expired) respond(understanding, settings, cleared) else say(null, actionFor(understanding.intent), ctx = context)
            else -> {
                val (outcome, next) = respond(understanding, settings, cleared)
                val warned = if (expired || outcome.reply == null) outcome.reply else "No hice lo anterior. ${outcome.reply}"
                outcome.copy(reply = warned) to next
            }
        }
    }

    private fun actionFor(intent: IntentType): AppAction =
        if (intent == IntentType.REPEAT_SLOWER) AppAction.RepeatSlower else AppAction.RepeatLast

    private fun question(pending: PendingConfirmation) =
        "¿Quieres que ${pending.description}? Dime «sí» o «no»."

    private fun describeSensitive(intent: IntentType): String = when (intent) {
        IntentType.CLEAR_HISTORY -> "borre nuestra conversación guardada"
        IntentType.CALL -> "haga la llamada"
        IntentType.SEND_MESSAGE -> "envíe el mensaje"
        IntentType.ORDER_FOOD -> "haga el pedido"
        else -> "lo haga"
    }

    private fun outcomeFor(intent: IntentType, understanding: Understanding, settings: UserSettings): Outcome {
        fun say(reply: String?, action: AppAction = AppAction.None) = Outcome(understanding, reply, action)

        /** La respuesta llega después (hay que buscarla); si internet está apagado, se dice cómo encenderlo. */
        fun lookUp(settings: UserSettings, question: Question) =
            if (settings.useInternet) say(null, AppAction.LookUp(question)) else say(KnowledgeService.INTERNET_OFF)
        fun save(changed: UserSettings, reply: String) = say(reply, AppAction.UpdateSettings(changed))

        /** Respuesta honesta para lo que todavía no sabe hacer: nunca finge haberlo hecho. */
        fun notYet(what: String): Outcome {
            val forWhom = understanding.slots["contacto"]?.let { " (entendí que es para $it)" }.orEmpty()
            return say(
                "Todavía no sé $what$forWhom, pero lo estoy aprendiendo. " +
                    "Por ahora puedo repetir, hablar más despacio o cambiar el tamaño de la letra.",
            )
        }

        return when (intent) {
            IntentType.STOP -> say(null, AppAction.StopSpeaking)
            IntentType.REPEAT -> say(null, AppAction.RepeatLast)

            // "No entendí" / "más despacio": repetir lo último, más lento (y dejarlo así).
            IntentType.REPEAT_SLOWER -> say(null, AppAction.RepeatSlower)

            IntentType.SPEAK_FASTER -> {
                val faster = settings.speechRate.faster()
                if (faster == settings.speechRate) {
                    say("Ya hablo lo más rápido que puedo.")
                } else {
                    save(settings.copy(speechRate = faster), "De acuerdo, hablaré un poco más rápido.")
                }
            }

            IntentType.TEXT_BIGGER -> {
                val bigger = TextSize.entries.getOrNull(settings.textSize.ordinal + 1)
                if (bigger == null) {
                    say("Las letras ya están en el tamaño más grande. También puedo activar el alto contraste.")
                } else {
                    save(settings.copy(textSize = bigger), "Listo, puse las letras más grandes.")
                }
            }

            IntentType.TEXT_SMALLER -> {
                val smaller = TextSize.entries.getOrNull(settings.textSize.ordinal - 1)
                if (smaller == null) {
                    say("Las letras ya están en el tamaño más pequeño.")
                } else {
                    save(settings.copy(textSize = smaller), "Listo, puse las letras más pequeñas.")
                }
            }

            IntentType.CONTRAST_ON ->
                if (settings.highContrast) {
                    say("El alto contraste ya está activado.")
                } else {
                    save(settings.copy(highContrast = true), "Listo, activé el alto contraste.")
                }

            IntentType.CONTRAST_OFF ->
                if (!settings.highContrast) {
                    say("El alto contraste ya está desactivado.")
                } else {
                    save(settings.copy(highContrast = false), "Listo, volví a los colores normales.")
                }

            IntentType.OPEN_SETTINGS -> say("Abro los ajustes.", AppAction.OpenSettings)
            IntentType.CLEAR_HISTORY -> say("Listo, borré nuestra conversación.", AppAction.ClearHistory)
            IntentType.WHAT_TIME -> say(SpanishClock.time(time.now()))
            IntentType.WHAT_DATE -> say(SpanishClock.date(time.now()))
            IntentType.WHO_ARE_YOU -> say("Me llamo ${settings.assistantName}. Soy tu asistente y estoy aquí para ayudarte.")
            IntentType.HELP -> say(HELP_TEXT)

            IntentType.SPORTS_RESULT -> lookUp(settings, Question.Sports(understanding.text, understanding.slots["equipo"]))
            // Si la IA en la nube ya trajo la respuesta, se dice; si no, se busca en Wikipedia.
            IntentType.GENERAL_QUESTION -> understanding.slots["respuesta"]?.let { say(it) }
                ?: lookUp(settings, Question.General(understanding.text, understanding.slots["tema"]))

            IntentType.CHAT -> say(
                understanding.slots["respuesta"]
                    ?: "Aquí estoy contigo. Puedes preguntarme lo que quieras, o pedirme cómo quedó tu equipo.",
            )

            IntentType.GREETING -> {
                val name = settings.userName.takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty()
                say("¡Hola$name! ¿En qué te ayudo?")
            }

            IntentType.THANKS -> say("Con mucho gusto. ¿Necesitas algo más?")
            IntentType.YES -> say("De acuerdo. ¿Qué necesitas?")
            IntentType.NO -> say("Está bien. Aquí estaré cuando me necesites.")
            IntentType.AGAIN -> say("¿Qué quieres que haga otra vez? Por ejemplo: letras más grandes o más despacio.")

            IntentType.CREATE_DOCUMENT -> notYet("crear cartas y documentos")
            IntentType.CREATE_SURVEY -> notYet("crear encuestas")
            IntentType.CALL -> notYet("hacer llamadas")
            IntentType.SEND_MESSAGE -> notYet("enviar mensajes")
            IntentType.ORDER_FOOD -> notYet("ayudarte a pedir comida")
            IntentType.OPEN_APP -> notYet("abrir otras aplicaciones")

            IntentType.UNKNOWN -> say(
                "No entendí «${understanding.text}». Puedes decirme, por ejemplo: «repite», «más despacio», " +
                    "«letras más grandes» o «¿qué puedes hacer?».",
            )
        }
    }

    companion object {
        /** Tiempo para responder «sí» a una acción delicada. Después hay que volver a pedirla. */
        const val CONFIRMATION_TIMEOUT_MS = 60_000L

        /** Un «sí» confirma solo si es claro: la regla explicó al menos la mitad de la frase. */
        private const val CLEAR_YES = 0.5f

        private val ADJUSTMENTS = setOf(
            IntentType.TEXT_BIGGER, IntentType.TEXT_SMALLER, IntentType.REPEAT_SLOWER, IntentType.SPEAK_FASTER,
        )

        private const val HELP_TEXT = "Puedo decirte cómo quedó un partido de fútbol, por ejemplo: «¿cómo quedó Barcelona?», " +
            "y responder preguntas como «¿quién fue Eloy Alfaro?». También puedo repetir lo que dije, hablar más " +
            "despacio o más rápido, poner las letras más grandes, activar el alto contraste, y decirte la hora y la fecha. " +
            "Pronto podré crear cartas, hacer llamadas y más."
    }
}
