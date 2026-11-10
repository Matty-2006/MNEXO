package ec.mnexo.knowledge

import ec.mnexo.understanding.LocalAi
import ec.mnexo.understanding.LocalAiStatus
import ec.mnexo.understanding.TextMatching
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Un artículo de Wikipedia: título y resumen (los primeros párrafos). */
data class Article(val title: String, val extract: String)

/** Wikipedia en español (gratis, sin clave). Solo se envían las palabras buscadas. */
class Wikipedia(private val fetcher: JsonFetcher) {

    /** Hasta [max] artículos que respondan a [query], sin páginas de desambiguación. */
    suspend fun articles(query: String, max: Int = 2): List<Article> {
        val search = fetcher.get(
            "https://es.wikipedia.org/w/api.php?action=query&list=search&format=json&srprop=&srlimit=4" +
                "&srsearch=${urlEncode(query)}",
        )
        val titles = Json.parseToJsonElement(search).jsonObject["query"]?.jsonObject?.get("search")?.jsonArray
            .orEmpty()
            .mapNotNull { (it.jsonObject["title"] as? JsonPrimitive)?.contentOrNull }
        val found = mutableListOf<Article>()
        for (title in titles) {
            if (found.size >= max) break
            val summary = runCatching {
                Json.parseToJsonElement(
                    fetcher.get("https://es.wikipedia.org/api/rest_v1/page/summary/${urlEncode(title.replace(' ', '_'))}"),
                ).jsonObject
            }.getOrNull() ?: continue
            if ((summary["type"] as? JsonPrimitive)?.contentOrNull == "disambiguation") continue
            val extract = (summary["extract"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (extract.isNotEmpty()) found += Article(title, extract)
        }
        return found
    }
}

/**
 * Responde preguntas reales: resultados de fútbol (ESPN) y preguntas abiertas (Wikipedia, resumida
 * por la IA local si está lista). Lo que dice siempre sale de una fuente, y la nombra; la IA solo
 * resume ese texto, no "inventa" de memoria.
 */
@OptIn(ExperimentalTime::class)
class KnowledgeService(
    fetcher: JsonFetcher,
    private val localAi: LocalAi,
    now: () -> Instant = { Clock.System.now() },
    zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val football = FootballService(fetcher, now, zone)
    private val wikipedia = Wikipedia(fetcher)

    suspend fun answer(question: Question): String = try {
        when (question) {
            is Question.Sports -> football.answer(question.text, question.teamHint) ?: NO_TEAM
            is Question.General -> general(question)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Sin conexión, servidor caído o respuesta rara: se dice con honestidad.
        NO_CONNECTION
    }

    private suspend fun general(question: Question.General): String {
        // Se busca con la pregunta misma ("capital de Australia"): el tema que extrae la IA ("Australia")
        // es más pobre y llevaba a artículos que no tienen la respuesta. El tema queda de respaldo.
        val query = searchQuery(question.text)
        var articles = wikipedia.articles(query)
        val hint = question.topicHint?.takeIf { it.isNotBlank() }
        if (articles.isEmpty() && hint != null) articles = wikipedia.articles(hint)
        if (articles.isEmpty()) return "No encontré información sobre «$query»."

        // Basta el primer artículo; si es muy corto, se agrega el segundo.
        val first = articles.first()
        val context = (if (first.extract.length < 400) articles else listOf(first))
            .joinToString("\n\n") { "${it.title}: ${it.extract.take(MAX_CONTEXT_CHARS)}" }
        val aiReady = localAi.status.value is LocalAiStatus.Ready
        val summary = localAi.answerFromText(question.text, context)?.takeIf { isGrounded(it, context) }
        return when {
            summary != null -> "Según Wikipedia: $summary"
            // La IA leyó el artículo y no encontró la respuesta exacta (o la que dio no era confiable).
            aiReady -> "No encontré la respuesta exacta. Lo más cercano que dice Wikipedia, sobre ${first.title}: " +
                firstSentences(first.extract, count = 1)
            else -> "Esto dice Wikipedia sobre ${first.title}: ${firstSentences(first.extract)}"
        }
    }

    companion object {
        const val NO_TEAM = "No supe de qué equipo me hablas. Dime el nombre, por ejemplo: «¿cómo quedó Emelec?»."
        const val NO_CONNECTION = "No pude conectarme a internet para averiguarlo. Revisa la conexión e inténtalo de nuevo."
        const val INTERNET_OFF = "Para eso necesito internet, y está apagado. Puedes encenderlo en Ajustes, en «Internet»."

        /** Lo que se le da a la IA para resumir: suficiente para responder, corto para que sea rápida. */
        private const val MAX_CONTEXT_CHARS = 1_200

        /** Palabras de pregunta que no sirven para buscar ("¿quién fue Eloy Alfaro?" → "Eloy Alfaro"). */
        private val LEADING_WORDS = setOf(
            "oye", "dime", "digame", "cuentame", "cuenteme", "hablame", "hableme", "explicame", "expliqueme",
            "sobre", "acerca", "de", "del", "quien", "quienes", "que", "cual", "cuales", "es", "son", "fue",
            "fueron", "era", "eran", "donde", "queda", "quedan", "esta", "estan", "cuando", "nacio", "murio", "como",
            "se", "hace", "por", "significa", "sabes", "sabe", "busca", "buscame", "investiga", "me", "puedes",
            "decirme", "el", "la", "los", "las", "un", "una", "mnexo",
        )

        /** Quita las palabras de pregunta del inicio, conservando tildes y mayúsculas para buscar. */
        internal fun searchQuery(text: String): String {
            val words = text.replace(Regex("[¿?¡!,.;:«»\"]"), " ").split(' ').filter { it.isNotBlank() }
            val rest = words.dropWhile { TextMatching.normalize(it) in LEADING_WORDS }
            return (rest.ifEmpty { words }).joinToString(" ")
        }

        /**
         * Control contra respuestas inventadas: cada número que diga la IA (años, cifras) tiene que estar
         * en el texto de la fuente. Si no, se descarta el resumen y se lee la fuente tal cual.
         */
        internal fun isGrounded(answer: String, source: String): Boolean {
            val sourceNumbers = numbers(source) + Regex("\\d+").findAll(source).map { it.value }
            return numbers(answer).all { it in sourceNumbers }
        }

        /** Números de un texto, juntando los miles ("1.200" o "1 200" → "1200"). */
        private fun numbers(text: String): Set<String> =
            Regex("\\d+").findAll(text.replace(Regex("(?<=\\d)[.\\s](?=\\d{3}(?!\\d))"), "")).map { it.value }.toSet()

        /** Las dos primeras oraciones (máximo ~350 letras), para leer en voz alta. */
        internal fun firstSentences(text: String, count: Int = 2): String {
            val sentences = Regex("(?<=[.!?])\\s+").split(text.trim())
            return sentences.take(count).joinToString(" ").let { if (it.length > 350) it.take(347).trimEnd() + "…" else it }
        }
    }
}
