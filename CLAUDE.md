Esto es UltiMusic, el reproductor de música definitivo que es libre de las restricciones de MediaStore.

BAJO NINGÚN CONCEPTO HAGAS COMMIT NI PUSH

Respóndeme siempre en español

Lo que el usuario edite dentro de la aplicación (si hizo algo) manda sobre lo que traiga el archivo de audio, y el escaneo no lo pisa. No usamos MediaStore para nada.

Los campos og\* del modelo de canciones son para remixes, donde estos campos guardan información de la canción original. Pero al ser campos secundarios, no creamos perfil de artista ni de álbum ni nada de eso.


Cuando termines de escribir código, compila y pasa los tests (JAVA_HOME es el jbr de Android Studio). No lo pruebes en el móvil: de eso me encargo yo, para ahorrar tiempo y tokens.


Tests (`app/src/test`, corren en el PC con Robolectric):

* Toda función nueva o cambiada que tenga datos o lógica (base de datos, escaneo, listas, copias, cola, letras, búsqueda, orden, Recount, lectura de respuestas de APIs) lleva sus tests en la misma tarea: el caso normal, los límites y los errores. Las pantallas, animaciones y colores no llevan tests; si una pantalla tiene lógica, sácala a una función o clase aparte y prueba esa.
* Al arreglar un fallo, escribe primero un test que lo reproduzca y comprueba que falla antes del arreglo.
* Los tests describen lo que la app DEBE hacer según lo pedido, no lo que hace el código. Si un test existente falla, no lo cambies para que pase: averigua si el fallo está en el código. Solo se cambia si el comportamiento esperado ha cambiado a propósito, y me lo dices.
* Usa la base de datos de verdad (`testing/TestLibrary.kt`) y archivos temporales. Simula solo lo externo: ningún test llama a internet; las respuestas de las APIs se guardan como ejemplos, sin claves ni datos personales.
* Una versión nueva de la BD ya la cubre `MigrationTest`, pero si la migración transforma datos, añade un test que compruebe el resultado.
* Al terminar, ejecuta los tests de lo que hayas tocado: `./gradlew.bat testDebugUnitTest --tests '*NombreTest'`. Si has tocado la base de datos o algo que usen muchas partes, ejecútalos todos (sin `--tests`). Dime cuántos pasan y si alguno falla.
* NUNCA ejecutes `connectedAndroidTest` con mi móvil conectado: al terminar desinstala la app y borra mi biblioteca. Solo en el emulador.


El tamaño máximo de los archivos es de 300 líneas excluyendo comentarios y líneas vacías, salvo excepciones. Partir algo en trozos que dependen unos de otros es peor que pasarse del límite. Si una clase se va a exceder y ves bien dividirla, en lugar de la clase antigua habrá una carpeta con su mismo nombre (`LibraryDao` → `data/db/librarydao/`) donde meteremos la clase reducida y las piezas que se sacaron. Lo del nombre es así a no ser que la carpeta nueva contenga otras cosas también.

`MainActivity` y `PlaybackService` no se mueven de paquete: Android los identifica por él, y al actualizar podría desaparecer el icono de la pantalla de inicio.
* Los archivos de `PENDING` en `FileSizeTest` están por dividir y no pueden crecer: lo nuevo va en un archivo aparte. Al dividir no se cambia el comportamiento ni se mezclan funciones nuevas. Una excepción nueva en `EXCEPTIONS` necesita un motivo, y me lo dices.

Todos los elementos que sean de color amarillo o amarillo oscuro deben usar el color dinámico.

Al hacer ediciones dentro de la aplicación, lo nuevo debe aparecer instantáneamente a lo largo de toda la aplicación, no se puede ver lo antiguo.

Al tocar la base de datos, crea una migración con la skill room-migration. Es de vital importancia no perder datos del usuario.

El menú de tres puntos de la selección múltiple de canciones debe ser idéntico al de una canción individual (menu\_song\_item.xml), pero aplicándose a todas las seleccionadas. Cualquier opción nueva del menú individual debe añadirse también a los menús de selección (menu\_song\_selection.xml y menu\_queue\_selection.xml) y viceversa. Únicas excepciones: "Ir al álbum/artista", que no tiene sentido con varias canciones.

Usa Edit para que así yo pueda ver los diffs en la terminal, salvo en cambios mecánicos de muchos archivos a la vez.

Si cambias strings, usa la skill translate-strings. Si alguna vez usamos la API de pago, dime cuánto se gastó.

Si estamos probando la API de Google Translate, no llames al endpoint porque me pueden bloquear por tráfico automatizado. En vez de eso, dime cómo probarlo yo.

Reducir el código duplicado es clave. Antes de escribir una función auxiliar, busca en todo el proyecto si ya hay algo que haga lo mismo, primero en helpers/. Busca por lo que hace, no solo por el nombre (para dp y px, por ejemplo, density).
- Si ya existe en helpers/, úsala. Si está en otro archivo, muévela a helpers/ y llámala desde los dos sitios.
- Si no existe y es genérica (no depende de la pantalla o clase que la llama), va a helpers/ desde el principio, aunque de momento solo la use un archivo.
- Si depende de las vistas, el estado o las reglas de un archivo, se queda en él.
- Si es algo que solo comparten dos o tres pantallas casi iguales, va en una superclase dentro de ui/.

services/ contiene lo que habla con el exterior (APIs, almacenamiento, sistema), con una subcarpeta por servicio. Solo sabe pedir y devolver datos; qué hacer con ellos se decide fuera. Lo que comparten varias APIs va en helpers/network/. No confundir con los Service de Android (`PlaybackService`).