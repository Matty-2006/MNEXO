package ec.mnexo.understanding

import com.sun.net.httpserver.HttpServer
import ec.mnexo.device.DevicePlatform
import ec.mnexo.device.DeviceProfile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Prueba el nivel 2 contra un Ollama simulado en 127.0.0.1 (no hace falta tener Ollama instalado):
 * responde como la API real (/api/tags y /api/chat) y se le puede pedir que tarde.
 */
class OllamaLocalAiTest {

    private val myPc = DeviceProfile(totalRamMb = 7_514, cpuCores = 12, platform = DevicePlatform.DESKTOP)
    private val bigPc = DeviceProfile(totalRamMb = 32_768, cpuCores = 16, platform = DevicePlatform.DESKTOP)

    /** Ollama simulado. */
    private class FakeOllama {
        var models: List<String> = emptyList()
        var answer: String = """{"intencion":"UNKNOWN"}"""
        /** Cuánto tarda cada modelo en responder un /api/chat, en milisegundos. */
        var delayMs: Map<String, Long> = emptyMap()
        val chatRequests = mutableListOf<JsonObject>()

        val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0).apply {
            createContext("/api/tags") { exchange ->
                val list = models.joinToString(",") { """{"name":"$it","model":"$it","size":986061892}""" }
                exchange.reply("""{"models":[$list]}""")
            }
            createContext("/api/chat") { exchange ->
                val request = Json.parseToJsonElement(exchange.requestBody.readBytes().decodeToString()).jsonObject
                synchronized(chatRequests) { chatRequests += request }
                val model = request["model"]!!.jsonPrimitive.content
                Thread.sleep(delayMs[model] ?: 0)
                val content = kotlinx.serialization.json.JsonPrimitive(answer).toString() // texto JSON con comillas
                exchange.reply("""{"model":"$model","message":{"role":"assistant","content":$content},"done":true}""")
            }
            executor = java.util.concurrent.Executors.newFixedThreadPool(4)
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}"

        private fun com.sun.net.httpserver.HttpExchange.reply(body: String) {
            val bytes = body.toByteArray()
            responseHeaders.add("Content-Type", "application/json")
            try {
                sendResponseHeaders(200, bytes.size.toLong())
                responseBody.use { it.write(bytes) }
            } catch (e: java.io.IOException) {
                // El cliente se cansó de esperar y cerró la conexión: es justo lo que se prueba.
            }
        }
    }

    private val ollama = FakeOllama()

    @AfterTest
    fun stopServer() {
        ollama.server.stop(0)
    }

    private fun ai(
        device: DeviceProfile = myPc,
        requestTimeoutMs: Int = 2_000,
        slowThresholdMs: Long = 1_000,
    ) = OllamaLocalAi(device, ollama.url, requestTimeoutMs, warmUpTimeoutMs = 5_000, slowThresholdMs = slowThresholdMs)

    @Test
    fun soloAceptaUnaIaQueEsteEnEsteMismoEquipo() {
        assertFailsWith<IllegalArgumentException> { OllamaLocalAi(myPc, "http://192.168.1.20:11434") }
        assertFailsWith<IllegalArgumentException> { OllamaLocalAi(myPc, "https://ollama.com") }
    }

    @Test
    fun sinOllamaSeUsaElNivelBasicoYSeExplicaComoInstalarlo() = runBlocking<Unit> {
        val freePort = ServerSocket(0).use { it.localPort } // nadie escucha en este puerto
        val ai = OllamaLocalAi(myPc, "http://127.0.0.1:$freePort")

        ai.check()

        val status = assertIs<LocalAiStatus.NotInstalled>(ai.status.value)
        assertEquals("qwen2.5:1.5b", status.model.name)
        assertTrue("ollama pull qwen2.5:1.5b" in status.describe())
        assertNull(ai.understand("oiga no alcanzo a distinguir lo que sale escrito"))
    }

    @Test
    fun sinElModeloPideDescargarloYNuncaUsaModelosEnLaNube() = runBlocking<Unit> {
        // Un modelo grande cualquiera y uno "en la nube" de Ollama: ninguno está en la lista permitida.
        ollama.models = listOf("llama3.1:70b", "qwen2.5:1.5b-cloud", "gpt-oss:120b-cloud")
        val ai = ai()

        ai.check()

        val status = assertIs<LocalAiStatus.ModelMissing>(ai.status.value)
        assertEquals("qwen2.5:1.5b", status.model.name)
        assertTrue(ollama.chatRequests.isEmpty(), "No se habló con ningún modelo")
    }

    @Test
    fun conElModeloEntiendeFrasesLibresYExtraeElContacto() = runBlocking<Unit> {
        ollama.models = listOf("qwen2.5:1.5b")
        val ai = ai()
        ai.check()
        assertIs<LocalAiStatus.Ready>(ai.status.value)

        ollama.answer = """{"intencion":"CALL","contacto":"Mi hijo Pedro"}"""
        val result = ai.understand("quiero hablar con mi hijo Pedro")!!

        assertEquals(IntentType.CALL, result.intent)
        assertEquals(mapOf("contacto" to "mi hijo pedro"), result.slots)
        assertEquals(UnderstandingSource.LOCAL_AI, result.source)
        assertEquals("quiero hablar con mi hijo Pedro", result.text)

        // Lo que se envió a Ollama: el modelo permitido, sin streaming y con la respuesta atada al catálogo.
        val request = ollama.chatRequests.last()
        assertEquals("qwen2.5:1.5b", request["model"]!!.jsonPrimitive.content)
        assertEquals("false", request["stream"]!!.jsonPrimitive.content)
        val allowed = request["format"]!!.jsonObject["properties"]!!.jsonObject["intencion"]!!.jsonObject["enum"]!!
            .jsonArray.map { it.jsonPrimitive.content }
        assertEquals(IntentType.entries.map { it.name }, allowed)
        val messages = request["messages"]!!.jsonArray
        assertEquals("system", messages[0].jsonObject["role"]!!.jsonPrimitive.content)
        assertEquals("quiero hablar con mi hijo Pedro", messages.last().jsonObject["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun unaRespuestaFueraDelCatalogoSeDescarta() {
        assertNull(OllamaLocalAi.parseAnswer("""{"intencion":"BORRAR_TODO"}""", "borra todo"))
        assertNull(OllamaLocalAi.parseAnswer("Claro, con gusto te ayudo", "hola"))
        assertNull(OllamaLocalAi.parseAnswer("""["TEXT_BIGGER"]""", "letras"))
        assertNull(OllamaLocalAi.parseAnswer("""{"intencion":3}""", "letras"))
        // El contacto solo se acepta para llamar o escribir.
        assertEquals(emptyMap(), OllamaLocalAi.parseAnswer("""{"intencion":"HELP","contacto":"x"}""", "ayuda")!!.slots)
    }

    @Test
    fun siLaIaEsLentaSeUsaElNivelBasico() = runBlocking<Unit> {
        ollama.models = listOf("qwen2.5:1.5b")
        ollama.delayMs = mapOf("qwen2.5:1.5b" to 400L)
        val ai = ai(slowThresholdMs = 150)

        ai.check()

        assertIs<LocalAiStatus.TooSlow>(ai.status.value)
        assertNull(ai.understand("oiga no alcanzo a distinguir lo que sale escrito"))
    }

    @Test
    fun enUnaPcPotenteSeQuedaConElMejorModeloQueRespondaRapido() = runBlocking<Unit> {
        ollama.models = listOf("qwen2.5:7b", "qwen2.5:1.5b")
        ollama.delayMs = mapOf("qwen2.5:7b" to 400L, "qwen2.5:1.5b" to 0L)
        val ai = ai(device = bigPc, slowThresholdMs = 150)

        ai.check()

        assertEquals("qwen2.5:1.5b", assertIs<LocalAiStatus.Ready>(ai.status.value).model.name)
    }

    @Test
    fun dosEsperasSeguidasDemasiadoLargasApaganLaIaEnEstaSesion() = runBlocking<Unit> {
        ollama.models = listOf("qwen2.5:1.5b")
        val ai = ai(requestTimeoutMs = 300)
        ai.check()
        assertIs<LocalAiStatus.Ready>(ai.status.value)

        ollama.delayMs = mapOf("qwen2.5:1.5b" to 1_000L) // por ejemplo, la PC se puso muy ocupada
        assertNull(ai.understand("frase uno"))
        assertIs<LocalAiStatus.Ready>(ai.status.value, "Una sola falla se perdona")
        assertNull(ai.understand("frase dos"))

        assertIs<LocalAiStatus.TooSlow>(ai.status.value)
    }

    @Test
    fun unEquipoPequenoNiSiquieraBuscaLaIa() = runBlocking<Unit> {
        ollama.models = listOf("qwen2.5:1.5b")
        val ai = ai(device = DeviceProfile(totalRamMb = 4_096, cpuCores = 4, platform = DevicePlatform.DESKTOP))

        ai.check()

        assertIs<LocalAiStatus.BasicOnly>(ai.status.value)
        assertTrue(ollama.chatRequests.isEmpty())
    }
}
