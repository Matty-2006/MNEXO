package ec.mnexo.conversation

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** Da la fecha y hora local. Es una interfaz para poder usar una hora fija en las pruebas. */
fun interface TimeProvider {
    fun now(): LocalDateTime
}

@OptIn(ExperimentalTime::class)
val SystemTime = TimeProvider { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()) }

@OptIn(ExperimentalTime::class)
fun currentEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

/** Dice la hora y la fecha como las diría una persona en Ecuador. */
object SpanishClock {
    private val weekdays = mapOf(
        DayOfWeek.MONDAY to "lunes", DayOfWeek.TUESDAY to "martes", DayOfWeek.WEDNESDAY to "miércoles",
        DayOfWeek.THURSDAY to "jueves", DayOfWeek.FRIDAY to "viernes", DayOfWeek.SATURDAY to "sábado",
        DayOfWeek.SUNDAY to "domingo",
    )
    private val months = listOf(
        "enero", "febrero", "marzo", "abril", "mayo", "junio",
        "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre",
    )

    /** 15:25 → "Son las 3 y 25 de la tarde."; 13:00 → "Es la 1 en punto de la tarde." */
    fun time(now: LocalDateTime): String {
        val verb = if (hour12(now.hour) == 1) "Es la" else "Son las"
        return "$verb ${clockPhrase(now)}."
    }

    /** 15:30 → "a las 3 y media de la tarde"; 13:00 → "a la 1 en punto de la tarde". */
    fun atTime(time: LocalDateTime): String {
        val preposition = if (hour12(time.hour) == 1) "a la" else "a las"
        return "$preposition ${clockPhrase(time)}"
    }

    private fun hour12(hour24: Int) = when {
        hour24 == 0 -> 12
        hour24 > 12 -> hour24 - 12
        else -> hour24
    }

    /** "3 y 25 de la tarde" */
    private fun clockPhrase(time: LocalDateTime): String {
        val minutes = when (time.minute) {
            0 -> "en punto"
            15 -> "y cuarto"
            30 -> "y media"
            else -> "y ${time.minute}"
        }
        val period = when (time.hour) {
            in 0..5 -> "de la madrugada"
            in 6..11 -> "de la mañana"
            in 12..18 -> "de la tarde"
            else -> "de la noche"
        }
        return "${hour12(time.hour)} $minutes $period"
    }

    /** → "Hoy es sábado 24 de octubre de 2026." */
    fun date(now: LocalDateTime): String {
        val weekday = weekdays.getValue(now.dayOfWeek)
        val month = months[now.month.ordinal]
        return "Hoy es $weekday ${now.day} de $month de ${now.year}."
    }

    /**
     * Cómo diría una persona qué día fue o será algo, visto desde [today]:
     * "hoy", "ayer", "mañana", "el sábado" (en la misma semana) o "el sábado 22 de noviembre".
     */
    fun relativeDay(day: LocalDate, today: LocalDate): String {
        val diff = today.daysUntil(day)
        val weekday = weekdays.getValue(day.dayOfWeek)
        return when {
            diff == 0 -> "hoy"
            diff == -1 -> "ayer"
            diff == 1 -> "mañana"
            diff in -6..6 -> "el $weekday"
            else -> "el $weekday ${day.day} de ${months[day.month.ordinal]}"
        }
    }
}
