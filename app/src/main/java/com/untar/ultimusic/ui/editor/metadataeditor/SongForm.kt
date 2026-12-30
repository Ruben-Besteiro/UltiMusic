package com.untar.ultimusic.ui.editor.metadataeditor

import android.view.View
import android.widget.EditText
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.views.OffsetControl
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.services.mlkit.LanguageDetector
import com.untar.ultimusic.ui.editor.ArtistSplitter
import com.untar.ultimusic.ui.editor.EditedFields
import com.untar.ultimusic.ui.editor.EditorForm
import com.untar.ultimusic.ui.editor.intOrNull
import com.untar.ultimusic.ui.editor.setValue
import com.untar.ultimusic.ui.editor.splitValues
import com.untar.ultimusic.ui.editor.textOrNull

/**
 * Los campos del editor de canciones: vuelca en ellos una canción o varias, y devuelve lo que hay
 * escrito. Un campo nuevo del editor tiene que pasar por las cuatro funciones de esta clase.
 */
class SongForm(root: View, private val albumGroups: AlbumGroups, private val multiValues: MultiValueFields) {

    private val title: EditText = root.findViewById(R.id.inputTitle)
    private val artists: MaterialAutoCompleteTextView = root.findViewById(R.id.inputArtists)
    private val year: EditText = root.findViewById(R.id.inputYear)
    private val genres: EditText = root.findViewById(R.id.inputGenres)
    val album: MaterialAutoCompleteTextView = root.findViewById(R.id.inputAlbum)
    val trackNumber: EditText = root.findViewById(R.id.inputTrackNumber)
    val discNumber: EditText = root.findViewById(R.id.inputDiscNumber)
    val producers: MaterialAutoCompleteTextView = root.findViewById(R.id.inputProducers)
    val lyrics: EditText = root.findViewById(R.id.inputLyrics)
    val language: EditText = root.findViewById(R.id.inputLanguage)
    val videoUrl: EditText = root.findViewById(R.id.inputVideoUrl)
    private val comment: EditText = root.findViewById(R.id.inputComment)
    private val ogTitle: EditText = root.findViewById(R.id.inputOgTitle)
    private val ogArtist: EditText = root.findViewById(R.id.inputOgArtist)
    private val ogYear: EditText = root.findViewById(R.id.inputOgYear)

    private val videoOffset = OffsetControl(root.findViewById(R.id.offsetRuler), root.findViewById(R.id.offsetValue))
    private val lyricsOffset =
        OffsetControl(root.findViewById(R.id.lyricsOffsetRuler), root.findViewById(R.id.lyricsOffsetValue))

    /** Las cajas de las dos reglas, que no llevan "Varios valores": ver [OffsetControl.showMixed]. */
    val offsetFields: List<EditText> = listOf(videoOffset.input, lyricsOffset.input)

    /** Los campos de texto con el valor que enseña cada uno para una canción. */
    private val shown: List<Pair<EditText, (Song) -> String>> = listOf(
        title to { it.title },
        album to { it.album?.title.orEmpty() },
        artists to { song -> ArtistSplitter.join(song.artists.map { it.name }) },
        producers to { song -> ArtistSplitter.join(song.producers.map { it.name }) },
        year to { it.year?.toString().orEmpty() },
        genres to { ArtistSplitter.join(it.genres) },
        trackNumber to { it.trackNumber?.toString().orEmpty() },
        discNumber to { it.discNumber?.toString().orEmpty() },
        lyrics to { it.lyrics.orEmpty() },
        language to { LanguageDetector.localizedName(it.language).orEmpty() },
        comment to { it.comment.orEmpty() },
        videoUrl to { it.videoUrl.orEmpty() },
        ogTitle to { it.ogTitle.orEmpty() },
        ogArtist to { it.ogArtist.orEmpty() },
        ogYear to { it.ogYear?.toString().orEmpty() }
    )

    fun fill(song: Song) {
        shown.forEach { (field, value) -> field.setValue(value(song)) }
        // El primero de song.albums ya está en los campos fijos (song.album/trackNumber/discNumber, el
        // principal); los demás se reconstruyen aquí, uno por cada álbum adicional que ya tuviera.
        song.albums.drop(1).forEach { albumGroups.add(it) }
        videoOffset.show(song.videoOffsetMs.toInt())
        lyricsOffset.show(song.lyricsOffsetMs.toInt())
    }

    /**
     * Cada campo se rellena con su valor común SOLO si todas las [songs] coinciden en él; si no, se queda
     * en "Varios valores" y no se guarda mientras el usuario no escriba nada de verdad ahí (ver [edited]).
     */
    fun fill(songs: List<Song>) {
        shown.forEach { (field, value) -> multiValues.fill(field, songs.map(value)) }
        fillOffset(videoOffset, songs.map { it.videoOffsetMs })
        fillOffset(lyricsOffset, songs.map { it.lyricsOffsetMs })
    }

    private fun fillOffset(control: OffsetControl, offsets: List<Long>) =
        if (offsets.distinct().size <= 1) control.show(offsets.first().toInt()) else control.showMixed()

    /** Lo que hay AHORA MISMO en el formulario, ya limpio (recortado, vacíos a null, multivalor
     *  partido por comas). En edición múltiple, [edited] dice cuáles de estos campos se aplican de
     *  verdad; en el caso normal se aplican todos. */
    fun collect(): EditorForm = EditorForm(
        title = title.textOrNull().orEmpty(),
        album = album.textOrNull(),
        artists = artists.splitValues(),
        producers = producers.splitValues(),
        year = year.intOrNull(),
        genres = genres.splitValues(),
        lyrics = lyrics.textOrNull(),
        language = language.textOrNull(),
        comment = comment.textOrNull(),
        videoUrl = videoUrl.textOrNull(),
        videoOffsetMs = videoOffset.ms.toLong(),
        lyricsOffsetMs = lyricsOffset.ms.toLong(),
        trackNumber = trackNumber.intOrNull(),
        discNumber = discNumber.intOrNull(),
        ogTitle = ogTitle.textOrNull(),
        ogArtist = ogArtist.textOrNull(),
        ogYear = ogYear.intOrNull(),
        extraAlbums = albumGroups.collect()
    )

    /** Qué campos ha tocado de verdad el usuario. Solo se usa en edición múltiple. */
    fun edited(): EditedFields = EditedFields(
        title = multiValues.isTouched(title),
        album = multiValues.isTouched(album),
        artists = multiValues.isTouched(artists),
        producers = multiValues.isTouched(producers),
        year = multiValues.isTouched(year),
        genres = multiValues.isTouched(genres),
        lyrics = multiValues.isTouched(lyrics),
        language = multiValues.isTouched(language),
        comment = multiValues.isTouched(comment),
        videoUrl = multiValues.isTouched(videoUrl),
        videoOffsetMs = multiValues.isTouched(videoOffset.input),
        lyricsOffsetMs = multiValues.isTouched(lyricsOffset.input),
        trackNumber = multiValues.isTouched(trackNumber),
        discNumber = multiValues.isTouched(discNumber),
        ogTitle = multiValues.isTouched(ogTitle),
        ogArtist = multiValues.isTouched(ogArtist),
        ogYear = multiValues.isTouched(ogYear)
    )

    fun tint(accent: Int) {
        videoOffset.tint(accent)
        lyricsOffset.tint(accent)
    }
}
