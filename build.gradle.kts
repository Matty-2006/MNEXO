import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins {
    // this is necessary to avoid the plugins to be loaded multiple times
    // in each subproject's classloader
    alias(libs.plugins.androidApplication) apply false
    alias(libs.plugins.androidMultiplatformLibrary) apply false
    alias(libs.plugins.composeMultiplatform) apply false
    alias(libs.plugins.composeCompiler) apply false
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinMultiplatform) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// ---------------------------------------------------------------------------------------------
// Voz propia de MNEXO (sherpa-onnx + voz Piper es_MX "claude").
// Los archivos son grandes, así que no se guardan en Git: se descargan al compilar en
// .voice-cache/ y se comprueba su huella SHA-256. Si el archivo fue alterado, la compilación falla.
// ---------------------------------------------------------------------------------------------

/** Descarga un archivo y verifica su SHA-256. Si ya existe y la huella coincide, no hace nada. */
abstract class DownloadVerified : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val sha256: Property<String>
    @get:OutputFile abstract val destination: RegularFileProperty

    @TaskAction
    fun download() {
        val target = destination.get().asFile
        val expected = sha256.get().lowercase()
        if (target.isFile && sha256Of(target) == expected) return

        target.parentFile.mkdirs()
        val partial = File(target.parentFile, target.name + ".part")
        java.net.URI(url.get()).toURL().openStream().use { input ->
            partial.outputStream().use { output -> input.copyTo(output) }
        }
        val actual = sha256Of(partial)
        if (actual != expected) {
            partial.delete()
            throw GradleException("La huella SHA-256 de ${url.get()} no coincide: se esperaba $expected y llegó $actual")
        }
        Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

val sherpaVersion = "1.13.8"
val sherpaReleases = "https://github.com/k2-fsa/sherpa-onnx/releases/download"
val voiceDownloads = layout.projectDirectory.dir(".voice-cache/downloads")

val downloadSherpaAndroid by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/v$sherpaVersion/sherpa-onnx-static-link-onnxruntime-$sherpaVersion.aar"
    sha256 = "b22c3fc1b6a45666d28892bb2f7694beeb77a8362d7ebd77c1a5431ec9435471"
    destination = voiceDownloads.file("sherpa-onnx-static-link-onnxruntime-$sherpaVersion.aar")
}

val downloadSherpaJvm by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/v$sherpaVersion/sherpa-onnx-jvm-$sherpaVersion.jar"
    sha256 = "77b7b047fade4eadada96b568eb92615049aaf1dc317c7244e46c1ea38b9a63b"
    destination = voiceDownloads.file("sherpa-onnx-jvm-$sherpaVersion.jar")
}

val downloadSherpaWindows by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/v$sherpaVersion/sherpa-onnx-native-lib-win-x64-$sherpaVersion.jar"
    sha256 = "33fbdbd5410e9ba9bdda94aa164ec8f7825bb49246420d8ce9bdd88219d97039"
    destination = voiceDownloads.file("sherpa-onnx-native-lib-win-x64-$sherpaVersion.jar")
}

val downloadVoiceModel by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/tts-models/vits-piper-es_MX-claude-high-int8.tar.bz2"
    sha256 = "0f9fc9c07d2e17bdc0f5f33a657addae92085da85704cb86a861e59d32f3bbfa"
    destination = voiceDownloads.file("vits-piper-es_MX-claude-high-int8.tar.bz2")
}

/**
 * Extrae la voz a .voice-cache/app-resources/common/voice/es_MX-claude/.
 * Android la usa como "assets" y Windows como recursos de la app.
 * De los diccionarios de pronunciación solo se deja el español, para ahorrar espacio.
 */
val extractVoiceModel by tasks.registering(Sync::class) {
    dependsOn(downloadVoiceModel)
    from(tarTree(resources.bzip2(downloadVoiceModel.flatMap { it.destination }))) {
        include("*/es_MX-claude-high.onnx", "*/tokens.txt", "*/MODEL_CARD", "*/espeak-ng-data/**")
        exclude { it.name.endsWith("_dict") && it.name != "es_dict" }
        eachFile {
            val inner = relativePath.segments.drop(1).toMutableList()
            if (inner.lastOrNull() == "es_MX-claude-high.onnx") inner[inner.lastIndex] = "model.onnx"
            relativePath = RelativePath(true, *inner.toTypedArray())
        }
    }
    includeEmptyDirs = false
    into(layout.projectDirectory.dir(".voice-cache/app-resources/common/voice/es_MX-claude"))
}

// Detector de voz Silero VAD (MIT, 0,6 MB): sabe cuándo la persona empieza y termina de hablar.
val downloadSileroVad by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/asr-models/silero_vad.onnx"
    sha256 = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"
    destination = voiceDownloads.file("silero_vad.onnx")
}

val prepareVad by tasks.registering(Sync::class) {
    from(downloadSileroVad.flatMap { it.destination })
    into(layout.projectDirectory.dir(".voice-cache/app-resources/common/listen"))
}

tasks.register("prepareVoice") {
    group = "mnexo"
    description = "Descarga y prepara la voz propia de MNEXO (motor sherpa-onnx, voz es_MX y detector de voz)."
    dependsOn(downloadSherpaAndroid, downloadSherpaJvm, downloadSherpaWindows, extractVoiceModel, prepareVad)
}

// El "oído" (reconocimiento de voz NVIDIA FastConformer es, CC-BY-4.0) NO va dentro de la app: la app lo
// descarga una sola vez. Aquí solo se descarga para las pruebas automáticas en la PC.
val asrModelRepo = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-fast-conformer-ctc-es-1424-int8/resolve/05a9908f7571fd39c774445806dfb8189bcdb43d"
val asrTestDir = layout.projectDirectory.dir(".voice-cache/asr-es-test")

val downloadAsrModelForTests by tasks.registering(DownloadVerified::class) {
    url = "$asrModelRepo/model.int8.onnx"
    sha256 = "9539b206ba7cb46231e24eb1f1d7269370bfd45209c549d70e2bfd0e9f3b021a"
    destination = asrTestDir.file("model.int8.onnx")
}

val downloadAsrTokensForTests by tasks.registering(DownloadVerified::class) {
    url = "$asrModelRepo/tokens.txt"
    sha256 = "6191b4853e3654f053c42f6fd184ca53b402987aefdd6ff6baa68034d803ee85"
    destination = asrTestDir.file("tokens.txt")
}

val downloadSpeakerModelForTests by tasks.registering(DownloadVerified::class) {
    url = "$sherpaReleases/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx"
    sha256 = "aa3cfc16963a10586a9393f5035d6d6b57e98d358b347f80c2a30bf4f00ceba2"
    destination = asrTestDir.file("speaker.onnx")
}

tasks.register("prepareAsrForTests") {
    group = "mnexo"
    description = "Descarga los modelos del oído (voz a texto y quién habla) solo para las pruebas en la PC."
    dependsOn(downloadAsrModelForTests, downloadAsrTokensForTests, downloadSpeakerModelForTests)
}

// ---------------------------------------------------------------------------------------------
// Todo incluido en el instalador (APK y MSI): la persona no tiene que descargar nada al abrir la app.
// - Oído (160 MB): reconocimiento de voz + quién habla, en common/listen/asr-es/.
// - Voz natural Kokoro-82M v1.0 (Apache-2.0, 354 MB), en common/voice/kokoro/.
// ---------------------------------------------------------------------------------------------
val bundledEar by tasks.registering(Sync::class) {
    dependsOn("prepareAsrForTests")
    from(asrTestDir) { include("model.int8.onnx", "tokens.txt", "speaker.onnx") }
    into(layout.projectDirectory.dir(".voice-cache/app-resources/common/listen/asr-es"))
}

val kokoroRepo = "https://huggingface.co/csukuangfj/kokoro-multi-lang-v1_0/resolve/f7b96bb6bef5c5da4d3aa4f4e0498fbbf62dc78b"
val kokoroDir = layout.projectDirectory.dir(".voice-cache/app-resources/common/voice/kokoro")

val downloadKokoroModel by tasks.registering(DownloadVerified::class) {
    url = "$kokoroRepo/model.onnx"
    sha256 = "b40f62b166ac8164b0627ef48a0b358eda0985e272fb03ef5252e7206305da11"
    destination = kokoroDir.file("model.onnx")
}

val downloadKokoroVoices by tasks.registering(DownloadVerified::class) {
    url = "$kokoroRepo/voices.bin"
    sha256 = "1c5a5b983d3d50d8586d437a51f3faa2da7919ce76a013c081e65671a3447c29"
    destination = kokoroDir.file("voices.bin")
}

val downloadKokoroTokens by tasks.registering(DownloadVerified::class) {
    url = "$kokoroRepo/tokens.txt"
    sha256 = "6ebb6bb288f20f3ae8d004d3c2ca27697da27c037d75e81a60e2a6a663f95425"
    destination = kokoroDir.file("tokens.txt")
}

val bundledNaturalVoice by tasks.registering {
    dependsOn(downloadKokoroModel, downloadKokoroVoices, downloadKokoroTokens)
}

/**
 * Clave de Gemini opcional, leída de local.properties (que NO se sube a Git): "gemini.api.key=...".
 * Si existe, va dentro de la app para que no haya que escribirla. Ojo: quien tenga el APK o el MSI
 * podría sacarla, así que solo para instalaciones propias, nunca para publicar.
 */
val bundledCloudConfig by tasks.registering {
    val localProps = layout.projectDirectory.file("local.properties").asFile
    val target = layout.projectDirectory.file(".voice-cache/app-resources/common/config/cloud.properties").asFile
    inputs.files(localProps).optional()
    outputs.file(target)
    doLast {
        val key = localProps.takeIf { it.isFile }?.readLines()
            ?.firstOrNull { it.trim().startsWith("gemini.api.key=") }
            ?.substringAfter("=")?.trim().orEmpty()
        if (key.isEmpty()) {
            target.delete()
        } else {
            target.parentFile.mkdirs()
            target.writeText("gemini.api.key=$key\n")
        }
    }
}

tasks.register("prepareBundledModels") {
    group = "mnexo"
    description = "Prepara todo lo que va dentro del instalador: oído, voz natural y (opcional) clave de Gemini."
    dependsOn(bundledEar, bundledNaturalVoice, bundledCloudConfig)
}
