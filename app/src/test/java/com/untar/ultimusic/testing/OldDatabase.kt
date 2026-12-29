package com.untar.ultimusic.testing

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Crea bases de datos de versiones ANTERIORES de la app a partir de los esquemas que Room exporta a
 * `app/schemas`, para comprobar que las migraciones conservan lo que había dentro.
 */
object OldDatabase {

    private val schemaDir = File("schemas/com.untar.ultimusic.data.db.UltiMusicDatabase")

    /** Versiones con esquema guardado, de la más antigua a la más nueva. */
    val versions: List<Int> = schemaDir.listFiles().orEmpty().mapNotNull { it.nameWithoutExtension.toIntOrNull() }.sorted()

    private fun schema(version: Int): JSONObject =
        JSONObject(File(schemaDir, "$version.json").readText()).getJSONObject("database")

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    /** Tabla → columnas (nombre y si es de texto) de esa versión. */
    fun tables(version: Int): Map<String, List<Pair<String, Boolean>>> =
        schema(version).getJSONArray("entities").objects().associate { entity ->
            entity.getString("tableName") to entity.getJSONArray("fields").objects()
                .map { it.getString("columnName") to (it.getString("affinity") == "TEXT") }
        }

    /** Crea en [file] una BD vacía de la versión [version] y la rellena con [fill]. */
    fun create(file: File, version: Int, fill: (SQLiteDatabase) -> Unit) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
            val schema = schema(version)
            for (entity in schema.getJSONArray("entities").objects()) {
                val table = entity.getString("tableName")
                db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                for (index in entity.optJSONArray("indices")?.objects().orEmpty()) {
                    db.execSQL(index.getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
            fill(db)
            db.version = version
        }
    }

    fun createInstalled(context: Context, name: String, version: Int, fill: (SQLiteDatabase) -> Unit) =
        create(context.getDatabasePath(name), version, fill)

    /** Inserta una canción con lo mínimo que piden las v35 y v36. */
    fun insertSong(db: SQLiteDatabase, id: Long, path: String, title: String) = db.execSQL(
        "INSERT INTO songs (id, filePath, title, duration, genres, videoOffsetMs, lyricsOffsetMs, hiddenByGreylist, size) " +
            "VALUES (?, ?, ?, 1000, '', 0, 0, 0, 500)",
        arrayOf<Any>(id, path, title)
    )
}
