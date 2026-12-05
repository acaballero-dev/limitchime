# Paquetes offline de LimitChime v1

El APK no incluye tramos de prueba ni un mapa preinstalado. Sin paquete, fuera de
cobertura o cuando la coincidencia es dudosa, muestra «Límite sin confirmar».
La velocidad GPS puede seguir mostrándose.

1. Descarga un extracto OSM público de la región, p. ej., de [Geofabrik](https://download.geofabrik.de/).
2. Para un extracto PBF, instala la dependencia opcional en un entorno virtual:
   `python3 -m pip install osmium`. OSM XML no requiere dependencias.
3. Ejecuta `python3 tools/build_offline.py region.osm.pbf region.sqlite`.
4. Importa `region.sqlite` desde el selector de archivos de LimitChime. El archivo debe pesar menos
   de 512 MiB; recorta el extracto si es necesario. Verifica tamaño libre antes de copiarlo.
   No uses bases SQLite de procedencia desconocida.

La versión 1 solo admite límites estáticos, expresados explícitamente en km/h,
entre 1 y 160. Los límites condicionales, por carriles, variables, de velocidad
implícita o expresados en mph quedan sin confirmar. Se conservan tramos de
carreteras sin límite utilizable para no atribuirles el de una vía vecina. En
Android se requieren dos muestras de GPS distintas y coherentes antes de mostrar
un límite. La detección sigue siendo aproximada: respeta la señalización física.

Si distribuyes el paquete generado, atribuye «© OpenStreetMap contributors»,
incluye la fecha y el enlace del extracto, y distribuye el paquete conforme a
[ODbL](https://www.openstreetmap.org/copyright). No incluyas rutas personales,
coordenadas de prueba reales ni bases generadas en un repositorio público.
