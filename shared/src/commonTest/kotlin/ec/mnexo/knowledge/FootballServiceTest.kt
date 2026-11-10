package ec.mnexo.knowledge

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Datos con el mismo formato que ESPN, para probar sin internet. */
internal object EspnFixtures {
    fun teams(vararg teams: Triple<String, String, String>) = """{"sports":[{"leagues":[{"teams":[""" +
        teams.joinToString(",") { (id, display, short) ->
            """{"team":{"id":"$id","displayName":"$display","shortDisplayName":"$short","name":"$display"}}"""
        } + "]}]}]}"

    /** Un partido. [scoreAsObject] = formato del calendario ({"value":2}); si no, del marcador ("2"). */
    fun event(
        id: String, date: String, state: String,
        home: Pair<String, String>, away: Pair<String, String>,
        homeScore: Int? = null, awayScore: Int? = null,
        clock: String = "0'", statusName: String = "STATUS_SCHEDULED", scoreAsObject: Boolean = false,
    ): String {
        fun score(s: Int?) = when {
            s == null -> ""
            scoreAsObject -> ""","score":{"value":$s.0,"displayValue":"$s"}"""
            else -> ""","score":"$s""""
        }
        return """{"id":"$id","date":"$date","competitions":[{"status":{"displayClock":"$clock",""" +
            """"type":{"state":"$state","name":"$statusName"}},"competitors":[""" +
            """{"homeAway":"home","team":{"id":"${home.first}","displayName":"${home.second}"}${score(homeScore)}},""" +
            """{"homeAway":"away","team":{"id":"${away.first}","displayName":"${away.second}"}${score(awayScore)}}]}]}"""
    }

    fun events(vararg events: String) = """{"events":[${events.joinToString(",")}]}"""
}

@OptIn(ExperimentalTime::class)
class FootballServiceTest {

    private val zone = TimeZone.of("America/Guayaquil")

    /** Lunes 9 de noviembre de 2026, 7 de la noche en Ecuador. */
    private val now = Instant.parse("2026-11-10T00:00:00Z")

    private val barcelona = "2686" to "Barcelona SC"
    private val liga = "4816" to "Liga de Quito"
    private val catolica = "4817" to "Universidad Católica (Quito)"
    private val barca = "83" to "Barcelona"

    /** Internet falso: cada dirección devuelve lo que la prueba indique (o un calendario vacío). */
    private class FakeWeb(val pages: Map<String, String>) : JsonFetcher {
        val requested = mutableListOf<String>()
        override suspend fun get(url: String): String {
            requested += url
            val url = url.replace(Regex("[?&]lang=es&region=ec"), "")
            pages.entries.firstOrNull { url.endsWith(it.key) }?.let { return it.value }
            if ("/teams" in url && "/schedule" !in url) return EspnFixtures.teams()
            return EspnFixtures.events()
        }
    }

    private val ecuTeams = "ecu.1/teams" to EspnFixtures.teams(
        Triple("2686", "Barcelona SC", "Barcelona"),
        Triple("4816", "Liga de Quito", "LDU"),
        Triple("4817", "Universidad Católica (Quito)", "U. Católica"),
    )
    private val spainTeams = "esp.1/teams" to EspnFixtures.teams(Triple("83", "Barcelona", "Barcelona"))

    private val lastSaturday = EspnFixtures.event(
        "1", "2026-11-08T21:30Z", "post", barcelona, liga, 1, 1, "90'+9'", "STATUS_FULL_TIME", scoreAsObject = true,
    )
    private val nextMatch = EspnFixtures.event("2", "2026-11-22T20:00Z", "pre", catolica, barcelona)

    private fun service(vararg pages: Pair<String, String>) =
        FootballService(FakeWeb(mapOf(ecuTeams, spainTeams, *pages)), { now }, zone)

    @Test
    fun diceElUltimoResultadoYElProximoPartidoComoUnaPersona() = runTest {
        val football = service(
            "ecu.1/teams/2686/schedule" to EspnFixtures.events(lastSaturday),
            "ecu.1/teams/2686/schedule?fixture=true" to EspnFixtures.events(nextMatch),
        )

        val answer = football.answer("¿cómo quedó el Barcelona?")

        assertEquals(
            "Ayer, Barcelona SC empató 1 a 1 con Liga de Quito. Su próximo partido es el domingo 22 de noviembre " +
                "a las 3 en punto de la tarde, de visita contra Universidad Católica.",
            answer,
        )
    }

    @Test
    fun unPartidoEnVivoSeDiceConElMinuto() = runTest {
        val live = EspnFixtures.event("3", "2026-11-09T23:00Z", "in", liga, barcelona, 0, 2, "67'", "STATUS_SECOND_HALF")
        val football = service("ecu.1/scoreboard?dates=20261109" to EspnFixtures.events(live))

        assertEquals(
            "Ahora mismo se está jugando: Barcelona SC va ganando 2 a 0 a Liga de Quito, en el minuto 67.",
            football.answer("cuánto va el partido del ídolo"),
        )
    }

    @Test
    fun ganarYPerderSeDicenDesdeElEquipoPreguntado() = runTest {
        val win = EspnFixtures.event("4", "2026-11-08T21:30Z", "post", liga, barcelona, 0, 3, scoreAsObject = true)
        val football = service(
            "ecu.1/teams/2686/schedule" to EspnFixtures.events(win),
            "ecu.1/teams/4816/schedule" to EspnFixtures.events(win),
        )

        assertEquals("Ayer, Barcelona SC le ganó 3 a 0 a Liga de Quito.", football.answer("cómo le fue a Barcelona"))
        assertEquals("Ayer, Liga de Quito perdió 0 a 3 con Barcelona SC.", football.answer("y la Liga de Quito?"))
    }

    @Test
    fun barcelonaEsElDeEcuadorSalvoQueSeDigaDeEspana() = runTest {
        val clasico = EspnFixtures.event(
            "5", "2026-11-07T20:00Z", "post", barca, "86" to "Real Madrid", 2, 1, scoreAsObject = true,
        )
        val football = service("esp.1/teams/83/schedule" to EspnFixtures.events(clasico))

        assertEquals(
            "El sábado, Barcelona le ganó 2 a 1 a Real Madrid.",
            football.answer("cómo quedó el Barcelona de España"),
        )
        assertEquals("El sábado, Barcelona le ganó 2 a 1 a Real Madrid.", football.answer("y el barça?"))
    }

    @Test
    fun siNoNombraNingunEquipoDevuelveNull() = runTest {
        assertNull(service().answer("cómo quedó el partido de ayer"))
    }
}
