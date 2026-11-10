package ec.mnexo

import android.os.Bundle
import ec.mnexo.understanding.HttpJsonPoster
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

class MainActivity : ComponentActivity() {
    private val mnexo get() = application as MnexoApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        setContent {
            App(
                settingsRepository = mnexo.settingsRepository,
                speaker = mnexo.speaker,
                listener = mnexo.listener,
                voiceProfiles = mnexo.voiceProfiles,
                conversations = mnexo.conversations,
                localAi = mnexo.localAi,
                knowledge = mnexo.knowledge,
                cloudPoster = HttpJsonPoster(),
                bundledCloudKey = mnexo.bundledCloudKey,
            )
        }
    }

    override fun onStop() {
        super.onStop()
        // Si la persona sale de la app, el asistente deja de hablar.
        mnexo.speaker.stop()
    }
}
