Esto es UltiMusic, el reproductor de música definitivo que es libre de las restricciones de MediaStore.

BAJO NINGÚN CONCEPTO HAGAS COMMIT NI PUSH

Respóndeme siempre en español

La aplicación tendrá un editor de metadatos para canciones, álbumes y artistas que usará los scripts de modelos. Lo que el usuario ponga dentro de la aplicación sobrescribe lo que había en MediaStore de antemano, y ese será el único caso donde utilicemos MediaStore.

Los campos og\* del modelo de canciones son para remixes, donde estos campos guardan información de la canción original. Pero al ser campos secundarios, no creamos perfil de artista ni de álbum ni nada de eso.


Cuando termines de escribir código, quiero que compiles la aplicación por si hay algún error de compilación, pero yo me encargo de verificar que todo funciona. Esto es para ahorrar tiempo y tokens.

Tests (`app/src/test`, corren en el PC con Robolectric):

* Toda función nueva o cambiada que tenga datos o lógica (base de datos, escaneo, listas, copias, cola, letras, búsqueda, orden, Recount, lectura de respuestas de APIs) lleva sus tests en la misma tarea: el caso normal, los límites y los errores. Las pantallas, animaciones y colores no llevan tests; si una pantalla tiene lógica, sácala a una función o clase aparte y prueba esa.
* Al arreglar un fallo, escribe primero un test que lo reproduzca y comprueba que falla antes del arreglo.
* Los tests describen lo que la app DEBE hacer según lo pedido, no lo que hace el código. Si un test existente falla, no lo cambies para que pase: averigua si el fallo está en el código. Solo se cambia si el comportamiento esperado ha cambiado a propósito, y me lo dices.
* Usa la base de datos de verdad (`testing/TestLibrary.kt`) y archivos temporales. Simula solo lo externo: ningún test llama a internet; las respuestas de las APIs se guardan como ejemplos, sin claves ni datos personales.
* Una versión nueva de la BD ya la cubre `MigrationTest`, pero si la migración transforma datos, añade un test que compruebe el resultado.
* Al terminar, además de compilar, ejecuta los tests de lo que hayas tocado: `./gradlew.bat testDebugUnitTest --tests '*NombreTest'`. Si has tocado la base de datos o algo que usen muchas partes, ejecútalos todos (sin `--tests`). Dime cuántos pasan y si alguno falla.
* NUNCA ejecutes `connectedAndroidTest` con mi móvil conectado: al terminar desinstala la app y borra mi biblioteca. Solo en el emulador.

Tamaño de los archivos:

* Máximo 300 líneas de código por archivo `.kt`, sin contar comentarios ni líneas en blanco. Lo comprueba `FileSizeTest`. No borres comentarios útiles ni juntes líneas para que quepa.
* El límite es un aviso, no el objetivo: cada archivo hace una sola cosa, guarda su propio estado en privado y no toca el de los demás; si algo afecta a varias piezas, avisa y decide la clase que las coordina. Partir algo en trozos que dependen unos de otros es peor que pasarse del límite.
* Una clase que se queda grande pasa a ser una carpeta con su nombre en minúscula y sin sufijo (`LibraryDao` → `data/db/library/`): dentro, la clase principal con su nombre de siempre y sus piezas. `MainActivity` y `PlaybackService` no se mueven de paquete: Android los identifica por él, y al actualizar podría desaparecer el icono de la pantalla de inicio.
* Los archivos de `PENDING` en `FileSizeTest` están por dividir y no pueden crecer: lo nuevo va en un archivo aparte. Al dividir no se cambia el comportamiento ni se mezclan funciones nuevas. Una excepción nueva en `EXCEPTIONS` necesita un motivo, y me lo dices.

Todos los elementos que sean de color amarillo o amarillo oscuro deben usar el color dinámico.

Al hacer ediciones dentro de la aplicación, lo nuevo debe aparecer instantáneamente a lo largo de toda la aplicación, no se puede ver lo antiguo.

Al tocar la base de datos, se debe crear una migración de BD.

El menú de tres puntos de la selección múltiple de canciones debe ser idéntico al de una canción individual (menu\_song\_item.xml), pero aplicándose a todas las seleccionadas. Cualquier opción nueva del menú individual debe añadirse también a los menús de selección (menu\_song\_selection.xml y menu\_queue\_selection.xml) y viceversa. Únicas excepciones: "Ir al álbum/artista", que no tiene sentido con varias canciones.

Para hacer ediciones utiliza Edit a no ser que tenga alguna desventaja importante (explícala), para que así salgan los diffs en la terminal.

Si hay que cambiar los strings, los cambios deben aplicarse a todos los idiomas: usa la skill translate-strings, que traduce en la sesión sin llamar a la API. Solo si llegamos a usar la API de traducciones de Claude, dime cuánto dinero se gastó. Usa tail para verlo.

Si estamos probando la API de Google Translate, no llames al endpoint porque me pueden bloquear por tráfico automatizado. En vez de eso, dime cómo probarlo yo.