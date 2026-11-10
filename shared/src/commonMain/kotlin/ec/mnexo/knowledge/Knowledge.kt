package ec.mnexo.knowledge

/** Una pregunta que necesita datos de afuera (internet). */
sealed interface Question {
    /** Lo que dijo la persona, tal cual. */
    val text: String

    /** "¿Cómo quedó Barcelona?" [teamHint] = el equipo, si la IA local lo extrajo. */
    data class Sports(override val text: String, val teamHint: String? = null) : Question

    /** "¿Quién fue Eloy Alfaro?" [topicHint] = el tema, si la IA local lo extrajo. */
    data class General(override val text: String, val topicHint: String? = null) : Question
}

/** Descarga un texto JSON de internet. Es una interfaz para poder probar sin conexión. */
fun interface JsonFetcher {
    /** Lanza una excepción si no hay conexión o el servidor falla. */
    suspend fun get(url: String): String
}

/** Codifica un texto para ponerlo en una dirección web ("Eloy Alfaro" → "Eloy%20Alfaro"). */
internal fun urlEncode(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = byte.toInt() and 0xFF
        val ch = c.toChar()
        if (ch.isLetterOrDigit() && c < 0x80 || ch in "-_.~") append(ch)
        else append('%').append(HEX[c shr 4]).append(HEX[c and 0x0F])
    }
}

private const val HEX = "0123456789ABCDEF"
