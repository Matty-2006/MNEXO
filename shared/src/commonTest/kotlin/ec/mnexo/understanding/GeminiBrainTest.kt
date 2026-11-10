package ec.mnexo.understanding

import ec.mnexo.conversation.ConversationContext
import ec.mnexo.conversation.ConversationEngine
import ec.mnexo.conversation.TimeProvider
import ec.mnexo.data.settings.UserSettings
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Prueba el cerebro en la nube con un Google simulado: no se envía nada a internet. */
class GeminiBrainTest {

    private val time = TimeProvider { LocalDateTime(2026, 11, 9, 19, 0) }

    /** Google simulado: responde con el código y el texto indicados, y anota lo que recibió. */
    private class FakeGoogle(var code: Int = 200, var modelText: String = """{"intencion":"UNKNOWN"}""") : JsonPoster {
        val calls = mutableListOf<Triple<String, Map<String, String>, String>>()
        override suspend fun post(url: String, headers: Map<String, String>, body: String): HttpReply {
            calls += Triple(url, headers, body)
            val text = JsonPrimitive(modelText).toString()
            return HttpReply(code, """{"candidates":[{"content":{"parts":[{"text":$text}],"role":"model"}}]}""")
        }
    }

    private fun brain(google: FakeGoogle, key: String? = "clave-de-prueba") = GeminiBrain(google, { key }, time)

    @Test
    fun entiendeFrasesConFaltasYTraeLaRespuesta() = runTest {
        val google = FakeGoogle(modelText = """{"intencion":"GENERAL_QUESTION","respuesta":"La capital de Australia es Camberra."}""")

        val result = brain(google).interpret("kual es la kapital de australia", emptyList(), "MNEXO", 0)!!

        assertEquals(IntentType.GENERAL_QUESTION, result.intent)
        assertEquals("La capital de Australia es Camberra.", result.slots["respuesta"])
        assertEquals(UnderstandingSource.CLOUD_AI, result.source)
        // La clave va en la cabecera, nunca en la dirección (no queda en registros).
        val (url, headers, body) = google.calls.single()
        assertTrue(url.endsWith("models/gemini-3.5-flash-lite:generateContent"), url)
        assertEquals("clave-de-prueba", headers["x-goog-api-key"])
        assertTrue("clave-de-prueba" !in url)
        assertTrue("kual es la kapital de australia" in body)
    }

    @Test
    fun enviaElContextoRecienteParaSobreentender() = runTest {
        val google = FakeGoogle(modelText = """{"intencion":"SPORTS_RESULT","equipo":"Emelec"}""")
        val recent = listOf(RecentTurn(true, "cómo quedó Barcelona"), RecentTurn(false, "Ayer, Barcelona SC empató 1 a 1."))

        val result = brain(google).interpret("¿y el bombillo?", recent, "MNEXO", 0)!!

        assertEquals(IntentType.SPORTS_RESULT, result.intent)
        assertEquals("Emelec", result.slots["equipo"])
        val text = Json.parseToJsonElement(google.calls.single().third).jsonObject["contents"]!!.jsonArray[0]
            .jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue("Persona: cómo quedó Barcelona" in text && "Asistente: Ayer, Barcelona SC" in text, text)
    }

    @Test
    fun noLeeLaClaveAlCrearse() {
        // La app crea el cerebro antes de tener los ajustes: leer la clave en ese momento la hacía caer.
        GeminiBrain(FakeGoogle(), apiKey = { error("todavía no hay ajustes") }, time = time)
    }

    @Test
    fun sinClaveNoSeEnviaNada() = runTest {
        val google = FakeGoogle()
        val brain = brain(google, key = "")

        assertNull(brain.interpret("hola", emptyList(), "MNEXO", 0))
        assertTrue(google.calls.isEmpty())
        assertEquals(CloudStatus.NoKey, brain.status.value)
    }

    @Test
    fun siSeAcabaElCupoDescansaUnaHora() = runTest {
        val google = FakeGoogle(code = 429)
        val brain = brain(google)

        assertNull(brain.interpret("hola", emptyList(), "MNEXO", nowMs = 0))
        assertEquals(CloudStatus.QuotaExceeded, brain.status.value)
        assertNull(brain.interpret("hola", emptyList(), "MNEXO", nowMs = 30 * 60_000L))
        assertEquals(1, google.calls.size, "No insiste mientras está agotado")

        google.code = 200
        brain.interpret("hola", emptyList(), "MNEXO", nowMs = 61 * 60_000L)
        assertEquals(2, google.calls.size, "Pasada una hora vuelve a intentar")
        assertEquals(CloudStatus.Ready, brain.status.value)
    }

    @Test
    fun unaClaveMalaSeAvisa() = runTest {
        val brain = brain(FakeGoogle(code = 403))
        assertNull(brain.interpret("hola", emptyList(), "MNEXO", 0))
        assertEquals(CloudStatus.BadKey, brain.status.value)
    }

    @Test
    fun siGoogleRetiraUnModeloPasaAlSiguiente() = runTest {
        var first = true
        val calls = mutableListOf<String>()
        val poster = JsonPoster { url, _, _ ->
            calls += url
            if (first) {
                first = false
                HttpReply(404, "")
            } else {
                HttpReply(200, """{"candidates":[{"content":{"parts":[{"text":"{\"intencion\":\"WHAT_TIME\"}"}]}}]}""")
            }
        }

        val result = GeminiBrain(poster, { "k" }, time).interpret("qe ora es", emptyList(), "MNEXO", 0)

        assertEquals(IntentType.WHAT_TIME, result?.intent)
        assertTrue(calls[1].contains("gemini-3.1-flash-lite"), calls[1])
    }

    @Test
    fun respuestasRarasSeDescartan() {
        assertNull(GeminiBrain.parseReply("""{"candidates":[]}""", "x"))
        assertNull(GeminiBrain.parseReply("""{"candidates":[{"content":{"parts":[{"text":"hola"}]}}]}""", "x"))
        assertNull(GeminiBrain.parseReply("""{"candidates":[{"content":{"parts":[{"text":"{\"intencion\":\"BORRAR\"}"}]}}]}""", "x"))
        // La respuesta solo se acepta para preguntas y conversación, no para acciones.
        val action = GeminiBrain.parseReply(
            """{"candidates":[{"content":{"parts":[{"text":"{\"intencion\":\"TEXT_BIGGER\",\"respuesta\":\"ok\"}"}]}}]}""", "x",
        )!!
        assertEquals(emptyMap(), action.slots)
    }

    @Test
    fun conLaRespuestaDeLaNubeElMotorLaDiceSinBuscar() {
        val engine = ConversationEngine(RuleBasedUnderstander(), time)
        val chat = Understanding(IntentType.CHAT, 0.9f, "me siento sola", mapOf("respuesta" to "Aquí estoy contigo, Rosa."))
        val (outcome, _) = engine.respond(chat, UserSettings(), ConversationContext())
        assertEquals("Aquí estoy contigo, Rosa.", outcome.reply)

        val question = Understanding(IntentType.GENERAL_QUESTION, 0.9f, "capital de australia", mapOf("respuesta" to "Es Camberra."))
        assertEquals("Es Camberra.", engine.respond(question, UserSettings(), ConversationContext()).first.reply)
    }

    @Test
    fun laNubeSeConsultaAntesQueLaIaLocalYSiFallaSigueLaLocal() = runTest {
        val google = FakeGoogle(code = 500)
        val local = FakeLocalAi(answer = IntentType.TEXT_BIGGER)
        val tiered = TieredUnderstander(
            RuleBasedUnderstander(), local, cloud = brain(google), cloudEnabled = { true }, enabled = { true },
        )

        val result = tiered.understand("oiga no alcanzo a distinguir lo que sale escrito")

        assertEquals(1, google.calls.size, "Primero la nube")
        assertEquals(IntentType.TEXT_BIGGER, result.intent, "Falló la nube: respondió la IA del equipo")
        // "Para" nunca espera a ninguna IA.
        assertEquals(IntentType.STOP, tiered.understand("para").intent)
        assertEquals(1, google.calls.size)
    }
}
