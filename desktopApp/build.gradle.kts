import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlinJvm)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
}

// Archivos de la voz propia (descargados y verificados por las tareas del build.gradle.kts raíz).
val voiceCache = rootProject.layout.projectDirectory.dir(".voice-cache")

dependencies {
    implementation(project(":shared"))

    implementation(compose.desktop.currentOs)
    implementation(libs.kotlinx.coroutinesSwing)

    implementation(libs.compose.uiToolingPreview)

    // Motor de voz sin internet sherpa-onnx (Apache-2.0): API Java + librerías nativas de Windows x64
    implementation(files(voiceCache.file("downloads/sherpa-onnx-jvm-1.13.8.jar")))
    runtimeOnly(files(voiceCache.file("downloads/sherpa-onnx-native-lib-win-x64-1.13.8.jar")))

    // Cifrado DPAPI de Windows para la huella de voz (JNA, Apache-2.0)
    implementation(libs.jna.platform)

    testImplementation(libs.kotlin.test)
}

compose.desktop {
    application {
        mainClass = "ec.mnexo.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Msi)
            packageName = "MNEXO"
            packageVersion = "1.0.0"
            // La voz va en common/voice/es_MX-claude/; la app la encuentra con la propiedad
            // "compose.application.resources.dir" (tanto al ejecutar desde Gradle como instalada).
            appResourcesRootDir.set(voiceCache.dir("app-resources"))
        }
    }
}

tasks.named("compileKotlin") {
    dependsOn(":downloadSherpaJvm", ":downloadSherpaWindows")
}
tasks.matching { it.name == "prepareAppResources" }.configureEach {
    // Todo va dentro del instalador: voz básica, voz natural, oído y (opcional) clave de Gemini.
    dependsOn(":extractVoiceModel", ":prepareVad", ":prepareBundledModels")
}
tasks.withType<Test>().configureEach {
    dependsOn(":extractVoiceModel", ":prepareVad", ":prepareAsrForTests")
    // Las pruebas reales de voz y oído necesitan saber dónde están los modelos.
    systemProperty("mnexo.voice.dir", voiceCache.dir("app-resources/common/voice/es_MX-claude").asFile.absolutePath)
    systemProperty("mnexo.vad.file", voiceCache.file("app-resources/common/listen/silero_vad.onnx").asFile.absolutePath)
    systemProperty("mnexo.asr.dir", voiceCache.dir("asr-es-test").asFile.absolutePath)
}
