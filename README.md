# LimitChime

LimitChime es un velocímetro y avisador de límites de velocidad independiente para Android. Funciona sin navegación, cuenta, publicidad, telemetría ni suscripción. Está escrito en Kotlin y Jetpack Compose; la interfaz **Grafito** mantiene el contador segmentado, con Barlow Semi Condensed para los textos.

## LimitChime 0.4.2

- **Velocímetro por GPS** a pantalla completa. Pulsa **Iniciar** y concede ubicación precisa. **Finalizar** cancela la ubicación, el flotante y el sonido. Durante el trayecto Android mantiene un servicio visible en la notificación.
- **Flotante** opcional, con velocidad y señal circular para el límite. En **Ajustes → Colocar**, con el vehículo parado, arrastra para mover, usa la esquina inferior derecha para redimensionar y pulsa la marca superior para salir de edición. Conserva tamaño y posición. El [editor de flotante](docs/0.4.0.md) permite personalizar el diseño, los colores y las dimensiones por separado. Usa la superposición estándar de Android, sin leer ni depender de Waze o Google Maps.
- **Límites offline.** Instala un paquete en **Ajustes → Importar mapa**. El APK genérico no incluye mapas. Si el GPS no distingue la vía, falta cobertura o no hay un límite fiable, no se inventa uno.
- **Avisos audibles durante el trayecto** con margen configurable, sonido de serie o personalizado y pruebas en parado. Se puede elegir aviso único, número e intervalo de repeticiones, o bucle. [Intervalos en décimas de segundo](docs/0.3.2.md). El **tope personal** opcional suena distinto y solo se usa cuando se desconoce el límite vial. No es un valor oficial ni aparece como señal de la vía.
- **Respaldo TomTom experimental.** Es opcional, viene desactivado y usa una clave de desarrollador propia. Solo con permiso expreso se consulta la velocidad por vía en línea si no está disponible en OpenStreetMap. [Detalles y privacidad](docs/0.3.0.md) · [Refresco adaptativo](docs/0.4.1.md).
- **Logs locales opcionales.** Guarda velocidad, límites, precisión GPS, consultas y avisos en el dispositivo. No registra coordenadas ni la clave. Se pueden exportar desde Ajustes.
- **Pantalla completa.** Oculta las barras del sistema y deja elegir orientación vertical u horizontal.
- **Simulación sin GPS** en Ajustes, para ver cómo cambia el velocímetro y probar los avisos sin salir a conducir.

El mapa es una ayuda. No sustituye a la señalización. Configura posición, audio y mapas con el vehículo parado.

## Crear un mapa y compilar

El [generador Python](tools/README.md) convierte un extracto OSM XML o PBF en un paquete SQLite. La app no almacena ni publica tus rutas. Con TomTom activado envía las muestras de posición oportunas a ese proveedor. No se distribuyen ubicaciones personales, trazas reales, ni bases de datos geográficas en este proyecto.

Para un APK local con un paquete privado, coloca `limitchime-offline.sqlite` en `private-assets/` y compila con `-PlimitChimePrivateAssets=private-assets`. La carpeta y las bases SQLite están ignoradas por Git; no las añadas a los commits.

Desde un entorno con JDK 17 y SDK Android 36:

```sh
./gradlew :app:assembleDebug
python3 -m unittest discover -s test_geo -v
```

Android 8.0 o posterior. El APK de depuración sale en `app/build/outputs/apk/debug/app-debug.apk`. No es una publicación de Google Play ni una compilación con clave de producción. GitHub Actions compila ese APK y ejecuta las pruebas offline. El flujo de mapas va aparte: se puede ejecutar a mano y, si el repositorio configura la variable `OSM_EXTRACT`, se genera un paquete semanal. La app no descarga paquetes automáticamente.

## Licencias

Código MIT. Datos de mapas: © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright). Barlow Semi Condensed: [SIL Open Font License](docs/OFL-Barlow.txt). [Diseño técnico y comprobaciones pendientes](docs/arquitectura.md).
