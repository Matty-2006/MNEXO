package ec.mnexo.data.settings

/**
 * Guarda un secreto (la clave de Gemini) cifrado y aparte de las demás preferencias.
 * Windows usa DPAPI y Android el Keystore, igual que la huella de voz: si alguien copia el archivo de
 * ajustes a otro equipo, la clave no viaja con él.
 */
interface SecretStore {
    /** El secreto guardado, o null si no hay ninguno (o no se pudo descifrar). */
    suspend fun load(): String?
    suspend fun save(value: String)
    suspend fun delete()
}
