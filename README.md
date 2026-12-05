# LimitChime

LimitChime es un velocímetro y avisador de límites de velocidad independiente para Android. Funciona sin navegación, cuenta, publicidad, telemetría ni suscripción. Está escrito en Kotlin y Jetpack Compose; la interfaz **Grafito** mantiene el contador segmentado, con Barlow Semi Condensed para los textos.

## Primera versión · 0.1.0

- **Velocímetro por GPS** a pantalla completa. Pulsa **Iniciar** y concede ubicación precisa. **Finalizar** cancela la ubicación, el flotante y el sonido. Durante el trayecto Android mantiene un servicio visible en la notificación; si quieres la acción «Finalizar» también en la notificación, activa ese permiso en Ajustes.
- **Flotante** opcional, con velocidad y señal circular para el límite. Actívalo durante un trayecto y concede el permiso de mostrar sobre otras apps. En **Ajustes → Colocar**, con el vehículo parado, arrastra para mover, usa la esquina inferior derecha para redimensionar y pulsa la marca superior para salir de edición. En modo normal no captura toques. Puede superponerse por el mecanismo estándar de Android, sin leer ni depender de Waze o Google Maps; queda pendiente la prueba en dispositivos reales, incluido HyperOS.
- **Límites offline**: instala un paquete en **Ajustes → Importar mapa**. No lleva uno preinstalado. El GPS sigue funcionando sin paquete; el límite aparece sin confirmar y no hay aviso. Si hay dudas entre vías, falta cobertura, la señal no es fiable o el límite no se puede interpretar, tampoco se inventa uno.
- **Avisos audibles durante el trayecto**, con tono de serie o un archivo elegido en Ajustes. Se necesita un límite confirmado y dos lecturas que lo superen en al menos 4 km/h para emitir un aviso; hay un intervalo mínimo de 30 segundos y no se repite por mantenerse por encima. No es un margen legal: atiende siempre a la señalización.
- **Vista previa sin GPS** en Ajustes, para ver la interfaz sin iniciar un trayecto. Usa datos ficticios y no suena.

El mapa es una ayuda. No sustituye a la señalización. Configura posición, audio y mapas con el vehículo parado.

## Crear un mapa y compilar

El [generador Python](tools/README.md) convierte un extracto OSM XML o PBF en un paquete SQLite. La app no descarga ni publica tus rutas. No se distribuyen ubicaciones personales, trazas reales, ni bases de datos geográficas en este proyecto.

Desde un entorno con JDK 17 y SDK Android 36:

```sh
./gradlew :app:assembleDebug
python3 -m unittest discover -s test_geo -v
```

Android 8.0 o posterior. El APK de depuración sale en `app/build/outputs/apk/debug/app-debug.apk`. No es una publicación de Google Play ni una compilación con clave de producción. GitHub Actions compila ese APK y ejecuta las pruebas offline. El flujo de mapas va aparte: se puede ejecutar a mano y, si el repositorio configura la variable `OSM_EXTRACT`, se genera un paquete semanal. La app no descarga paquetes automáticamente.

## Licencias

Código MIT. Datos de mapas: © OpenStreetMap contributors, [ODbL](https://www.openstreetmap.org/copyright). Barlow Semi Condensed: [SIL Open Font License](docs/OFL-Barlow.txt). [Diseño técnico y comprobaciones pendientes](docs/arquitectura.md).
