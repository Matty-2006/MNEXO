package ec.mnexo.data.settings

import ec.mnexo.voice.SpeechRate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Doble de prueba: guarda el secreto en memoria. */
private class FakeSecretStore(var value: String? = null) : SecretStore {
    override suspend fun load() = value
    override suspend fun save(value: String) {
        this.value = value
    }
    override suspend fun delete() {
        value = null
    }
}

/** Prueba con un archivo real en una carpeta temporal: guardar, leer y borrar. */
class DataStoreSettingsRepositoryTest {

    private val tempDir: File = Files.createTempDirectory("mnexo-test").toFile()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val settingsFile = File(tempDir, SETTINGS_FILE_NAME)

    // DataStore exige una sola instancia por archivo: se reutiliza en cada repositorio de la prueba.
    private val dataStore by lazy { createSettingsDataStore(settingsFile.absolutePath, scope) }

    private fun newRepository(secrets: SecretStore? = null) = DataStoreSettingsRepository(dataStore, secrets)

    private fun settingsFileText() = if (settingsFile.isFile) settingsFile.readBytes().decodeToString() else ""

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        tempDir.deleteRecursively()
    }

    @Test
    fun sinDatosGuardadosDevuelveLosValoresPorDefecto() = runBlocking {
        assertEquals(UserSettings(), newRepository().settings.first())
    }

    @Test
    fun guardaYLeeLasPreferenciasLimpiandoLosNombres() = runBlocking {
        val repository = newRepository()
        repository.save(
            UserSettings(
                userName = "  Rosa  ",
                assistantName = "",
                textSize = TextSize.ENORME,
                highContrast = true,
                speechRate = SpeechRate.MUY_LENTA,
                speakOnOpen = false,
                onboardingCompleted = true,
            ),
        )

        val saved = repository.settings.first()

        assertEquals(SpeechRate.MUY_LENTA, saved.speechRate)
        assertEquals(false, saved.speakOnOpen)

        assertEquals("Rosa", saved.userName)
        assertEquals(DEFAULT_ASSISTANT_NAME, saved.assistantName)
        assertEquals(TextSize.ENORME, saved.textSize)
        assertEquals(true, saved.highContrast)
        assertEquals(true, saved.onboardingCompleted)
    }

    @Test
    fun borrarMisDatosVuelveALaConfiguracionInicial() = runBlocking {
        val repository = newRepository()
        repository.save(UserSettings(userName = "Rosa", onboardingCompleted = true))

        repository.clear()

        assertEquals(UserSettings(), repository.settings.first())
    }

    @Test
    fun laClaveDeGeminiSeGuardaCifradaYNoEnLosAjustes() = runBlocking {
        val secrets = FakeSecretStore()
        val repository = newRepository(secrets)

        repository.save(UserSettings(userName = "Rosa", cloudApiKey = "  clave-secreta-123  "))

        assertEquals("clave-secreta-123", secrets.value)
        assertEquals("clave-secreta-123", repository.settings.first().cloudApiKey)
        assertFalse(settingsFileText().contains("clave-secreta-123"))
    }

    @Test
    fun laClaveAntiguaSinCifrarPasaAlAlmacenCifrado() = runBlocking {
        // Una versión anterior guardó la clave junto con los demás ajustes.
        newRepository(secrets = null).save(UserSettings(userName = "Rosa", cloudApiKey = "clave-vieja"))
        assertTrue(settingsFileText().contains("clave-vieja"))

        val secrets = FakeSecretStore()
        val settings = newRepository(secrets).settings.first()

        assertEquals("clave-vieja", settings.cloudApiKey)
        assertEquals("Rosa", settings.userName)
        assertEquals("clave-vieja", secrets.value)
        assertFalse(settingsFileText().contains("clave-vieja"))
    }

    @Test
    fun borrarLaClaveLaQuitaDelAlmacen() = runBlocking {
        val secrets = FakeSecretStore("clave")
        val repository = newRepository(secrets)

        repository.save(repository.settings.first().copy(cloudApiKey = ""))

        assertNull(secrets.value)
        assertEquals("", repository.settings.first().cloudApiKey)
    }

    @Test
    fun borrarMisDatosBorraTambienLaClave() = runBlocking {
        val secrets = FakeSecretStore()
        val repository = newRepository(secrets)
        repository.save(UserSettings(userName = "Rosa", cloudApiKey = "clave"))

        repository.clear()

        assertNull(secrets.value)
        assertEquals(UserSettings(), repository.settings.first())
    }
}
