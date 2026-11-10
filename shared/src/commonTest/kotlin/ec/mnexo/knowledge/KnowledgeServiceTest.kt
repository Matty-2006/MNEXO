package ec.mnexo.knowledge

import ec.mnexo.understanding.FakeLocalAi
import ec.mnexo.understanding.LocalAi
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
class KnowledgeServiceTest {

    private val alfaroSearch = """{"query":{"search":[{"title":"Eloy Alfaro"},{"title":"Eloy Alfaro (desambiguación)"}]}}"""
    private val alfaroSummary = """{"type":"standard","title":"Eloy Alfaro","extract":"José Eloy Alfaro Delgado fue un """ +
        """militar y político ecuatoriano. Fue presidente de Ecuador en dos ocasiones. Lideró la Revolución Liberal."}"""

    private class FakeWeb(val pages: Map<String, String>, val offline: Boolean = false) : JsonFetcher {
        val requested = mutableListOf<String>()
        override suspend fun get(url: String): String {
            requested += url
            if (offline) throw IllegalStateException("sin conexión")
            return pages.entries.firstOrNull { it.key in url }?.value ?: """{"query":{"search":[]}}"""
        }
    }

    private fun service(web: JsonFetcher, ai: LocalAi = FakeLocalAi(ready = false)) =
        KnowledgeService(web, ai, { Instant.parse("2026-11-10T00:00:00Z") }, TimeZone.of("America/Guayaquil"))

    private val pages = mapOf("srsearch=" to alfaroSearch, "summary/Eloy_Alfaro" to alfaroSummary)

    @Test
    fun sinIaLeeElComienzoDelArticuloYNombraLaFuente() = runTest {
        val web = FakeWeb(pages)

        val answer = service(web).answer(Question.General("¿Quién fue Eloy Alfaro?"))

        assertEquals(
            "Esto dice Wikipedia sobre Eloy Alfaro: José Eloy Alfaro Delgado fue un militar y político ecuatoriano. " +
                "Fue presidente de Ecuador en dos ocasiones.",
            answer,
        )
        // Se buscó solo el tema, sin las palabras de pregunta.
        assertTrue(web.requested.first().endsWith("srsearch=Eloy%20Alfaro"), web.requested.first())
    }

    @Test
    fun conIaResumeSoloConElTextoDeWikipedia() = runTest {
        var givenText = ""
        val ai = object : LocalAi by FakeLocalAi() {
            override suspend fun answerFromText(question: String, text: String): String {
                givenText = text
                return "Fue presidente de Ecuador dos veces y lideró la Revolución Liberal."
            }
        }

        val answer = service(FakeWeb(pages), ai).answer(Question.General("quién fue Eloy Alfaro"))

        assertEquals("Según Wikipedia: Fue presidente de Ecuador dos veces y lideró la Revolución Liberal.", answer)
        assertTrue("Revolución Liberal" in givenText, "La IA recibió el artículo")
    }

    @Test
    fun sinConexionLoDiceConHonestidad() = runTest {
        val offline = FakeWeb(emptyMap(), offline = true)

        assertEquals(KnowledgeService.NO_CONNECTION, service(offline).answer(Question.General("qué es la fotosíntesis")))
        assertEquals(KnowledgeService.NO_CONNECTION, service(offline).answer(Question.Sports("cómo quedó Emelec")))
    }

    @Test
    fun siNoHayResultadosNoInventaNada() = runTest {
        assertEquals(
            "No encontré información sobre «xyzzy plumbus».",
            service(FakeWeb(emptyMap())).answer(Question.General("qué es xyzzy plumbus")),
        )
    }

    @Test
    fun lasPalabrasDePreguntaNoSeBuscan() {
        assertEquals("Eloy Alfaro", KnowledgeService.searchQuery("¿Quién fue Eloy Alfaro?"))
        assertEquals("capital de Australia", KnowledgeService.searchQuery("cuál es la capital de Australia"))
        assertEquals("fotosíntesis", KnowledgeService.searchQuery("oye, ¿qué es la fotosíntesis?"))
        assertEquals("Galápagos", KnowledgeService.searchQuery("dónde quedan las Galápagos"))
    }

    @Test
    fun unResumenConNumerosQueNoEstanEnLaFuenteSeDescarta() = runTest {
        val source = "El Apolo 11 llegó a la Luna en 1969 con 3 astronautas. Costó 25.400 millones."
        assertTrue(KnowledgeService.isGrounded("Llegó en 1969, con 3 astronautas.", source))
        assertTrue(KnowledgeService.isGrounded("Costó 25 400 millones.", source))
        assertTrue(!KnowledgeService.isGrounded("Llegó en 1972.", source), "Año inventado")

        // Y en ese caso se lee la fuente en lugar del resumen.
        val inventive = object : LocalAi by FakeLocalAi() {
            override suspend fun answerFromText(question: String, text: String) = "Fue presidente en 1999."
        }
        val answer = service(FakeWeb(pages), inventive).answer(Question.General("quién fue Eloy Alfaro"))
        assertTrue(answer.startsWith("No encontré la respuesta exacta."), answer)
        assertTrue("1999" !in answer, "El año inventado no se dice")
    }
}
