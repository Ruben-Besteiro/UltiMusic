---
name: room-migration
description: Lista de pasos para cambiar la base de datos Room de UltiMusic sin perder la fonoteca del usuario. Úsala SIEMPRE que se toque el esquema (entidades de data/db/entities, columnas, tipos, claves, índices, tablas o relaciones nuevas o borradas, la lista entities de UltiMusicDatabase) o que haya que transformar datos ya guardados de los usuarios existentes (renombrar etiquetas, cambiar el significado de un campo, backfills). No hace falta para cambiar solo consultas de LibraryDao.
---

# Migraciones de la BD de UltiMusic

Archivos:
- `app/src/main/java/com/untar/ultimusic/data/db/UltiMusicDatabase.kt`: `version`, un comentario `// vN:` por versión, `addMigrations(...)` y `onCreate`.
- `.../data/db/Migrations.kt`: todas las migraciones.
- `app/schemas/com.untar.ultimusic.data.db.UltiMusicDatabase/<N>.json`: esquema exportado de cada versión (desde la v35). Va en git y **nunca se borra**.

**Regla de oro:** ninguna fila del usuario se pierde. Si un dato no encaja en el esquema nuevo, se convierte, no se borra. `fallbackToDestructiveMigrationFrom` solo cubre saltos antiguos (v1-v13; `MIGRATION_12_13` no se registra porque Room prohíbe que una versión del fallback sea inicio o fin de una migración registrada). Un salto nuevo sin migración registrada hace que la app pete al abrir la BD. Eso es a propósito: **no vuelvas a poner `fallbackToDestructiveMigration` genérico** ni añadas versiones nuevas a esa lista.

## Procedimiento

### 1. Saber qué cambia
- **Cambio de esquema.** Haz el cambio en las entidades, sube la versión (paso 2) y compila. Room genera `<N+1>.json`. Compara las `entities` de `<N>.json` con las de `<N+1>.json` (con un script de Python, no a ojo): tablas nuevas o borradas, columnas (`fields`: tipo, `notNull`, `defaultValue`), `primaryKey`, `indices` y `foreignKeys`. Esa lista es lo que la migración tiene que reproducir.
- **Solo datos, sin esquema** (como v33 o v35). También hay que subir la versión, porque es la única forma de que el cambio se ejecute una vez en las BD existentes. El JSON nuevo sale idéntico salvo `version`.

### 2. Subir la versión
`version = N` → `N+1` en `@Database`. Añade encima el comentario `// vN+1: ...` explicando qué cambia y el nombre de la migración, igual que los anteriores.

### 3. Escribir la migración en `Migrations.kt`
- Usa `val MIGRATION_N_N1 = object : Migration(N, N+1)` si no lee recursos. Si necesita strings o colores (sembrar o renombrar etiquetas), usa `fun migrationNToN1(context: Context): Migration`.
- Pon un KDoc arriba explicando el porqué, como las demás.
- El SQL sale del `createSql` del JSON nuevo, sustituyendo `${TABLE_NAME}` por el nombre real. No escribas a mano un `CREATE TABLE` que Room vaya a validar: cualquier diferencia de tipo, nulabilidad, `DEFAULT` u orden de la PK hace que pete con *"Migration didn't properly handle"*.

Según el caso:
- **Columna nueva:** `ALTER TABLE t ADD COLUMN c <tipo> [NOT NULL DEFAULT x]`. El `DEFAULT` tiene que coincidir con `defaultValue` del JSON. Si la entidad no declara `@ColumnInfo(defaultValue=...)` y la columna es `NOT NULL`, añádele el `defaultValue` a la entidad. Si no, SQLite no deja hacer el `ALTER`.
- **Quitar una columna, o cambiar su tipo, su nulabilidad o la PK:** recrea la tabla. Son 5 pasos: `CREATE TABLE t_new` con el `createSql` nuevo, `INSERT INTO t_new (cols) SELECT cols FROM t` (convirtiendo lo que haga falta), `DROP TABLE t`, `ALTER TABLE t_new RENAME TO t`, y vuelve a crear **todos** los índices con su `createSql`.
- **Tabla nueva:** el `createSql`, sus índices y, si procede, un backfill a partir de los datos existentes (por ejemplo, la tabla de relación N:M de la v27 a partir de la columna antigua).
- **Índice nuevo o cambiado:** `CREATE INDEX` o `DROP INDEX` con el nombre exacto del JSON.
- **Solo datos:** `UPDATE`/`INSERT OR IGNORE` idempotentes. Si siembras filas que ya pueden existir, como las etiquetas predefinidas, no te fíes de `INSERT OR IGNORE` para cambiar valores: haz el `UPDATE` explícito (ver `migration25To26`).

### 4. Registrarla
Añádela al final de `addMigrations(...)` en `UltiMusicDatabase.get()`: `MIGRATION_N_N1` o `migrationNToN1(context.applicationContext)`. Después comprueba que la cadena va de la 12 a la N+1 sin huecos (la 13→14 es el único que falta, y es a propósito). Si falta un eslabón, todos los usuarios que vengan de antes petan.

### 5. Instalaciones nuevas
Una instalación nueva **no pasa por las migraciones**: Room crea el esquema directamente y llama a `onCreate`. Si la migración siembra o rellena datos (etiquetas, carpetas por defecto...), comprueba que `onCreate` hace lo mismo, por ejemplo con `seedDefaultTags`/`seedDefaultLibraryRoots`. Si no, los usuarios nuevos se quedan sin ellos (ya pasó con las etiquetas predefinidas).

### 6. Copias de seguridad
`data/backup/BackupArchive.kt` importa BDs de cualquier versión anterior y Room las migra en el siguiente arranque. Por eso la migración no puede dar por hecho nada que solo sea cierto en la BD de quien la escribe: tablas vacías, columnas rellenas, rutas concretas. Escríbela para cualquier BD válida de la versión N.

### 7. Compilar
`JAVA_HOME="/c/Program Files/Android/Android Studio/jbr" ./gradlew.bat assembleDebug` (sin `MSYS_NO_PATHCONV` en el mismo comando). Comprueba que se ha generado `app/schemas/.../<N+1>.json`.

### 8. Cómo probarla
Dile al usuario que la pruebe instalando el APK nuevo **encima** del anterior (no desinstales: eso borra la BD y no ejecuta la migración) y comprobando que sus ediciones, etiquetas y listas siguen ahí. Solo hazlo tú si te lo pide.

### 9. Memoria
Guarda una memoria corta con la versión, qué cambia y el estado ("compila, sin probar"), como las de v27 o v32, y su línea en `MEMORY.md`.
