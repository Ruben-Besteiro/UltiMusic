package com.untar.ultimusic.data.db

import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.sqlite.db.SupportSQLiteDatabase
import com.untar.ultimusic.data.db.librarydao.LibraryDao
import com.untar.ultimusic.data.db.entities.AlbumArtistCrossRef
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.data.db.entities.ArtistEntity
import com.untar.ultimusic.data.db.entities.GreylistFolderEntity
import com.untar.ultimusic.data.db.entities.LibraryRootEntity
import com.untar.ultimusic.data.db.entities.PlayEventEntity
import com.untar.ultimusic.data.db.entities.PlaylistEntity
import com.untar.ultimusic.data.db.entities.PlaylistEntryEntity
import com.untar.ultimusic.data.db.entities.ProducerEntity
import com.untar.ultimusic.data.db.entities.SongAlbumCrossRef
import com.untar.ultimusic.data.db.entities.SongArtistCrossRef
import com.untar.ultimusic.data.db.entities.SongEntity
import com.untar.ultimusic.data.db.entities.SongProducerCrossRef
import com.untar.ultimusic.data.db.entities.SongTagCrossRef
import com.untar.ultimusic.data.db.entities.TagEntity
import java.io.File

/**
 * Base de datos de la biblioteca de UltiMusic. Vive en el almacenamiento interno de la app
 * (`/data/data/<paquete>/databases/ultimusic.db`) y es la ÚNICA fuente de verdad de los modelos.
 */

@Database(
    entities = [
        SongEntity::class,
        ArtistEntity::class,
        AlbumEntity::class,
        ProducerEntity::class,
        SongArtistCrossRef::class,
        SongAlbumCrossRef::class,
        AlbumArtistCrossRef::class,
        SongProducerCrossRef::class,
        GreylistFolderEntity::class,
        LibraryRootEntity::class,
        TagEntity::class,
        SongTagCrossRef::class,
        PlayEventEntity::class,
        PlaylistEntity::class,
        PlaylistEntryEntity::class
    ],
    // v15: añade SongEntity.youtubeChannelId (canal del vídeo de cada canción) y
    // ArtistEntity.youtubeChannelId/youtubeChannelSubscriberCount (popularidad del artista, ver
    // ArtistEntity). A diferencia de casi todos los saltos de versión anteriores, esta SÍ tiene
    // migración escrita a mano (MIGRATION_14_15, ver Migrations.kt): son solo columnas nuevas, y
    // destruir la biblioteca entera por dos ALTER TABLE sería un coste innecesario para el usuario.
    // v16: añade la tabla `library_roots` (carpetas raíz adicionales de la fonoteca, ver
    // LibraryRootEntity), con migración escrita a mano (MIGRATION_15_16) por el mismo motivo. Se
    // siembra con Download/Music de fábrica (ver seedDefaultLibraryRoots en Migrations.kt).
    // v17: renombra ArtistEntity.youtubeChannelViewCount a youtubeChannelSubscriberCount (en
    // realidad guarda suscriptores, no visitas; ver MIGRATION_16_17 en Migrations.kt), con migración
    // escrita a mano por el mismo motivo que las dos anteriores: es una fonoteca ya poblada la que
    // se perdería si se dejara recrear a lo bruto.
    // v18: sistema de Etiquetas (TagEntity/SongTagCrossRef, tablas `tags`/`song_tag`) más
    // SongEntity.dateAdded (fecha de creación del archivo, para la etiqueta predefinida "Descargadas
    // recientemente"), con migración escrita a mano (migration17To18 en Migrations.kt) por el mismo
    // motivo que las anteriores. Se siembra con las 4 etiquetas predefinidas (Favoritos, Descargadas
    // recientemente, En ninguna lista, Sin etiquetas personalizadas), ver seedDefaultTags.
    // v19: sin cambio de esquema — solo siembra la 5ª etiqueta predefinida "Debug" (migration18To19
    // en Migrations.kt, reutiliza seedDefaultTags), pensada para probar el flujo de añadir/quitar
    // etiquetas de una canción antes de que existan etiquetas personalizadas de verdad.
    // v20: sin cambio de esquema — retira esa misma etiqueta "Debug" (MIGRATION_19_20 en
    // Migrations.kt), ya innecesaria ahora que existen etiquetas personalizadas de verdad (ver
    // TagEditorDialogFragment). SystemTagKey.DEBUG desaparece del enum; seedDefaultTags ya no la
    // siembra para instalaciones nuevas.
    // v21: sin cambio de esquema — siembra la 5ª etiqueta predefinida "Vídeo sincronizado"
    // (migration20To21 en Migrations.kt, reutiliza seedDefaultTags para instalación nueva). A
    // diferencia de "Debug", esta usa membresía real de verdad (como Favoritos): LibraryRepository
    // la añade/quita sola de `song_tag` según Song.videoOffsetMs (ver
    // LibraryRepository.syncSyncedVideoTag), y el usuario también puede tocarla a mano desde la
    // ficha de la etiqueta (botón "+"/X de cada fila, ver CollectionDetailDialogFragment). La
    // migración hace además un backfill: las canciones que ya tuvieran un desplazamiento guardado
    // desde antes de esta versión entran en la etiqueta de una vez, sin esperar a que se les vuelva
    // a tocar el desplazamiento.
    // v22: retira SongEntity.ogAlbum ("Álbum original" ya no existe en el editor de metadatos, ni a
    // mano ni por autorrelleno de Genius), con migración escrita a mano (MIGRATION_21_22 en
    // Migrations.kt) por el mismo motivo que las anteriores: recrea la tabla `songs` sin esa columna
    // y copia el resto de datos tal cual, sin tocar ediciones, carátulas ni enlaces de vídeo.
    // v23: añade TagEntity.isAutoAssigned para las etiquetas de IDIOMA (una por idioma detectado en
    // la letra, ver LibraryRepository.syncLanguageTag), con migración escrita a mano (migration22To23
    // en Migrations.kt) por el mismo motivo que las anteriores. A diferencia de las 5 predefinidas, no
    // hay un valor fijo de SystemTagKey por idioma -se crean sobre la marcha, con el nombre del
    // idioma y blancas (ver R.color.um_tag_language)-, así que necesitan su propio candado en vez de
    // colgar de `systemKey`. La migración hace además un backfill: las canciones que ya tuvieran
    // `language` relleno desde antes de esta versión entran en su etiqueta de idioma de una vez, sin
    // esperar a que se les vuelva a tocar la letra.
    // v24: sin cambio de esquema — corrige el `name` ya sembrado de la etiqueta predefinida
    // "Descargada recientemente" (migration23To24 en Migrations.kt), que se había quedado con el
    // texto viejo ("Canciones descargadas recientemente") de cuando se sembró por primera vez: pone
    // al día `tags.name` con el texto actual de R.string.tag_recently_added_name.
    // v25: sin cambio de esquema — vuelve a sembrar `library_roots` con Download/Music (MIGRATION_24_25
    // en Migrations.kt) si la tabla está del todo vacía: una instalación "limpia" puede en realidad
    // restaurar la copia de ~/UltiMusic/databases/ (ver restoreFromBackupIfNeeded más abajo), que se
    // salta tanto el Callback.onCreate como MIGRATION_15_16, así que si esa copia tenía la tabla vacía
    // -por ejemplo, justo después de quitar las dos carpetas a mano y que la app exportara esa foto al
    // pasar a segundo plano- Download/Music no volvían a aparecer solos.
    // v26: sin cambio de esquema — recolorea 4 de las etiquetas predefinidas ("En ninguna lista" y
    // "Sin etiquetas personalizadas" a un gris casi negro compartido, "Descargada recientemente" y
    // "Vídeo sincronizado" a blanco) y siembra la 6ª, "Remix / Cover" (migration25To26 en
    // Migrations.kt, reutiliza seedDefaultTags para instalación nueva). Igual que "Vídeo
    // sincronizado", usa membresía real (systemKey == SystemTagKey.REMIX_COVER, fila en `song_tag`,
    // no calculada): LibraryRepository.syncRemixCoverTag la mantiene sola según Song.ogTitle ("Título
    // original" del editor de metadatos), y el usuario también puede tocarla a mano desde la ficha de
    // la etiqueta. Mismo backfill que "Vídeo sincronizado" en v21: las canciones que ya tuvieran
    // "Título original" relleno desde antes de esta versión entran en la etiqueta de una vez.
    // v27: la relación canción↔álbum vuelve a ser N:M (tabla de cruce `song_album`, ver
    // SongAlbumCrossRef), con MIGRATION_26_27 (Migrations.kt) escrita a mano por el mismo motivo que
    // todas las de arriba: es justo la migración inversa de MIGRATION_12_13 (que en su día la había
    // simplificado a N:1, columnas `albumId`/`trackNumber`/`discNumber` directas en `songs`), y ahora
    // vuelve a hacer falta poder catalogar una canción en más de un álbum (un recopilatorio y el
    // álbum original, por ejemplo) desde el editor de metadatos ("+ Añadir otro álbum", ver
    // MetadataEditorDialogFragment). Las tres columnas viejas se van de `songs` (había que recrear la
    // tabla, SQLite no tiene DROP COLUMN en minSdk 24) y sus valores migran a `song_album` como
    // álbum principal (`position = 0`) de cada canción que ya tuviera uno.
    // v28: sin cambio de esquema — retira la etiqueta predefinida "Favoritos" (MIGRATION_27_28 en
    // Migrations.kt), por decisión de producto: SystemTagKey.FAVORITES desaparece del enum y
    // seedDefaultTags ya no la siembra. El DELETE se lleva la fila de `tags` y, en cascada, la
    // membresía (`song_tag`) que hubiera de esa etiqueta.
    // v29: añade la tabla `play_events` (PlayEventEntity), el único dato que guarda UltiMusic
    // Recount: una fila por escucha que haya llegado al 70% de la canción, con su id, cuándo empezó
    // y cuánto sonó de verdad. Todo lo que enseña el Recount (top de canciones/artistas/géneros,
    // tiempos, tarta) se DERIVA de esas filas al mirarlo, cruzándolas con la fonoteca del momento,
    // así que una edición de metadatos reescribe también los Recounts de años pasados y una canción
    // borrada manda sus escuchas al cubo "Canciones borradas". Con migración escrita a mano
    // (MIGRATION_28_29) por el mismo motivo que todas las anteriores. Dos rarezas deliberadas de esa
    // tabla, explicadas en PlayEventEntity: no tiene clave foránea a `songs` (una cascada borraría
    // justo lo que hace falta conservar) y guarda el año desnormalizado (calcularlo con `'localtime'`
    // al consultar reasignaría escuchas de fin de año si el usuario cambia de zona horaria).
    // v30: sin cambio de esquema — migración de MANAGE_EXTERNAL_STORAGE a Storage Access Framework
    // (MIGRATION_29_30 en Migrations.kt, ver SafStorage): vacía `library_roots`/`greylist_folders`
    // (sus rutas absolutas ya no sirven de nada) sin tocar `songs`, cuyos `filePath` viejos se
    // arreglan en caliente al re-conceder carpetas, no en la migración. El `Callback.onCreate` de más
    // abajo deja de sembrar `library_roots` para una instalación nueva por el mismo motivo: con SAF no
    // hay forma de "sembrar" un permiso de árbol sin que el usuario pase por el selector del sistema.
    // v31: columna nueva `songs.lyricsSearchedAt` para la búsqueda automática de letras en lrclib.net
    // (ver LyricsAutoFetcher), con migración escrita a mano (MIGRATION_30_31) por el mismo motivo que
    // todas las anteriores.
    // v32: columna nueva `songs.size` (tamaño del archivo en bytes) para reencontrar canciones
    // movidas Y renombradas: tamaño primero, duración después (ver LibraryDao.reconcile y
    // LibraryRepository.resolvePlayablePath). Migración escrita a mano (MIGRATION_31_32): las filas
    // existentes quedan a 0 y el siguiente escaneo las rellena.
    // v33: sin cambio de esquema. Se retira la etiqueta "Vídeo sincronizado" y `videoOffsetMs` pasa a
    // significar "adelantar la letra respecto del vídeo" (signo invertido); MIGRATION_32_33.
    // v34: `songs.missingSince` (MIGRATION_33_34): las canciones cuyo archivo desaparece se marcan
    // como perdidas en vez de borrarse, para que mover/renombrar archivos no pierda nada.
    // v35: sin cambio de esquema (MIGRATION_34_35). `play_events.year` pasa a ser el año de Recount:
    // las escuchas de diciembre cuentan para el año siguiente, porque el Recount sale el 1 de
    // diciembre y abarca de diciembre del año anterior a noviembre.
    // v36: `artists.country` y `artists.countryLookupName` (MIGRATION_35_36): país del artista
    // sacado de MusicBrainz para enseñar su bandera (ver ArtistCountryFetcher). Las filas existentes
    // quedan a null y se rellenan solas en segundo plano.
    // v37: tablas `playlists` y `playlist_entries` (MIGRATION_36_37): las listas dejan de ser archivos
    // `.txt` con nombres de archivo y enlazan cada canción por su id, para que renombrar un archivo no
    // la saque de sus listas. Los `.txt` existentes los importa PlaylistRepository.importLegacyFiles.
    version = 37,
    exportSchema = true
)
@TypeConverters(Converters::class)
abstract class UltiMusicDatabase : RoomDatabase() {

    abstract fun libraryDao(): LibraryDao

    companion object {
        const val DB_NAME = "ultimusic.db"

        /** Copia buena preparada para sustituir a la BD real en el próximo arranque (ver
         *  [restoreFromBackupIfNeeded]). Vive junto a la BD, en `databases/`, para que el `rename` sea
         *  atómico. Fuera de la copia automática (ver `res/xml/data_extraction_rules.xml`). */
        const val STAGED_RESTORE_NAME = "ultimusic.restore.db"

        @Volatile
        private var instance: UltiMusicDatabase? = null

        /** SOLO para los tests: suelta la BD, como si se cerrara la app. El siguiente [get] hace un
         *  arranque completo (restauración pendiente y migraciones incluidas). */
        @VisibleForTesting
        internal fun closeForTests() = synchronized(this) {
            instance?.close()
            instance = null
        }

        fun get(context: Context): UltiMusicDatabase =
            instance ?: synchronized(this) {
                instance ?: run {
                    restoreFromBackupIfNeeded(context)
                    Room.databaseBuilder(
                        context.applicationContext,
                        UltiMusicDatabase::class.java,
                        DB_NAME
                    )
                        // MIGRATION_12_13, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17,
                        // migration17To18, migration18To19, MIGRATION_19_20, migration20To21,
                        // MIGRATION_21_22, migration22To23, migration23To24, MIGRATION_24_25,
                        // migration25To26, MIGRATION_26_27, MIGRATION_27_28 y MIGRATION_29_30 conservan
                        // la biblioteca (ver Migrations.kt sobre por qué cada una se escribió a mano).
                        // Las que no son `val` necesitan el `context` -para sembrar las etiquetas
                        // predefinidas (nombres/colores salen de strings.xml/colors.xml, ver
                        // seedDefaultTags), en migration22To23 solo el color blanco de las etiquetas de
                        // idioma (R.color.um_tag_language), en migration23To24 el texto vigente de
                        // R.string.tag_recently_added_name, o en migration25To26 los colores vigentes
                        // de 4 etiquetas más el sembrado de "Remix / Cover"-, así que se construyen
                        // aquí, donde sí hay uno a mano; MIGRATION_19_20, MIGRATION_21_22,
                        // MIGRATION_24_25, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29 y
                        // MIGRATION_29_30 son `val` porque ninguna lee ningún recurso. Los saltos
                        // antiguos que nunca tuvieron migración (desde v1-v11 y 13→14) se recrean
                        // vacíos con fallbackToDestructiveMigrationFrom. Solo esos: un salto futuro
                        // sin migración registrada debe petar al abrir la BD (en las pruebas), nunca
                        // vaciar en silencio la fonoteca de los usuarios.
                        // MIGRATION_12_13 no se registra: sin 13→14 una BD v12 nunca llegaba a la
                        // actual (se recreaba vacía igualmente), y Room prohíbe que una versión del
                        // fallback (el 13) sea inicio o fin de una migración registrada: peta al abrir.
                        .addMigrations(
                            MIGRATION_14_15,
                            MIGRATION_15_16,
                            MIGRATION_16_17,
                            migration17To18(context.applicationContext),
                            migration18To19(context.applicationContext),
                            MIGRATION_19_20,
                            migration20To21(context.applicationContext),
                            MIGRATION_21_22,
                            migration22To23(context.applicationContext),
                            migration23To24(context.applicationContext),
                            MIGRATION_24_25,
                            migration25To26(context.applicationContext),
                            MIGRATION_26_27,
                            MIGRATION_27_28,
                            MIGRATION_28_29,
                            MIGRATION_29_30,
                            MIGRATION_30_31,
                            MIGRATION_31_32,
                            MIGRATION_32_33,
                            MIGRATION_33_34,
                            MIGRATION_34_35,
                            MIGRATION_35_36,
                            MIGRATION_36_37
                        )
                        .fallbackToDestructiveMigrationFrom(
                            true, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13
                        )
                        // Instalación nueva: `onCreate` es el único momento en el que se sabe que es
                        // de verdad nueva. `tags` (creada ya en v18) se siembra directamente con las 5
                        // etiquetas predefinidas vigentes (sin "Debug" ni "Favoritos"), sin pasar por
                        // migration18To19, MIGRATION_19_20, migration20To21, migration25To26 ni
                        // MIGRATION_27_28. `library_roots` YA NO se siembra aquí (a diferencia de antes
                        // de v30): con SAF no hay forma de conceder un permiso de árbol sin que el
                        // usuario pase por el selector del sistema, así que una instalación nueva
                        // arranca con esa tabla vacía y el usuario añade Download/Music/lo que quiera
                        // desde ajustes si le interesa (ver SettingsDialogFragment).
                        .addCallback(object : RoomDatabase.Callback() {
                            override fun onCreate(db: SupportSQLiteDatabase) {
                                super.onCreate(db)
                                seedDefaultTags(db, context.applicationContext)
                            }

                            // Reparación: las instalaciones nuevas desde v23 hasta este arreglo se
                            // quedaron sin ninguna predefinida (el INSERT omitía isAutoAssigned, ver
                            // seedDefaultTags). `INSERT OR IGNORE` sobre systemKey lo hace inocuo para
                            // todos los demás.
                            override fun onOpen(db: SupportSQLiteDatabase) {
                                super.onOpen(db)
                                if (!db.isReadOnly) seedDefaultTags(db, context.applicationContext)
                            }
                        })
                        .build()
                }.also { instance = it }
            }

        /**
         * Restauración en dos tiempos del `.zip` de Ajustes > Copia de seguridad (ver
         * [com.untar.ultimusic.data.backup.BackupArchive]): la importación deja la BD buena como
         * [STAGED_RESTORE_NAME] (la real está abierta y no se puede pisar en caliente) y reinicia
         * el proceso; aquí, con Room todavía sin abrir, entra en su lugar.
         *
         * Antes también restauraba la copia de `~/UltiMusic/databases/` tras reinstalar. Ya no hace
         * falta: esa carpeta no se pide, y lo que sobrevive a reinstalar es la copia automática de
         * Android, que restaura `databases/` ella sola antes del primer arranque.
         */
        private fun restoreFromBackupIfNeeded(context: Context) {
            val dbFile = context.getDatabasePath(DB_NAME)
            StagedRestore.apply(dbFile, File(dbFile.parentFile, STAGED_RESTORE_NAME))
        }
    }
}
