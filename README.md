# MNEXO

Asistente de voz en español pensado para personas mayores o con poca experiencia con la tecnología.
Funciona en **Android** y **Windows** con el mismo código (Kotlin Multiplatform + Compose).

## Qué hace hoy

- **Escucha y habla en español sin internet** (sherpa-onnx): oído propio, voz básica `es_MX` y voz natural Kokoro.
- **«Oye MNEXO»**: modo manos libres con palabra de activación.
- **Obedece solo a su dueño**: huella de voz cifrada (DPAPI en Windows, Keystore en Android).
- **Entiende en tres niveles**:
  1. Reglas locales: instantáneas, funcionan en cualquier equipo.
  2. IA local con [Ollama](https://ollama.com) (solo Windows), si el equipo tiene capacidad.
  3. Gemini en la nube (opcional), si hay internet y una clave.
- **Preguntas reales**: resultados de fútbol y cultura general (con internet; se puede apagar).
- **Accesibilidad**: letra grande, alto contraste y velocidad de voz ajustable, por voz o desde Ajustes.
- **Confirmación de acciones delicadas**: antes de borrar datos, llamar, enviar mensajes o pedir algo,
  MNEXO pregunta y solo actúa con un «sí» claro. La pregunta caduca al minuto.
- **Historial** de conversación guardado en el equipo (Room).

## Estructura

| Carpeta | Contenido |
| --- | --- |
| `shared/src/commonMain` | Todo lo común: interfaz, conversación, comprensión, ajustes, historial. |
| `shared/src/androidMain`, `shared/src/jvmMain` | Partes propias de cada plataforma (Keystore, Ollama…). |
| `androidApp` | App de Android. |
| `desktopApp` | App de Windows (instalador `.msi`). |

## Requisitos

- JDK 17 o más nuevo (Gradle descarga el JDK 21 que usa para compilar).
- Para Android: Android SDK (`ANDROID_HOME` o `sdk.dir` en `local.properties`).
- Internet la primera vez: Gradle descarga los modelos de voz y comprueba la huella SHA-256 de cada uno.

## Ejecutar

```powershell
# Windows
.\gradlew.bat :desktopApp:run

# Android (APK de depuración)
.\gradlew.bat :androidApp:assembleDebug

# Instalador de Windows
.\gradlew.bat :desktopApp:packageMsi
```

## Pruebas

```powershell
# Lógica compartida (conversación, comprensión, ajustes…)
.\gradlew.bat :shared:jvmTest

# Pruebas reales en Windows (voz, oído, DPAPI). Descargan modelos la primera vez.
.\gradlew.bat :desktopApp:test
```

> **Si Gradle falla con «Unable to establish loopback connection»:** Java no puede crear su conexión interna
> en la carpeta temporal (pasa en algunas versiones de Windows con rutas largas o con espacios). Usa una carpeta
> corta antes de llamar a Gradle:
>
> ```powershell
> New-Item -ItemType Directory -Force C:\Users\Public\mnexo-tmp | Out-Null
> $env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=C:\Users\Public\mnexo-tmp -Djava.io.tmpdir=C:\Users\Public\mnexo-tmp"
> ```

## Configuración opcional

### IA local (Ollama, solo Windows)

Instala Ollama y descarga un modelo. MNEXO mide el equipo y elige el que puede mover:

```powershell
ollama pull qwen2.5:1.5b   # equipos modestos
ollama pull qwen2.5:7b     # equipos con más memoria
```

La IA local solo elige una intención de una lista cerrada: nunca ejecuta nada por su cuenta.

### Gemini (nube)

- **En la app:** Ajustes → escribe la clave. Se guarda cifrada (DPAPI en Windows, Keystore en Android),
  aparte de los demás ajustes.
- **Al compilar:** pon `gemini.api.key=...` en `local.properties` (no se sube a Git) y la clave irá dentro
  del instalador. **Ojo:** esa copia va sin cifrar dentro del paquete. Úsala solo para tus propias pruebas y
  nunca para un instalador que vayas a compartir.

## Privacidad

- La voz se procesa en el equipo. A internet solo salen las preguntas reales y, si está activado, el texto
  que se envía a Gemini.
- «Borrar mis datos» (Ajustes) elimina los ajustes, el historial, la huella de voz y la clave de Gemini.
