package ec.mnexo.presentation

import ec.mnexo.conversation.ConversationStore
import ec.mnexo.conversation.ConversationTurn
import ec.mnexo.conversation.TurnRole
import ec.mnexo.data.settings.SettingsRepository
import ec.mnexo.data.settings.TextSize
import ec.mnexo.data.settings.UserSettings
import ec.mnexo.listening.ListenResult
import ec.mnexo.listening.Listener
import ec.mnexo.listening.ListenerState
import ec.mnexo.listening.VoiceSampleResult
import ec.mnexo.voiceprint.VoiceCheck
import ec.mnexo.voiceprint.VoicePrints
import ec.mnexo.voiceprint.VoiceProfileStore
import ec.mnexo.voice.Phrases
import ec.mnexo.voice.Speaker
import ec.mnexo.voice.SpeakerState
import ec.mnexo.voice.SpeechRate
import ec.mnexo.understanding.FakeLocalAi
import ec.mnexo.understanding.IntentType
import ec.mnexo.understanding.LocalAi
import ec.mnexo.understanding.Understanding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import ec.mnexo.understanding.CloudStatus
import ec.mnexo.understanding.HttpReply
import ec.mnexo.understanding.JsonPoster
import ec.mnexo.listening.WakeResult
import ec.mnexo.knowledge.EspnFixtures
import ec.mnexo.knowledge.JsonFetcher
import ec.mnexo.knowledge.KnowledgeService
import kotlinx.datetime.TimeZone
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlin.test.assertFalse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Doble de prueba: guarda en memoria en lugar de un archivo. */
private class FakeSettingsRepository(initial: UserSettings) : SettingsRepository {
    override val settings = MutableStateFlow(initial)
    override suspend fun save(settings: UserSettings) {
        this.settings.value = settings
    }
    override suspend fun clear() {
        settings.value = UserSettings()
    }
}

/** Doble de prueba: anota lo que se le pidió decir en lugar de sonar. */
private class FakeSpeaker : Speaker {
    val spoken = mutableListOf<Pair<String, SpeechRate>>()
    var stopCalls = 0
    override val state: StateFlow<SpeakerState> = MutableStateFlow(SpeakerState.Idle)
    override fun speak(text: String, rate: SpeechRate) {
        spoken += text to rate
    }
    override fun stop() {
        stopCalls++
    }
    override fun openVoiceSetup() = true
}

/** Doble de prueba: devuelve el resultado que la prueba le indique y anota si se pidió comprobar la voz. */
private class FakeListener(
    private val result: ListenResult = ListenResult.NothingHeard,
    private val sample: VoiceSampleResult = VoiceSampleResult.Sample(floatArrayOf(1f, 0f), 2f),
) : Listener {
    var lastVoiceCheck: VoiceCheck? = null
    override val state = MutableStateFlow<ListenerState>(ListenerState.Ready)
    override val modelSizeMb = 131L
    override fun downloadModel() {}
    override fun cancelDownload() {}
    override suspend fun listen(voiceCheck: VoiceCheck?): ListenResult {
        lastVoiceCheck = voiceCheck
        return result
    }
    override suspend fun recordVoiceSample() = sample
}

/** Doble de prueba: historial de conversación en memoria. */
private class FakeConversations : ConversationStore {
    val turns = MutableStateFlow<List<ConversationTurn>>(emptyList())
    override fun recent(limit: Int): Flow<List<ConversationTurn>> = turns.map { it.takeLast(limit) }
    override suspend fun add(turn: ConversationTurn) {
        turns.value = turns.value + turn
    }
    override suspend fun clear() {
        turns.value = emptyList()
    }
}

/** Doble de prueba: guarda la huella en memoria. */
private class FakeProfileStore(var profile: FloatArray? = null) : VoiceProfileStore {
    override suspend fun load() = profile
    override suspend fun save(profile: FloatArray) {
        this.profile = profile
    }
    override suspend fun delete() {
        profile = null
    }
}

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class AppViewModelTest {

    private val ready = UserSettings(userName = "Rosa", onboardingCompleted = true, speechRate = SpeechRate.NORMAL)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun saludaUnaSolaVezAunqueSeLlameVariasVeces() = runTest {
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.greetIfNeeded()
        viewModel.greetIfNeeded()

        assertEquals(listOf(Phrases.greeting(ready) to SpeechRate.NORMAL), speaker.spoken)
    }

    @Test
    fun noSaludaSiLaPersonaLoDesactivo() = runTest {
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(FakeSettingsRepository(ready.copy(speakOnOpen = false)), speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.greetIfNeeded()

        assertTrue(speaker.spoken.isEmpty())
    }

    @Test
    fun masDespacioRepiteLaUltimaFraseYGuardaLaNuevaVelocidad() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.speakGreeting()
        viewModel.repeatSlower()

        assertEquals(Phrases.greeting(ready) to SpeechRate.PAUSADA, speaker.spoken.last())
        assertEquals(SpeechRate.PAUSADA, repository.settings.value.speechRate)
    }

    @Test
    fun repetirUsaLaMismaFraseYVelocidad() = runTest {
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.speakGreeting()
        viewModel.repeatLast()

        assertEquals(2, speaker.spoken.size)
        assertEquals(speaker.spoken[0], speaker.spoken[1])
    }

    @Test
    fun probarUnaVelocidadNoLaGuarda() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.previewRate(SpeechRate.MUY_LENTA)

        assertEquals(SpeechRate.MUY_LENTA, speaker.spoken.single().second)
        assertEquals(SpeechRate.NORMAL, repository.settings.value.speechRate)
    }

    @Test
    fun alEscucharSeCallaRespondeYGuardaLaConversacion() = runTest {
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val viewModel = AppViewModel(
            FakeSettingsRepository(ready), speaker, FakeListener(ListenResult.Heard("¿qué hora es?")), FakeProfileStore(), conversations,
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startListening()

        assertTrue(speaker.stopCalls > 0, "Debe callarse antes de escuchar para no oírse a sí mismo")
        assertTrue(speaker.spoken.last().first.startsWith("Son las") || speaker.spoken.last().first.startsWith("Es la"))
        val turns = conversations.turns.value
        assertEquals(listOf(TurnRole.PERSONA, TurnRole.ASISTENTE), turns.map { it.role })
        assertEquals("WHAT_TIME", turns.first().intent)
    }

    @Test
    fun escribirFuncionaIgualQueHablarYAplicaElAjuste() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText("haz las letras más grandes")

        assertEquals(TextSize.MUY_GRANDE, repository.settings.value.textSize)
        assertEquals("Listo, puse las letras más grandes.", speaker.spoken.last().first)
    }

    @Test
    fun borrarLaConversacionPorVozPideConfirmacion() = runTest {
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), conversations)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText("qué hora es")
        viewModel.sendTypedText("borra nuestra conversación")
        assertTrue(conversations.turns.value.size >= 4, "todavía no se borró nada")
        assertTrue(speaker.spoken.last().first.startsWith("¿Quieres que borre"))

        viewModel.sendTypedText("sí")
        assertEquals(listOf("Listo, borré nuestra conversación."), conversations.turns.value.map { it.text })
    }

    @Test
    fun noEntendiRepiteLoAnteriorMasDespacio() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText("¿cómo te llamas?")
        val answer = speaker.spoken.last().first
        viewModel.sendTypedText("no entendí")

        assertEquals(answer to SpeechRate.PAUSADA, speaker.spoken.last())
        assertEquals(SpeechRate.PAUSADA, repository.settings.value.speechRate)
    }

    @Test
    fun pedirLosAjustesPorVozLosAbre() = runTest {
        val viewModel = AppViewModel(FakeSettingsRepository(ready), FakeSpeaker(), FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText("abre los ajustes")

        assertTrue(viewModel.settingsRequested.value)
    }

    @Test
    fun siNoEscuchaNadaLoDiceConCalma() = runTest {
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(ListenResult.NothingHeard), FakeProfileStore(), conversations)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startListening()

        assertEquals(Phrases.NOTHING_HEARD, speaker.spoken.last().first)
        assertTrue(conversations.turns.value.isEmpty())
    }

    @Test
    fun conHuellaRegistradaPideComprobarLaVozDelDueno() = runTest {
        val listener = FakeListener(ListenResult.Heard("hola"))
        val viewModel = AppViewModel(FakeSettingsRepository(ready), FakeSpeaker(), listener, FakeProfileStore(floatArrayOf(1f, 0f)), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startListening()

        assertEquals(0.55f, listener.lastVoiceCheck?.threshold)
    }

    @Test
    fun siLaPersonaDesactivaSoloMiVozNoSeComprueba() = runTest {
        val listener = FakeListener(ListenResult.Heard("hola"))
        val viewModel = AppViewModel(
            FakeSettingsRepository(ready.copy(ownerVoiceOnly = false)), FakeSpeaker(), listener, FakeProfileStore(floatArrayOf(1f, 0f)), FakeConversations(),
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startListening()

        assertEquals(null, listener.lastVoiceCheck)
    }

    @Test
    fun conOtraVozNoRepiteLoQueDijoYEsperaSiSoyYo() = runTest {
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val viewModel = AppViewModel(
            FakeSettingsRepository(ready), speaker, FakeListener(ListenResult.UnknownSpeaker("compra algo", 0.2f)), FakeProfileStore(floatArrayOf(1f, 0f)), conversations,
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startListening()

        assertEquals(Phrases.UNKNOWN_SPEAKER, speaker.spoken.last().first)
        assertTrue(conversations.turns.value.isEmpty(), "No se acepta ni se guarda hasta que confirme")

        viewModel.confirmUnknownSpeakerIsOwner()

        assertEquals("compra algo", conversations.turns.value.first().text)
        assertEquals(null, viewModel.pendingUnknown.value)
    }

    @Test
    fun registrarLaVozGuardaLaHuellaTrasCincoFrases() = runTest {
        val store = FakeProfileStore()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), FakeSpeaker(), FakeListener(), store, FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startEnrollment()
        repeat(VoicePrints.ENROLLMENT_PHRASES.size - 1) { viewModel.recordEnrollmentPhrase() }

        assertEquals(null, store.profile, "Con 4 frases todavía no se guarda")
        assertEquals(4, viewModel.enrollment.value?.phraseIndex)

        viewModel.recordEnrollmentPhrase()

        assertTrue(viewModel.enrollment.value?.finished == true)
        assertTrue(viewModel.hasVoiceProfile.value)
        assertTrue(store.profile != null)
    }

    @Test
    fun unaFraseCortaNoAvanzaElRegistro() = runTest {
        val viewModel = AppViewModel(
            FakeSettingsRepository(ready), FakeSpeaker(), FakeListener(sample = VoiceSampleResult.TooShort), FakeProfileStore(), FakeConversations(),
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.startEnrollment()
        viewModel.recordEnrollmentPhrase()

        assertEquals(0, viewModel.enrollment.value?.phraseIndex)
        assertTrue(viewModel.enrollment.value?.message?.contains("corta") == true)
    }

    @Test
    fun borrarMisDatosTambienBorraLaHuellaDeVoz() = runTest {
        val store = FakeProfileStore(floatArrayOf(1f, 0f))
        val viewModel = AppViewModel(FakeSettingsRepository(ready), FakeSpeaker(), FakeListener(), store, FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.deleteAllData()

        assertEquals(null, store.profile)
        assertEquals(false, viewModel.hasVoiceProfile.value)
    }

    @Test
    fun borrarMisDatosCallaAlAsistente() = runTest {
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.deleteAllData()

        assertTrue(speaker.stopCalls > 0)
        assertEquals(null, viewModel.lastSpoken.value)
    }

    // ---- Nivel 2: IA local ----

    private val freePhrase = "oiga no alcanzo a distinguir lo que sale escrito"

    @Test
    fun conLaIaLocalEntiendeUnaFraseLibreYLaAplica() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val ai = FakeLocalAi(answer = IntentType.TEXT_BIGGER)
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), conversations, ai)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText(freePhrase)

        assertEquals(listOf(freePhrase), ai.asked)
        assertEquals(TextSize.MUY_GRANDE, repository.settings.value.textSize)
        assertEquals("Listo, puse las letras más grandes.", speaker.spoken.last().first)
        assertEquals("TEXT_BIGGER", conversations.turns.value.first { it.role == TurnRole.PERSONA }.intent)
        assertFalse(viewModel.thinking.value)
    }

    @Test
    fun siLaPersonaApagoLaIaNoSeLaConsulta() = runTest {
        val speaker = FakeSpeaker()
        val ai = FakeLocalAi(answer = IntentType.TEXT_BIGGER)
        val repository = FakeSettingsRepository(ready.copy(useLocalAi = false))
        val viewModel = AppViewModel(repository, speaker, FakeListener(), FakeProfileStore(), FakeConversations(), ai)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText(freePhrase)

        assertTrue(ai.asked.isEmpty())
        assertEquals(TextSize.GRANDE, repository.settings.value.textSize)
    }

    @Test
    fun muestraPensandoMientrasLaIaResponde() = runTest {
        val speaker = FakeSpeaker()
        val pending = CompletableDeferred<Understanding?>()
        val ai = object : LocalAi by FakeLocalAi() {
            override suspend fun understand(text: String) = pending.await()
        }
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations(), ai)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText(freePhrase)
        assertTrue(viewModel.thinking.value, "Se muestra «Pensando…»")
        val spokenBefore = speaker.spoken.size

        pending.complete(null) // la IA no pudo: se responde con el nivel 1

        assertFalse(viewModel.thinking.value)
        assertEquals(spokenBefore + 1, speaker.spoken.size)
        // Solo con reglas, "escrito" se confunde con "escribir un documento" (y lo dice con honestidad).
        assertTrue(speaker.spoken.last().first.startsWith("Todavía no sé"))
    }

    @Test
    fun hablarDeNuevoCancelaLoQueEstabaPensando() = runTest {
        val speaker = FakeSpeaker()
        val ai = object : LocalAi by FakeLocalAi() {
            override suspend fun understand(text: String): Understanding? = CompletableDeferred<Understanding?>().await()
        }
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations(), ai)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText(freePhrase)
        viewModel.sendTypedText("repite")

        assertFalse(viewModel.thinking.value)
    }

    @Test
    fun alAbrirBuscaLaIaLocalSoloSiEstaEncendida() = runTest {
        var checks = 0
        val ai = object : LocalAi by FakeLocalAi() {
            override suspend fun check() {
                checks++
            }
        }
        AppViewModel(FakeSettingsRepository(ready), FakeSpeaker(), FakeListener(), FakeProfileStore(), FakeConversations(), ai)
        AppViewModel(FakeSettingsRepository(ready.copy(useLocalAi = false)), FakeSpeaker(), FakeListener(), FakeProfileStore(), FakeConversations(), ai)

        assertEquals(1, checks)
    }

    // ---- Preguntas reales (internet) ----

    @Test
    fun unaPreguntaDeFutbolMuestraPensandoYLuegoDiceElResultado() = runTest {
        val speaker = FakeSpeaker()
        val conversations = FakeConversations()
        val page = CompletableDeferred<String>()
        val web = JsonFetcher { raw ->
            val url = raw.replace(Regex("[?&]lang=es&region=ec"), "")
            when {
                url.endsWith("ecu.1/teams") -> EspnFixtures.teams(Triple("2668", "Emelec", "Emelec"))
                url.endsWith("teams/2668/schedule") -> page.await()
                "/teams" in url && "/schedule" !in url -> EspnFixtures.teams()
                else -> EspnFixtures.events()
            }
        }
        val knowledge = KnowledgeService(web, FakeLocalAi(ready = false), { Instant.parse("2026-11-10T00:00:00Z") }, TimeZone.of("America/Guayaquil"))
        val viewModel = AppViewModel(FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), conversations, knowledge = knowledge)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.sendTypedText("¿cómo quedó Emelec?")
        assertTrue(viewModel.thinking.value, "Se muestra «Pensando…» mientras busca")

        page.complete(
            EspnFixtures.events(
                EspnFixtures.event("9", "2026-11-08T21:30Z", "post", "2668" to "Emelec", "1" to "Aucas", 2, 0, scoreAsObject = true),
            ),
        )

        assertFalse(viewModel.thinking.value)
        assertEquals("Ayer, Emelec le ganó 2 a 0 a Aucas.", speaker.spoken.last().first)
        assertEquals("Ayer, Emelec le ganó 2 a 0 a Aucas.", conversations.turns.value.last().text)
    }

    // ---- Manos libres ("Oye MNEXO") ----

    /** Oído que devuelve los llamados indicados, uno por vez, y luego se queda escuchando en silencio. */
    private class HandsFreeListener(vararg calls: WakeResult, val onCall: () -> Unit = {}) : Listener by FakeListener() {
        private val pending = ArrayDeque(calls.toList())
        var waits = 0
        override suspend fun waitForCall(assistantName: String, voiceCheck: VoiceCheck?): WakeResult {
            waits++
            onCall()
            return pending.removeFirstOrNull() ?: awaitCancellation()
        }
    }

    @Test
    fun conManosLibresUnaOrdenDichaConElNombreSeAtiende() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        val listener = HandsFreeListener(WakeResult.Ignored, WakeResult.Command("pon las letras más grandes"))
        val viewModel = AppViewModel(repository, speaker, listener, FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.setHandsFree(true)

        assertTrue(repository.settings.value.handsFree, "Se guardó la preferencia")
        assertEquals(TextSize.MUY_GRANDE, repository.settings.value.textSize, "Se atendió la orden")
        assertEquals("Listo, puse las letras más grandes.", speaker.spoken.last().first)
        assertTrue(viewModel.handsFreeListening.value, "Sigue escuchando el próximo llamado")
    }

    @Test
    fun loQueOyeMientrasElAsistenteHablaSeDescarta() = runTest {
        val repository = FakeSettingsRepository(ready)
        val speaker = FakeSpeaker()
        lateinit var viewModel: AppViewModel
        // Mientras "escucha", el asistente dice algo: lo oído podría ser su propia voz.
        val listener = HandsFreeListener(WakeResult.Command("pon las letras más grandes"), onCall = {
            if (speaker.spoken.size < 3) viewModel.speakGreeting()
        })
        viewModel = AppViewModel(repository, speaker, listener, FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.setHandsFree(true)

        assertEquals(TextSize.GRANDE, repository.settings.value.textSize, "No obedeció a su propia voz")
    }

    @Test
    fun alSalirDeLaAppDejaDeEscucharYAlVolverSigue() = runTest {
        val listener = HandsFreeListener()
        val viewModel = AppViewModel(FakeSettingsRepository(ready.copy(handsFree = true)), FakeSpeaker(), listener, FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        viewModel.onAppVisible()
        assertTrue(viewModel.handsFreeListening.value)

        viewModel.onAppHidden()
        assertFalse(viewModel.handsFreeListening.value, "Suelta el micrófono en segundo plano")

        viewModel.onAppVisible()
        assertTrue(viewModel.handsFreeListening.value)
        assertEquals(2, listener.waits)
    }

    @Test
    fun conIaEnLaNubeLaAppAbreYUsaLaClaveIncluida() = runTest {
        val google = JsonPoster { _, headers, _ ->
            assertEquals("clave-incluida", headers["x-goog-api-key"])
            HttpReply(200, """{"candidates":[{"content":{"parts":[{"text":"{\"intencion\":\"CHAT\",\"respuesta\":\"Aquí estoy contigo.\"}"}]}}]}""")
        }
        val speaker = FakeSpeaker()
        val viewModel = AppViewModel(
            FakeSettingsRepository(ready), speaker, FakeListener(), FakeProfileStore(), FakeConversations(),
            cloudPoster = google, bundledCloudKey = "clave-incluida",
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }

        assertEquals(CloudStatus.Ready, viewModel.cloudStatus.value)
        viewModel.sendTypedText("me siento solita hoy")

        assertEquals("Aquí estoy contigo.", speaker.spoken.last().first)
    }

    @Test
    fun apagarManosLibresSueltaElMicrofono() = runTest {
        val repository = FakeSettingsRepository(ready.copy(handsFree = true))
        val viewModel = AppViewModel(repository, FakeSpeaker(), HandsFreeListener(), FakeProfileStore(), FakeConversations())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.uiState.collect {} }
        viewModel.onAppVisible()

        viewModel.setHandsFree(false)

        assertFalse(viewModel.handsFreeListening.value)
        assertFalse(repository.settings.value.handsFree)
    }
}
