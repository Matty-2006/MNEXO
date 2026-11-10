package ec.mnexo.knowledge

import ec.mnexo.conversation.AppAction
import ec.mnexo.conversation.ConversationContext
import ec.mnexo.conversation.ConversationEngine
import ec.mnexo.conversation.SpanishClock
import ec.mnexo.conversation.TimeProvider
import ec.mnexo.data.settings.UserSettings
import ec.mnexo.understanding.IntentType
import ec.mnexo.understanding.RuleBasedUnderstander
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Preguntas reales: cómo se reconocen sin IA, qué decide el motor y cómo se dicen las fechas. */
class RealQuestionsTest {

    private val rules = RuleBasedUnderstander()
    private val engine = ConversationEngine(rules, TimeProvider { LocalDateTime(2026, 11, 9, 19, 0) })

    @Test
    fun lasReglasReconocenPreguntasDeFutbol() {
        listOf(
            "¿cómo quedó el Barcelona?", "quién ganó el clásico", "cuánto va el partido de Emelec",
            "contra quién juega Liga de Quito", "resultado de la Tri",
        ).forEach { assertEquals(IntentType.SPORTS_RESULT, rules.understand(it).intent, it) }
    }

    @Test
    fun lasReglasReconocenPreguntasAbiertasSinRomperLasDemas() {
        listOf("¿quién fue Eloy Alfaro?", "qué es la fotosíntesis", "cuál es la capital de Australia")
            .forEach { assertEquals(IntentType.GENERAL_QUESTION, rules.understand(it).intent, it) }
        // Una frase larga que EMPIEZA como pregunta es una pregunta: no hace falta preguntarle a la IA.
        val moon = rules.understand("en qué año llegó el hombre a la luna")
        assertEquals(IntentType.GENERAL_QUESTION, moon.intent)
        assertEquals(1f, moon.confidence)
        // Las preguntas que ya sabía responder siguen igual.
        assertEquals(IntentType.WHAT_TIME, rules.understand("qué hora es").intent)
        assertEquals(IntentType.WHO_ARE_YOU, rules.understand("quién eres").intent)
        assertEquals(IntentType.HELP, rules.understand("qué puedes hacer").intent)
        assertEquals(IntentType.WHAT_DATE, rules.understand("qué día es hoy").intent)
    }

    @Test
    fun conInternetElMotorPideBuscarYNoContestaTodavia() {
        val (outcome, _) = engine.respond("¿cómo quedó el Barcelona?", UserSettings(), ConversationContext())

        assertNull(outcome.reply)
        assertEquals(AppAction.LookUp(Question.Sports("¿cómo quedó el Barcelona?")), outcome.action)
    }

    @Test
    fun sinInternetExplicaComoEncenderlo() {
        val (outcome, _) = engine.respond("quién fue Eloy Alfaro", UserSettings(useInternet = false), ConversationContext())

        assertEquals(KnowledgeService.INTERNET_OFF, outcome.reply)
        assertEquals(AppAction.None, outcome.action)
    }

    @Test
    fun lasFechasSeDicenComoLasDiceUnaPersona() {
        val today = LocalDate(2026, 11, 9) // lunes
        assertEquals("hoy", SpanishClock.relativeDay(today, today))
        assertEquals("ayer", SpanishClock.relativeDay(LocalDate(2026, 11, 8), today))
        assertEquals("mañana", SpanishClock.relativeDay(LocalDate(2026, 11, 10), today))
        assertEquals("el sábado", SpanishClock.relativeDay(LocalDate(2026, 11, 7), today))
        assertEquals("el domingo 22 de noviembre", SpanishClock.relativeDay(LocalDate(2026, 11, 22), today))
        assertEquals("a las 3 y media de la tarde", SpanishClock.atTime(LocalDateTime(2026, 11, 9, 15, 30)))
        assertEquals("a la 1 en punto de la tarde", SpanishClock.atTime(LocalDateTime(2026, 11, 9, 13, 0)))
    }
}
