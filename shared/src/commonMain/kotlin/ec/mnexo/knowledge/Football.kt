package ec.mnexo.knowledge

import ec.mnexo.conversation.SpanishClock
import ec.mnexo.understanding.TextMatching
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Una liga o torneo de ESPN. El orden de [FootballService.LEAGUES] decide los empates de nombres. */
data class League(val slug: String, val name: String)

/** Un equipo y las ligas donde aparece (Barcelona SC está en la LigaPro y en la Libertadores). */
data class Team(val id: String, val name: String, val searchNames: List<String>, val leagues: List<League>)

@OptIn(ExperimentalTime::class)
internal data class Match(
    val id: String,
    val date: Instant,
    /** "pre" (no empieza), "in" (en vivo) o "post" (terminó). */
    val state: String,
    /** "67'" mientras se juega. */
    val clock: String?,
    /** STATUS_HALFTIME, STATUS_POSTPONED... */
    val statusName: String?,
    val home: Side,
    val away: Side,
)

internal data class Side(val teamId: String, val name: String, val score: Int?)

/**
 * Resultados de fútbol con los datos públicos y gratuitos de ESPN (sin clave).
 * Solo se envía a internet qué equipo y qué liga se consultan; nunca la voz ni datos de la persona.
 */
@OptIn(ExperimentalTime::class)
class FootballService(
    private val fetcher: JsonFetcher,
    private val now: () -> Instant,
    private val zone: TimeZone,
    private val leagues: List<League> = LEAGUES,
) {
    private var directory: List<Team>? = null
    private var directoryLoadedAt: Instant? = null

    /**
     * Responde sobre el equipo que se nombra en [text] (o en [teamHint]).
     * Devuelve null si en la frase no hay ningún equipo conocido.
     */
    suspend fun answer(text: String, teamHint: String? = null): String? {
        val teams = teams()
        val team = TeamMatcher.find(listOfNotNull(teamHint, text), teams) ?: return null
        val matches = matchesOf(team)
        return describe(team, matches)
    }

    /** Lista de equipos de todas las ligas; se descarga una vez y se guarda en memoria unas horas. */
    private suspend fun teams(): List<Team> {
        val cached = directory
        val loadedAt = directoryLoadedAt
        if (cached != null && loadedAt != null && now() - loadedAt < 6.hours) return cached

        val perLeague = coroutineScope {
            leagues.map { league ->
                async { runCatching { league to parseTeams(fetcher.get("$BASE/${league.slug}/teams?$SPANISH")) } }
            }.awaitAll()
        }
        // Si todas fallan, casi seguro no hay internet: se avisa a quien llamó.
        if (perLeague.all { it.isFailure }) throw perLeague.first().exceptionOrNull()!!

        val byId = linkedMapOf<String, Team>()
        for ((league, list) in perLeague.mapNotNull { it.getOrNull() }) {
            for ((id, names) in list) {
                val existing = byId[id]
                byId[id] = existing?.copy(leagues = existing.leagues + league)
                    ?: Team(id, names.first(), names.map(TextMatching::normalize).distinct(), listOf(league))
            }
        }
        val result = byId.values.toList()
        if (perLeague.all { it.isSuccess }) {
            directory = result
            directoryLoadedAt = now()
        }
        return result
    }

    /** Partidos del equipo: calendario pasado y futuro de cada liga, más el marcador de hoy (en vivo). */
    private suspend fun matchesOf(team: Team): List<Match> = coroutineScope {
        val today = now().toLocalDateTime(zone).date
        val day = "${today.year}${today.month.ordinal.plus(1).twoDigits()}${today.day.twoDigits()}"
        val requests = team.leagues.flatMap { league ->
            listOf(
                "$BASE/${league.slug}/teams/${team.id}/schedule?$SPANISH",
                "$BASE/${league.slug}/teams/${team.id}/schedule?fixture=true&$SPANISH",
                "$BASE/${league.slug}/scoreboard?dates=$day&$SPANISH",
            )
        }
        val pages = requests.map { url -> async { runCatching { fetcher.get(url) } } }.awaitAll()
        if (pages.all { it.isFailure }) throw pages.first().exceptionOrNull()!!
        // El marcador de hoy va al final: sus datos (minuto en vivo) reemplazan a los del calendario.
        val byId = linkedMapOf<String, Match>()
        pages.mapNotNull { it.getOrNull() }.flatMap(::parseMatches)
            .filter { it.home.teamId == team.id || it.away.teamId == team.id }
            .forEach { byId[it.id] = it }
        byId.values.toList()
    }

    internal fun describe(team: Team, matches: List<Match>): String {
        val current = now()
        val today = current.toLocalDateTime(zone).date
        val live = matches.firstOrNull { it.state == "in" }
        if (live != null) return liveSentence(team, live)

        val played = matches.filter { it.state == "post" && it.date > current - 60.days }.maxByOrNull { it.date }
        val next = matches.filter { it.state == "pre" && it.date > current && it.date < current + 45.days }
            .minByOrNull { it.date }

        val parts = mutableListOf<String>()
        if (played != null) {
            val day = SpanishClock.relativeDay(played.date.toLocalDateTime(zone).date, today)
            parts += day.replaceFirstChar { it.uppercase() } + ", " + resultSentence(team, played)
        }
        if (next != null) {
            val local = next.date.toLocalDateTime(zone)
            val (_, rival) = sides(team, next)
            val where = if (next.home.teamId == team.id) "en casa" else "de visita"
            val day = SpanishClock.relativeDay(local.date, today)
            parts += (if (played == null) "${team.name} juega" else "Su próximo partido es") +
                " $day ${SpanishClock.atTime(local)}, $where contra ${rival.name}."
        }
        return if (parts.isEmpty()) {
            "No encontré partidos recientes ni próximos de ${team.name}."
        } else {
            parts.joinToString(" ")
        }
    }

    private fun sides(team: Team, match: Match): Pair<Side, Side> =
        if (match.home.teamId == team.id) match.home to match.away else match.away to match.home

    /** "Barcelona SC le ganó 2 a 1 a Emelec." desde el punto de vista del equipo preguntado. */
    private fun resultSentence(team: Team, match: Match): String {
        val (us, rival) = sides(team, match)
        val status = match.statusName.orEmpty()
        if ("POSTPONED" in status || "CANCELED" in status || "SUSPENDED" in status) {
            return "el partido de ${team.name} contra ${rival.name} se suspendió."
        }
        val a = us.score ?: 0
        val b = rival.score ?: 0
        return when {
            a > b -> "${team.name} le ganó $a a $b a ${rival.name}."
            a < b -> "${team.name} perdió $a a $b con ${rival.name}."
            else -> "${team.name} empató $a a $b con ${rival.name}."
        }
    }

    private fun liveSentence(team: Team, match: Match): String {
        val (us, rival) = sides(team, match)
        val a = us.score ?: 0
        val b = rival.score ?: 0
        val how = when {
            a > b -> "va ganando $a a $b a"
            a < b -> "va perdiendo $a a $b con"
            else -> "va empatando $a a $b con"
        }
        val minute = Regex("\\d+").find(match.clock.orEmpty())?.value
        val moment = when {
            match.statusName?.contains("HALFTIME") == true -> ", y están en el entretiempo"
            minute != null && minute != "0" -> ", en el minuto $minute"
            else -> ""
        }
        return "Ahora mismo se está jugando: ${team.name} $how ${rival.name}$moment."
    }

    companion object {
        private const val BASE = "https://site.api.espn.com/apis/site/v2/sports/soccer"

        /** Nombres en español, como se dicen en Ecuador ("Corea del Sur", no "South Korea"). */
        private const val SPANISH = "lang=es&region=ec"

        /** Primero lo de Ecuador: "Barcelona" es Barcelona SC, salvo que se diga "de España". */
        val LEAGUES = listOf(
            League("ecu.1", "LigaPro"),
            League("conmebol.libertadores", "Copa Libertadores"),
            League("conmebol.sudamericana", "Copa Sudamericana"),
            League("fifa.friendly", "amistosos internacionales"),
            League("fifa.worldq.conmebol", "Eliminatorias"),
            League("fifa.world", "Mundial"),
            League("esp.1", "LaLiga"),
            League("eng.1", "Premier League"),
            League("ita.1", "Serie A"),
            League("ger.1", "Bundesliga"),
            League("fra.1", "Ligue 1"),
            League("uefa.champions", "Champions League"),
            League("arg.1", "Liga Argentina"),
            League("bra.1", "Brasileirão"),
            League("mex.1", "Liga MX"),
            League("usa.1", "MLS"),
        )

        private fun Int.twoDigits() = toString().padStart(2, '0')

        /** "Universidad Católica (Quito)" → "Universidad Católica". */
        private fun spoken(name: String) = name.substringBefore(" (").trim()

        /** id → nombres (el primero es el que se dice en voz alta). */
        internal fun parseTeams(json: String): List<Pair<String, List<String>>> {
            val root = Json.parseToJsonElement(json).jsonObject
            val teams = root["sports"]?.jsonArray?.firstOrNull()?.jsonObject?.get("leagues")?.jsonArray
                ?.firstOrNull()?.jsonObject?.get("teams")?.jsonArray.orEmpty()
            return teams.mapNotNull { entry ->
                val team = entry.jsonObject["team"]?.jsonObject ?: return@mapNotNull null
                val id = team.str("id") ?: return@mapNotNull null
                val display = team.str("displayName") ?: return@mapNotNull null
                val names = listOfNotNull(display, team.str("shortDisplayName"), team.str("name"))
                    .flatMap { listOf(spoken(it), it) }
                    .filter { it.isNotBlank() }
                    .distinct()
                id to names
            }
        }

        /** Sirve para el marcador del día y para el calendario de un equipo (formatos casi iguales). */
        internal fun parseMatches(json: String): List<Match> {
            val events = Json.parseToJsonElement(json).jsonObject["events"]?.jsonArray.orEmpty()
            return events.mapNotNull { event ->
                runCatching {
                    val e = event.jsonObject
                    val competition = e["competitions"]!!.jsonArray.first().jsonObject
                    val status = (competition["status"] ?: e["status"])?.jsonObject
                    val type = status?.get("type")?.jsonObject
                    val competitors = competition["competitors"]!!.jsonArray.map { it.jsonObject }
                    fun side(where: String): Side {
                        val c = competitors.first { it.str("homeAway") == where }
                        val team = c["team"]!!.jsonObject
                        return Side(team.str("id")!!, spoken(team.str("displayName")!!), score(c["score"]))
                    }
                    Match(
                        id = e.str("id")!!,
                        date = parseDate(e.str("date")!!),
                        state = type?.str("state") ?: "pre",
                        clock = status?.str("displayClock"),
                        statusName = type?.str("name"),
                        home = side("home"),
                        away = side("away"),
                    )
                }.getOrNull()
            }
        }

        /** El marcador viene como "2" (marcador del día) o como {"value": 2, ...} (calendario). */
        private fun score(element: JsonElement?): Int? = when (element) {
            is JsonPrimitive -> element.contentOrNull?.toDoubleOrNull()?.toInt()
            is JsonObject -> element["value"]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toInt() }
                ?: element.str("displayValue")?.toIntOrNull()
            else -> null
        }

        /** ESPN escribe "2026-11-08T21:30Z" (sin segundos). */
        private fun parseDate(text: String): Instant {
            val withSeconds = if (Regex("T\\d\\d:\\d\\dZ$").containsMatchIn(text)) text.dropLast(1) + ":00Z" else text
            return Instant.parse(withSeconds)
        }

        private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/** Encuentra qué equipo se nombra en una frase, incluidos los apodos más usados en Ecuador. */
object TeamMatcher {

    /** Apodo → (liga, nombre del equipo). */
    private val ALIASES: List<Triple<String, String, String>> = listOf(
        Triple("idolo del astillero", "ecu.1", "barcelona sc"),
        Triple("idolo", "ecu.1", "barcelona sc"), // "el partido del ídolo"
        Triple("toreros", "ecu.1", "barcelona sc"),
        Triple("bombillo", "ecu.1", "emelec"),
        Triple("electricos", "ecu.1", "emelec"),
        Triple("liga de quito", "ecu.1", "liga de quito"),
        Triple("la liga", "ecu.1", "liga de quito"),
        Triple("albos", "ecu.1", "liga de quito"),
        Triple("ldu", "ecu.1", "liga de quito"),
        Triple("independiente", "ecu.1", "independiente del valle"),
        Triple("idv", "ecu.1", "independiente del valle"),
        Triple("la catolica", "ecu.1", "universidad catolica"),
        Triple("la tri", "fifa.friendly", "ecuador"),
        Triple("la tricolor", "fifa.friendly", "ecuador"),
        Triple("la seleccion", "fifa.friendly", "ecuador"),
        Triple("barca", "esp.1", "barcelona"),
        Triple("barcelona de espana", "esp.1", "barcelona"),
        Triple("barcelona espanol", "esp.1", "barcelona"),
    )

    fun find(texts: List<String>, teams: List<Team>): Team? {
        for (text in texts) {
            val words = TextMatching.words(text)
            if (words.isEmpty()) continue
            // 1. Apodos (son más específicos que los nombres: "barcelona de españa").
            val alias = ALIASES
                .filter { (phrase, _, _) -> TextMatching.indexOfPhrase(words, phrase.split(' ')) >= 0 }
                .maxByOrNull { it.first.split(' ').size }
            if (alias != null) {
                val (_, league, name) = alias
                teams.firstOrNull { t -> t.leagues.any { it.slug == league } && name in t.searchNames }
                    ?.let { return it }
            }
            // 2. Nombres de los equipos: gana el que explica más palabras; en empate, la liga más cercana.
            var best: Pair<Team, Int>? = null
            for (team in teams) {
                val covered = team.searchNames.maxOf { name ->
                    val tokens = name.split(' ').filter { it.isNotEmpty() }
                    // Nombres de una sola palabra muy corta ("u") darían falsos positivos.
                    if (tokens.size == 1 && tokens[0].length < 4) 0
                    else if (TextMatching.indexOfPhrase(words, tokens) >= 0) tokens.size else 0
                }
                if (covered > 0 && (best == null || covered > best.second)) best = team to covered
            }
            best?.let { return it.first }
        }
        return null
    }
}
