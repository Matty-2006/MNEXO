package ec.mnexo.knowledge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.GZIPInputStream

/**
 * Descarga JSON por HTTPS con Java puro (sirve igual en Android y en Windows).
 * Se presenta con un nombre genérico de la app (como pide Wikipedia), sin datos de la persona.
 */
class HttpJsonFetcher(
    private val connectTimeoutMs: Int = 5_000,
    private val readTimeoutMs: Int = 8_000,
) : JsonFetcher {

    override suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        require(url.startsWith("https://")) { "Solo conexiones cifradas (https)" }
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("Accept-Encoding", "gzip")
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val stream = if (connection.contentEncoding.equals("gzip", ignoreCase = true)) {
                GZIPInputStream(connection.inputStream)
            } else {
                connection.inputStream
            }
            stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val USER_AGENT = "MNEXO/1.6 (asistente por voz para personas mayores; https://github.com/Matty-2006/MNEXO)"
    }
}
