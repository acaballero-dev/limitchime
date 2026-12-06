# LimitChime: contexto de trabajo

## Aplicación

- Android nativo en Kotlin y Jetpack Compose. El servicio `DriveService` mantiene el GPS y el audio; `OfflineLimits` hace la coincidencia local; `TomTomProvider` es un respaldo opcional y requiere consentimiento y una clave del usuario.
- Conserva el comportamiento prudente: si una vía o un límite no se pueden confirmar, no inventes un valor.
- No registres coordenadas GPS, claves, rutas, nombres de usuario ni identificadores de vía. Los logs de diagnóstico optativos guardan estados, velocidades, límites, precisión GPS y eventos de audio en almacenamiento privado; el usuario los exporta manualmente.

## Compilación y entrega

- Usa JDK 17 y Android SDK 36. Compila el APK de prueba con `gradlew.bat :app:assembleDebug`.
- El APK queda en `app/build/outputs/apk/debug/app-debug.apk`.
- Para un APK personal con un paquete local, deja `limitchime-offline.sqlite` dentro de `private-assets/` y compila con `-PlimitChimePrivateAssets=private-assets`. `private-assets/`, las fuentes OSM y las bases SQLite están ignoradas por Git.
- El paquete local solo debe ir dentro del APK que se entrega al usuario. Nunca lo añadas, lo describas ni menciones su región de prueba en archivos, ramas, commits, issues, pull requests, releases, artefactos o mensajes de GitHub. Sube únicamente código y documentación genérica.
- Revisa `git status --short --ignored` antes de preparar commits. Añade rutas concretas en vez de usar `git add .`; confirma que el paquete y sus fuentes siguen ignorados.

## Funciones

- TomTom valida una serie de puntos recientes. La continuidad de la lectura usa la identidad de la vía OSM, no el identificador de cada tramo entre nodos.
- Si dos muestras de velocidad ya están sobre el umbral cuando TomTom confirma el mismo límite, se puede emitir el aviso con esa evidencia.
- La pantalla inmersiva permite fijar orientación vertical u horizontal. Los logs se activan en Ajustes y se exportan como archivo de texto.
- El paquete SQLite local se instala desde el recurso integrado en el primer arranque; las importaciones manuales conservan precedencia.
