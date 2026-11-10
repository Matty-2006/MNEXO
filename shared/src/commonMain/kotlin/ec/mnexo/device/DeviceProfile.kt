package ec.mnexo.device

/** Tipo de equipo: cambia qué niveles de comprensión tienen sentido. */
enum class DevicePlatform { ANDROID, DESKTOP }

/**
 * Capacidad del equipo, medida al abrir la app.
 * @param totalRamMb memoria RAM total (no la libre: la libre cambia a cada segundo).
 * @param cpuCores núcleos lógicos del procesador.
 */
data class DeviceProfile(
    val totalRamMb: Long,
    val cpuCores: Int,
    val platform: DevicePlatform,
) {
    /** "7,3 GB de memoria y 12 núcleos": para mostrar en Ajustes. */
    fun describe(): String = "${gigabytes(totalRamMb)} de memoria y $cpuCores núcleos"

    companion object {
        /** RAM en GB con un decimal y coma decimal, como se escribe en Ecuador: 7514 MB → "7,3 GB". */
        fun gigabytes(megabytes: Long): String {
            val tenths = (megabytes * 10 + 512) / 1024
            return "${tenths / 10},${tenths % 10} GB"
        }
    }
}

/** Nivel de comprensión (§3.3 del plan). El nivel 1 siempre está disponible. */
enum class AiLevel(val number: Int, val label: String) {
    BASIC(1, "Nivel 1 – Básico (catálogo de frases)"),
    LOCAL_AI(2, "Nivel 2 – IA en este equipo"),
    HOME_PC(3, "Nivel 3 – IA en la PC de la casa"),
}

/**
 * Modelo de lenguaje local que MNEXO sabe usar. Solo se aceptan modelos de esta lista:
 * así nunca se usa por error un modelo enorme ni uno "en la nube" (Ollama también ofrece de esos).
 * @param minRamMb RAM total mínima del equipo para que el modelo quepa junto a Windows y MNEXO.
 */
data class LocalModel(val name: String, val downloadMb: Int, val minRamMb: Long)

/** Elige el nivel y el modelo según la capacidad del equipo. */
object CapabilityAdvisor {

    /**
     * Modelos Qwen2.5 (licencia Apache-2.0: gratis también para uso comercial; buen español y respuestas
     * en JSON). Se evita el 3B a propósito: su licencia es distinta. Del mejor al más liviano.
     */
    val MODELS = listOf(
        LocalModel(name = "qwen2.5:7b", downloadMb = 4_700, minRamMb = 16_384),
        LocalModel(name = "qwen2.5:1.5b", downloadMb = 986, minRamMb = 6_144),
    )

    /** Con menos núcleos la IA tardaría demasiado en responder. */
    const val MIN_CORES = 4

    /**
     * Modelos que caben en este equipo, del mejor al más liviano; vacío si debe quedarse en el nivel 1.
     * Entre los instalados se usa el primero que, además, responda rápido (se mide al comprobar).
     */
    fun candidatesFor(device: DeviceProfile): List<LocalModel> {
        // En el celular, por ahora, solo nivel 1 (la IA en el celular y el nivel 3 llegan en fases posteriores).
        if (device.platform != DevicePlatform.DESKTOP) return emptyList()
        if (device.cpuCores < MIN_CORES) return emptyList()
        return MODELS.filter { device.totalRamMb >= it.minRamMb }
    }

    /** Modelo que se recomienda instalar: el más liviano que cabe (descarga corta y respuesta rápida). */
    fun recommendedFor(device: DeviceProfile): LocalModel? = candidatesFor(device).lastOrNull()

    /** Por qué el equipo se queda en el nivel básico (para explicarlo en Ajustes). */
    fun basicReason(device: DeviceProfile): String = when {
        device.platform == DevicePlatform.ANDROID ->
            "En el celular uso el nivel básico: entiendo un catálogo de frases, sin internet. " +
                "Más adelante podré usar la IA de la computadora de la casa."
        device.cpuCores < MIN_CORES ->
            "Este equipo tiene pocos núcleos para la IA; uso el nivel básico, que funciona igual de rápido."
        else ->
            "Este equipo tiene poca memoria para la IA (hacen falta unos " +
                "${DeviceProfile.gigabytes(MODELS.last().minRamMb)}); uso el nivel básico."
    }
}
