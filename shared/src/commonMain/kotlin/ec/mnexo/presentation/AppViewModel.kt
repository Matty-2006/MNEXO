package ec.mnexo.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ec.mnexo.data.settings.SettingsRepository
import ec.mnexo.data.settings.UserSettings
import ec.mnexo.listening.ListenProblem
import ec.mnexo.listening.ListenResult
import ec.mnexo.listening.Listener
import ec.mnexo.listening.ListenerState
import ec.mnexo.conversation.AppAction
import ec.mnexo.conversation.ConversationContext
import ec.mnexo.conversation.ConversationEngine
import ec.mnexo.conversation.ConversationStore
import ec.mnexo.conversation.ConversationTurn
import ec.mnexo.conversation.SystemTime
import ec.mnexo.conversation.TimeProvider
import ec.mnexo.conversation.TurnRole
import ec.mnexo.conversation.currentEpochMillis
import ec.mnexo.data.settings.DEFAULT_ASSISTANT_NAME
import ec.mnexo.listening.VoiceSampleResult
import ec.mnexo.listening.WakeResult
import kotlinx.coroutines.withTimeoutOrNull
import ec.mnexo.knowledge.KnowledgeService
import ec.mnexo.knowledge.Question
import ec.mnexo.device.DevicePlatform
import ec.mnexo.device.DeviceProfile
import ec.mnexo.understanding.BasicOnlyAi
import ec.mnexo.understanding.LocalAi
import ec.mnexo.understanding.LocalAiStatus
import ec.mnexo.understanding.RuleBasedUnderstander
import ec.mnexo.understanding.TieredUnderstander
import ec.mnexo.understanding.CloudStatus
import ec.mnexo.understanding.GeminiBrain
import ec.mnexo.understanding.JsonPoster
import ec.mnexo.understanding.RecentTurn
import ec.mnexo.understanding.Understanding
import kotlinx.coroutines.flow.first
import ec.mnexo.voiceprint.VoiceCheck
import ec.mnexo.voiceprint.VoicePrints
import ec.mnexo.voiceprint.VoiceProfileStore
import kotlinx.coroutines.Job
import ec.mnexo.voice.Phrases
import ec.mnexo.voice.NaturalVoice
import ec.mnexo.voice.FallbackSpeaker
import ec.mnexo.voice.NaturalVoiceState
import ec.mnexo.voice.SpeakerState
import ec.mnexo.voice.Speaker
import ec.mnexo.voice.SpeechRate
import ec.mnexo.voice.VoiceSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okio.IOException

sealed interface AppUiState {
    /** Leyendo las preferencias guardadas (dura una fracción de segundo). */
    data object Loading : AppUiState

    /** Primera vez: falta la configuración inicial. */
    data class Onboarding(val settings: UserSettings) : AppUiState

    data class Ready(val settings: UserSettings) : AppUiState
}

/**
 * Lógica de la app separada de las pantallas (patrón MVVM).
 * Sobrevive cuando Android recrea la pantalla, por ejemplo al girar el celular.
 */
/** Estado del registro de voz (5 frases). */
data class EnrollmentUi(
    /** Frase que toca grabar (0 a 4). */
    val phraseIndex: Int = 0,
    val recording: Boolean = false,
    /** Mensaje de la última frase: "¡Bien!", "Fue muy corta"... */
    val message: String? = null,
    val finished: Boolean = false,
    /** Qué tan consistentes salieron las frases (0 a 1); baja = conviene repetir. */
    val consistency: Float? = null,
)

class AppViewModel(
    private val repository: SettingsRepository,
    private val speaker: Speaker,
    private val listener: Listener,
    private val voiceProfiles: VoiceProfileStore,
    private val conversations: ConversationStore,
    /** IA local (nivel 2). Por defecto, solo el nivel 1. */
    private val localAi: LocalAi = BasicOnlyAi(DeviceProfile(totalRamMb = 0, cpuCores = 1, platform = DevicePlatform.ANDROID)),
    /** Preguntas reales con internet (fútbol, Wikipedia). null = no disponible. */
    private val knowledge: KnowledgeService? = null,
    /** Conexión para la IA en la nube (Gemini). null = sin nube (pruebas, o plataforma sin red). */
    cloudPoster: JsonPoster? = null,
    /** Voz natural (Kokoro) para descargar desde Ajustes; null donde no existe. */
    private val naturalVoice: NaturalVoice? = null,
    /** Clave de Gemini incluida en el instalador; se usa si en Ajustes no se escribió otra. */
    private val bundledCloudKey: String? = null,
    time: TimeProvider = SystemTime,
) : ViewModel() {

    private val rules = RuleBasedUnderstander { currentSettings()?.assistantName ?: DEFAULT_ASSISTANT_NAME }

    private val engine = ConversationEngine(understander = rules, time = time)

    /** Nivel 1 al instante; nivel 2 (IA local) solo si el nivel 1 duda y la IA está lista y encendida. */
    /** Cerebro en la nube: la clave la escribe la persona en Ajustes. */
    private val cloud: GeminiBrain? = cloudPoster?.let { poster ->
        GeminiBrain(poster, apiKey = { currentSettings()?.cloudApiKey?.ifBlank { null } ?: bundledCloudKey }, time = time)
    }

    /** Nube (si se puede) → IA del equipo → reglas. Las órdenes claras y "para" no esperan a ninguna IA. */
    private val understander = TieredUnderstander(
        basic = rules,
        localAi = localAi,
        enabled = { currentSettings()?.useLocalAi == true },
        cloud = cloud,
        cloudEnabled = { currentSettings()?.let { it.useInternet && it.useCloudAi } == true },
        assistantName = { currentSettings()?.assistantName ?: DEFAULT_ASSISTANT_NAME },
        nowMs = ::currentEpochMillis,
    )

    /** El instalador ya trae una clave de Gemini (no hace falta escribirla). */
    val hasBundledCloudKey: Boolean get() = !bundledCloudKey.isNullOrBlank()

    /** Estado de la IA en la nube, para Ajustes. */
    val cloudStatus: StateFlow<CloudStatus> = cloud?.status ?: MutableStateFlow(CloudStatus.NoKey)

    /** Últimos turnos, para que la IA en la nube entienda "¿y el Emelec?" (solo en memoria). */
    private val recentForCloud = ArrayDeque<RecentTurn>()

    /** Lo que el asistente recuerda de esta conversación (por ejemplo, el último ajuste para "un poco más"). */
    private var conversationContext = ConversationContext()

    val uiState: StateFlow<AppUiState> = repository.settings
        .map { if (it.onboardingCompleted) AppUiState.Ready(it) else AppUiState.Onboarding(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppUiState.Loading)

    val speakerState: StateFlow<SpeakerState> = speaker.state

    private val _errorMessage = MutableStateFlow<String?>(null)

    /** Mensaje para la persona si algo no se pudo guardar; null si todo va bien. */
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _lastSpoken = MutableStateFlow<String?>(null)

    /** Última frase dicha, para poder repetirla. */
    val lastSpoken: StateFlow<String?> = _lastSpoken.asStateFlow()

    /** El saludo automático se dice una sola vez por apertura de la app, no cada vez que se gira la pantalla. */
    private var greetedThisSession = false

    fun completeOnboarding(settings: UserSettings) = save(settings.copy(onboardingCompleted = true))

    fun updateSettings(settings: UserSettings) {
        // Si se vuelve a encender la IA, se comprueba otra vez (pudo instalarse mientras estaba apagada).
        if (settings.useLocalAi && currentSettings()?.useLocalAi == false) checkLocalAi()
        save(settings)
        // La clave pudo cambiar: se vuelve a calcular el estado de la nube cuando se guarde.
        viewModelScope.launch {
            repository.settings.first { it.cloudApiKey == settings.cloudApiKey.trim() }
            cloud?.refreshKeyStatus()
        }
    }

    fun deleteAllData() {
        pauseHandsFree()
        cancelThinking()
        stopListening()
        speaker.stop()
        _lastSpoken.value = null
        _pendingUnknown.value = null
        conversationContext = ConversationContext()
        recentForCloud.clear()
        viewModelScope.launch {
            try {
                deleteVoiceProfileNow()
                conversations.clear()
                repository.clear()
                _errorMessage.value = null
            } catch (e: IOException) {
                _errorMessage.value = "No pude borrar tus datos. Inténtalo de nuevo."
            }
        }
    }

    fun dismissError() {
        _errorMessage.value = null
    }

    // ---- Voz ----

    /** Llamado al mostrar la pantalla principal: saluda si la persona lo tiene activado. */
    fun greetIfNeeded() {
        if (greetedThisSession) return
        val settings = currentSettings() ?: return
        greetedThisSession = true
        if (settings.speakOnOpen) say(Phrases.greeting(settings), settings.speechRate)
    }

    fun speakGreeting() {
        val settings = currentSettings() ?: return
        say(Phrases.greeting(settings), settings.speechRate)
    }

    fun repeatLast() {
        val settings = currentSettings() ?: return
        _lastSpoken.value?.let { say(it, settings.speechRate) }
    }

    /** "Más despacio": baja un nivel la velocidad, la deja guardada y repite la última frase. */
    fun repeatSlower() {
        val settings = currentSettings() ?: return
        val slower = settings.speechRate.slower()
        if (slower != settings.speechRate) save(settings.copy(speechRate = slower))
        _lastSpoken.value?.let { say(it, slower) }
    }

    /** Muestra cómo suena una velocidad sin guardarla todavía. */
    fun previewRate(rate: SpeechRate) {
        say(Phrases.rateSample(rate), rate)
    }

    /** Muestra cómo suena una voz sin guardarla todavía. */
    fun previewSource(source: VoiceSource) {
        val settings = currentSettings() ?: return
        say(Phrases.sourceSample(source), settings.speechRate, source)
    }

    fun stopSpeaking() = speaker.stop()

    /** Voces que se pueden elegir en este equipo. */
    val voiceSources: List<VoiceSource> get() = speaker.availableSources

    /** La voz natural resultó lenta en este equipo (se explica en Ajustes). */
    val naturalVoiceTooSlow: Boolean get() = (speaker as? FallbackSpeaker)?.naturalIsTooSlow == true

    val naturalVoiceState: StateFlow<NaturalVoiceState?> = naturalVoice?.state ?: MutableStateFlow(null)

    fun downloadNaturalVoice() {
        naturalVoice?.download()
        // Al terminar, se presenta con su voz nueva.
        viewModelScope.launch {
            naturalVoiceState.first { it == NaturalVoiceState.Ready || it is NaturalVoiceState.Failed }
            if (naturalVoiceState.value == NaturalVoiceState.Ready) {
                currentSettings()?.let { say(Phrases.sourceSample(VoiceSource.NATURAL), it.speechRate, VoiceSource.NATURAL) }
            }
        }
    }

    fun cancelNaturalVoiceDownload() = naturalVoice?.cancelDownload()

    // ---- Oído ----

    val listenerState: StateFlow<ListenerState> = listener.state

    val listenModelSizeMb: Long get() = listener.modelSizeMb

    private var listenJob: Job? = null

    fun downloadListenModel() = listener.downloadModel()

    fun cancelListenModelDownload() = listener.cancelDownload()

    /** Escucha una frase y confirma en voz alta lo que entendió. */
    fun startListening() {
        if (listenJob?.isActive == true) return
        val settings = currentSettings() ?: return
        // El micrófono es uno solo: el modo manos libres lo suelta mientras tanto.
        val handsFree = handsFreeJob
        pauseHandsFree()
        // Se calla antes de escuchar, para no oírse a sí mismo; lo que estaba pensando ya no importa.
        cancelThinking()
        speaker.stop()
        _pendingUnknown.value = null
        listenJob = viewModelScope.launch {
            try {
                handsFree?.join() // espera a que el micrófono quede libre
                handleListenResult(listener.listen(voiceCheckFor(settings)), settings)
            } finally {
                // Esta escucha ya terminó: se libera el turno para que manos libres pueda volver.
                if (listenJob === coroutineContext[Job]) listenJob = null
                resumeHandsFree()
            }
        }
    }

    private fun handleListenResult(result: ListenResult, settings: UserSettings) {
        when (result) {
            is ListenResult.Heard -> handleUserText(result.text)
            is ListenResult.UnknownSpeaker -> {
                // No se repite en voz alta lo que dijo otra persona (privacidad); se pregunta si es el dueño.
                _pendingUnknown.value = result.text
                say(Phrases.UNKNOWN_SPEAKER, settings.speechRate)
            }
            ListenResult.NothingHeard -> say(Phrases.NOTHING_HEARD, settings.speechRate)
            is ListenResult.Failed -> say(Phrases.listenProblemMessage(result.problem), settings.speechRate)
        }
    }

    /** Si hay huella registrada y la persona lo pidió, solo se acepta la voz del dueño. */
    private fun voiceCheckFor(settings: UserSettings): VoiceCheck? =
        voiceProfile?.takeIf { settings.ownerVoiceOnly }?.let { VoiceCheck(it, settings.voiceCheckLevel.threshold) }

    // ---- Manos libres: "Oye MNEXO" ----

    private var handsFreeJob: Job? = null
    private var appVisible = true

    /** Cuántas frases ha dicho el asistente: si cambia mientras escucha, lo oído pudo ser su propia voz. */
    private var spokenCount = 0

    private val _handsFreeListening = MutableStateFlow(false)

    /** El modo manos libres está escuchando ahora (se muestra "Di «Oye MNEXO»..."). */
    val handsFreeListening: StateFlow<Boolean> = _handsFreeListening.asStateFlow()

    /** La persona enciende o apaga "Escucharme sin tocar". */
    fun setHandsFree(enabled: Boolean) {
        val settings = currentSettings() ?: return
        save(settings.copy(handsFree = enabled))
        if (enabled) {
            say("Listo. Cuando me necesites, di «Oye ${settings.assistantName}» y lo que quieras.", settings.speechRate)
            if (appVisible && _enrollment.value == null && listenJob?.isActive != true) startHandsFree()
        } else {
            pauseHandsFree()
            say("Listo. Ya no te escucho hasta que toques el botón.", settings.speechRate)
        }
    }

    /** La app se ve en pantalla: si manos libres está encendido, empieza a escuchar. */
    fun onAppVisible() {
        appVisible = true
        resumeHandsFree()
    }

    /** La app pasó a segundo plano: se suelta el micrófono (privacidad y batería). */
    fun onAppHidden() {
        appVisible = false
        pauseHandsFree()
    }

    private fun resumeHandsFree() {
        val settings = currentSettings() ?: return
        if (settings.handsFree && appVisible && _enrollment.value == null && listenJob?.isActive != true) startHandsFree()
    }

    private fun startHandsFree() {
        if (handsFreeJob?.isActive == true) return
        val job = viewModelScope.launch { handsFreeLoop() }
        handsFreeJob = job
        _handsFreeListening.value = true
        job.invokeOnCompletion { if (handsFreeJob === job || handsFreeJob == null) _handsFreeListening.value = false }
    }

    private fun pauseHandsFree() {
        handsFreeJob?.cancel()
        handsFreeJob = null
        _handsFreeListening.value = false
    }

    private suspend fun handsFreeLoop() {
        while (true) {
            // No escucha mientras habla (se oiría a sí mismo) ni mientras piensa una respuesta.
            speaker.state.first { it != SpeakerState.Speaking }
            _thinking.first { !it }
            val settings = currentSettings() ?: return
            val spokenBefore = spokenCount
            val result = listener.waitForCall(settings.assistantName, voiceCheckFor(settings))
            // Si el asistente habló mientras se escuchaba, lo oído puede ser su propia voz: se descarta.
            if (spokenCount != spokenBefore || speaker.state.value == SpeakerState.Speaking) continue
            when (result) {
                is WakeResult.Command -> handleUserText(result.text)
                WakeResult.Called -> {
                    say("¿Sí? Dime.", settings.speechRate)
                    awaitSpeechEnd()
                    handleListenResult(listener.listen(voiceCheckFor(settings)), settings)
                }
                WakeResult.Ignored, WakeResult.Silence -> Unit
                is WakeResult.Failed -> {
                    // Sin micrófono o sin permiso: se avisa una vez y se deja de intentar.
                    say(Phrases.listenProblemMessage(result.problem), settings.speechRate)
                    return
                }
            }
        }
    }

    /** Espera a que termine de decir la última frase (si llega a empezar en 3 s). */
    private suspend fun awaitSpeechEnd() {
        withTimeoutOrNull(3_000) { speaker.state.first { it == SpeakerState.Speaking } }
        speaker.state.first { it != SpeakerState.Speaking }
    }

    // ---- Conversación ----

    /** Los últimos turnos de la conversación, para mostrarlos en pantalla. */
    val recentTurns: StateFlow<List<ConversationTurn>> = conversations.recent(RECENT_TURNS)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _settingsRequested = MutableStateFlow(false)

    /** La persona pidió por voz abrir los ajustes. */
    val settingsRequested: StateFlow<Boolean> = _settingsRequested.asStateFlow()

    fun onSettingsOpened() {
        _settingsRequested.value = false
    }

    /** La persona escribió en lugar de hablar: se trata igual que si lo hubiera dicho. */
    fun sendTypedText(text: String) {
        if (text.isBlank()) return
        cancelThinking()
        stopListening()
        speaker.stop()
        handleUserText(text.trim())
    }

    // ---- Comprensión escalonada (nivel 1 + IA local) ----

    /** Estado de la IA local, para Ajustes. */
    val localAiStatus: StateFlow<LocalAiStatus> = localAi.status

    /** Capacidad del equipo medida al abrir la app ("7,3 GB de memoria y 12 núcleos"). */
    val device: DeviceProfile get() = localAi.device

    private val _thinking = MutableStateFlow(false)

    /** La IA local está pensando la respuesta (se muestra "Pensando…"). */
    val thinking: StateFlow<Boolean> = _thinking.asStateFlow()

    private var thinkJob: Job? = null
    private var checkJob: Job? = null

    /** Busca la IA local y mide su velocidad (al abrir la app y con "Volver a comprobar"). */
    fun checkLocalAi() {
        if (checkJob?.isActive == true) return
        checkJob = viewModelScope.launch { localAi.check() }
    }

    private fun cancelThinking() {
        thinkJob?.cancel()
        thinkJob = null
        _thinking.value = false
    }

    /**
     * Entiende la frase: si el nivel 1 está seguro, responde al instante; si duda y la IA local está
     * lista, la consulta mientras muestra "Pensando…".
     */
    private fun handleUserText(text: String) {
        if (currentSettings() == null) return
        val quick = understander.quick(text)
        if (!understander.willThink(quick)) {
            respondTo(quick)
            return
        }
        cancelThinking()
        _thinking.value = true
        val job = viewModelScope.launch {
            // El contexto se toma antes de agregar esta frase (la frase va aparte).
            val understanding = understander.refine(quick, recentForCloud.toList())
            _thinking.value = false
            respondTo(understanding)
        }
        thinkJob = job
        job.invokeOnCompletion { if (thinkJob === job) _thinking.value = false }
    }

    /**
     * Corazón de la conversación: con la frase ya entendida, ejecuta la acción (si la hay), responde en
     * voz alta y guarda ambos turnos en el historial.
     */
    private fun respondTo(understanding: Understanding) {
        val settings = currentSettings() ?: return
        val text = understanding.text
        val (outcome, newContext) = engine.respond(understanding, settings, conversationContext)
        conversationContext = newContext
        remember(ConversationTurn(TurnRole.PERSONA, text, outcome.understanding.intent.name, currentEpochMillis()))

        val effectiveSettings = (outcome.action as? AppAction.UpdateSettings)?.settings ?: settings
        when (val action = outcome.action) {
            AppAction.None -> Unit
            AppAction.StopSpeaking -> speaker.stop()
            AppAction.RepeatLast -> repeatLast()
            AppAction.RepeatSlower -> repeatSlower()
            AppAction.OpenSettings -> _settingsRequested.value = true
            is AppAction.UpdateSettings -> save(action.settings)
            is AppAction.LookUp -> lookUp(action.question)
            AppAction.ClearHistory -> clearHistory()
        }
        outcome.reply?.let { reply ->
            // Si cambió la velocidad, la respuesta ya se dice a la velocidad nueva.
            say(reply, effectiveSettings.speechRate)
        }
        val assistantText = when {
            outcome.reply != null -> outcome.reply
            // La respuesta de una búsqueda llega después y se guarda entonces.
            outcome.action is AppAction.LookUp || outcome.action == AppAction.StopSpeaking -> null
            else -> _lastSpoken.value
        }
        assistantText?.let { remember(ConversationTurn(TurnRole.ASISTENTE, it, timestampMs = currentEpochMillis())) }
    }

    /** Borra el historial guardado (ya confirmado por la persona con un «sí»). */
    private fun clearHistory() {
        recentForCloud.clear()
        viewModelScope.launch {
            try {
                conversations.clear()
            } catch (e: Exception) {
                _errorMessage.value = "No pude borrar la conversación. Inténtalo de nuevo."
            }
        }
    }

    /** Busca la respuesta en internet mientras muestra "Pensando…", y luego la dice. */
    private fun lookUp(question: Question) {
        val service = knowledge
        if (service == null) {
            currentSettings()?.let { say(KnowledgeService.NO_CONNECTION, it.speechRate) }
            return
        }
        _thinking.value = true
        val job = viewModelScope.launch {
            val answer = service.answer(question)
            _thinking.value = false
            currentSettings()?.let { say(answer, it.speechRate) }
            remember(ConversationTurn(TurnRole.ASISTENTE, answer, timestampMs = currentEpochMillis()))
        }
        // No se cancela el trabajo anterior: puede ser justo el que llamó aquí (comprensión con IA).
        thinkJob = job
        job.invokeOnCompletion { if (thinkJob === job) _thinking.value = false }
    }

    private fun remember(turn: ConversationTurn) {
        recentForCloud.addLast(RecentTurn(fromPerson = turn.role == TurnRole.PERSONA, text = turn.text))
        while (recentForCloud.size > 4) recentForCloud.removeFirst()
        viewModelScope.launch {
            try {
                conversations.add(turn)
            } catch (e: Exception) {
                // El historial es una ayuda; si no se puede guardar, la conversación sigue igual.
            }
        }
    }

    // ---- Una sola voz ----

    /** Huella del dueño en memoria (descifrada solo mientras la app está abierta). */
    private var voiceProfile: FloatArray? = null

    private val _hasVoiceProfile = MutableStateFlow(false)
    val hasVoiceProfile: StateFlow<Boolean> = _hasVoiceProfile.asStateFlow()

    private val _pendingUnknown = MutableStateFlow<String?>(null)

    /** Lo que dijo una voz que no se reconoció como la del dueño, a la espera de "Sí, soy yo". */
    val pendingUnknown: StateFlow<String?> = _pendingUnknown.asStateFlow()

    init {
        viewModelScope.launch {
            voiceProfile = voiceProfiles.load()
            _hasVoiceProfile.value = voiceProfile != null
        }
        // Al abrir: busca la IA local en segundo plano. Mientras tanto se entiende con el nivel 1.
        viewModelScope.launch {
            val settings = repository.settings.first()
            if (settings.useLocalAi) checkLocalAi()
        }
        // Estado de la nube cuando ya se leyeron los ajustes (la clave puede estar ahí o en el instalador).
        viewModelScope.launch {
            uiState.first { it !is AppUiState.Loading }
            cloud?.refreshKeyStatus()
        }
    }

    /** La persona confirma que sí era ella: se acepta lo que dijo. */
    fun confirmUnknownSpeakerIsOwner() {
        val text = _pendingUnknown.value ?: return
        _pendingUnknown.value = null
        handleUserText(text)
    }

    fun ignoreUnknownSpeaker() {
        _pendingUnknown.value = null
        speaker.stop()
    }

    private val _enrollment = MutableStateFlow<EnrollmentUi?>(null)

    /** Registro de voz en curso; null si no se está registrando. */
    val enrollment: StateFlow<EnrollmentUi?> = _enrollment.asStateFlow()

    private val enrollmentSamples = mutableListOf<FloatArray>()

    fun startEnrollment() {
        // Primero se marca el registro: así el modo manos libres no vuelve a tomar el micrófono.
        enrollmentSamples.clear()
        _enrollment.value = EnrollmentUi()
        pauseHandsFree()
        stopListening()
    }

    /** Lee en voz alta la frase que toca, para quien prefiere repetirla en lugar de leerla. */
    fun speakEnrollmentPhrase() {
        val state = _enrollment.value ?: return
        val settings = currentSettings() ?: return
        say(VoicePrints.ENROLLMENT_PHRASES[state.phraseIndex], settings.speechRate)
    }

    fun recordEnrollmentPhrase() {
        val state = _enrollment.value ?: return
        if (state.recording || state.finished || listenJob?.isActive == true) return
        speaker.stop()
        _enrollment.value = state.copy(recording = true, message = null)
        listenJob = viewModelScope.launch {
            val current = _enrollment.value ?: return@launch
            _enrollment.value = when (val result = listener.recordVoiceSample()) {
                is VoiceSampleResult.Sample -> {
                    enrollmentSamples += result.embedding
                    if (enrollmentSamples.size < VoicePrints.ENROLLMENT_PHRASES.size) {
                        current.copy(phraseIndex = current.phraseIndex + 1, recording = false, message = "¡Bien! Sigamos.")
                    } else {
                        finishEnrollment(current)
                    }
                }
                VoiceSampleResult.TooShort ->
                    current.copy(recording = false, message = "Fue muy corta. Lee la frase completa, sin prisa.")
                VoiceSampleResult.NothingHeard ->
                    current.copy(recording = false, message = "No te escuché. Toca Grabar y lee la frase.")
                is VoiceSampleResult.Failed ->
                    current.copy(recording = false, message = Phrases.listenProblemMessage(result.problem))
            }
        }
    }

    private suspend fun finishEnrollment(current: EnrollmentUi): EnrollmentUi {
        val profile = VoicePrints.average(enrollmentSamples)
        val consistency = VoicePrints.consistency(enrollmentSamples)
        return try {
            voiceProfiles.save(profile)
            voiceProfile = profile
            _hasVoiceProfile.value = true
            currentSettings()?.let { say("Listo. Ya reconozco tu voz.", it.speechRate) }
            current.copy(recording = false, finished = true, consistency = consistency, message = null)
        } catch (e: Exception) {
            current.copy(recording = false, message = "No pude guardar tu voz. Inténtalo de nuevo.")
        } finally {
            enrollmentSamples.clear()
        }
    }

    fun closeEnrollment() {
        stopListening()
        enrollmentSamples.clear()
        _enrollment.value = null
        resumeHandsFree()
    }

    fun deleteVoiceProfile() {
        viewModelScope.launch { deleteVoiceProfileNow() }
    }

    private suspend fun deleteVoiceProfileNow() {
        voiceProfiles.delete()
        voiceProfile = null
        _hasVoiceProfile.value = false
    }

    fun stopListening() {
        listenJob?.cancel()
        listenJob = null
    }

    /** Si la persona negó el permiso del micrófono, se le explica cómo darlo. */
    fun onMicrophonePermissionDenied() {
        val settings = currentSettings() ?: return
        say(Phrases.listenProblemMessage(ListenProblem.PERMISSION_DENIED), settings.speechRate)
    }

    fun openVoiceSetup(): Boolean = speaker.openVoiceSetup()

    override fun onCleared() {
        handsFreeJob?.cancel()
        thinkJob?.cancel()
        listenJob?.cancel()
        speaker.stop()
    }

    /** Todo lo que dice el asistente pasa por aquí: aplica la voz elegida y recuerda la frase. */
    private fun say(text: String, rate: SpeechRate, source: VoiceSource? = null) {
        spokenCount++
        _lastSpoken.value = text
        (source ?: currentSettings()?.voiceSource)?.let(speaker::setPreferredSource)
        speaker.speak(text, rate)
    }

    private fun currentSettings(): UserSettings? = when (val state = uiState.value) {
        is AppUiState.Ready -> state.settings
        is AppUiState.Onboarding -> state.settings
        AppUiState.Loading -> null
    }

    private fun save(settings: UserSettings) {
        viewModelScope.launch {
            try {
                repository.save(settings)
                _errorMessage.value = null
            } catch (e: IOException) {
                _errorMessage.value = "No pude guardar los cambios. Inténtalo de nuevo."
            }
        }
    }

    private companion object {
        /** Cuántos turnos recientes se muestran en pantalla. */
        const val RECENT_TURNS = 6
    }
}
