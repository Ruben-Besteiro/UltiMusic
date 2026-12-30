
package com.untar.ultimusic.ui.editor

import android.os.Bundle
import android.view.View
import android.widget.ImageView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import coil.load
import com.untar.ultimusic.ui.editor.metadataeditor.MetadataEditorDialogFragment
import com.untar.ultimusic.R
import com.untar.ultimusic.data.db.entities.AlbumEntity
import com.untar.ultimusic.model.Song
import com.untar.ultimusic.model.SuggestionKind
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.covers.CoverLoader
import com.untar.ultimusic.covers.CoverRef
import kotlinx.coroutines.launch

/**
 * Editor de metadatos de un ÁLBUM, a pantalla completa. Gemelo de [MetadataEditorDialogFragment]
 * (mismo tipo de [DialogFragment] a pantalla completa, mismo aviso de cambios sin guardar al
 * intentar salir, mismo tintado de acento en los campos), pero con los campos que tiene un
 * álbum en vez de una canción suelta: título, artista(s), año, género(s) y portada.
 *
 * Lo abre el botón de 3 puntos de la ficha de álbum (ver
 * [com.untar.ultimusic.ui.library.DetailDialogFragment]). Al guardar, la propia ficha se repinta
 * sola: su cabecera sale de la misma consulta de Room que este editor acaba de escribir.
 */
class AlbumEditorDialogFragment : EditorDialogFragment(R.layout.dialog_album_editor) {

    private val viewModel: AlbumEditorViewModel by viewModels()
    override val isSaving get() = viewModel.isSaving

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.setAlbumId(requireArguments().getLong(ARG_ALBUM_ID))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.album.collect { pair -> if (pair != null) fillForm(pair.first, pair.second) }
                }
                launch {
                    viewModel.artistNames.collect { names -> setSuggestions(inputArtists, names) }
                }
                launch {
                    viewModel.saved.collect { result ->
                        if (result != null) {
                            onSaved()
                            refreshQueuedAlbumSongs(result.songs)
                            viewModel.consumeSaved()
                        }
                    }
                }
            }
        }
    }

    /** Vuelca el álbum en los campos. Solo la primera vez (ver [fillOnce]). */
    private fun fillForm(album: AlbumEntity, artistNames: List<String>) {
        fillOnce {
            // Sin error(...): igual que en el editor de canciones, si no hay carátula se deja el
            // ImageView sin imagen y se ve el mismo fondo cover_placeholder que en las listas.
            if (pickedImage == null) {
                cover.load(
                    CoverArt.cover(requireContext(), CoverRef(album.imageName, null, null)),
                    CoverLoader.get(requireContext())
                )
            }

            inputTitle.setText(album.title)
            inputArtists.setText(ArtistSplitter.join(artistNames), false)
            inputYear.setText(album.year?.toString().orEmpty())
            inputGenres.setText(ArtistSplitter.join(album.genres))
        }
    }

    override fun openMetadataSuggestions() {
        val (title, artist) = searchTerms(missing = R.string.autofill_missing_query_album) ?: return
        MetadataSuggestionsDialogFragment.newInstance(SuggestionKind.ALBUM, title, artist)
            .show(childFragmentManager, TAG_SUGGESTIONS)
    }

    override fun save() {
        val title = inputTitle.text.toString().trim()
        if (title.isEmpty()) {
            toast(R.string.album_editor_title_required)
            return
        }

        viewModel.save(
            AlbumEditorForm(
                title = title,
                artists = inputArtists.splitValues(),
                year = inputYear.intOrNull(),
                genres = inputGenres.splitValues()
            ),
            pickedImage
        )
    }

    /**
     * Sustituye, en la canción que suena y en la cola, las canciones de [songs] (todas las del
     * álbum ya recién guardado) por su versión al día — mismo motivo que
     * [MetadataEditorDialogFragment] llama a [PlayerViewModel.refreshSong] tras guardar una canción
     * suelta: [PlaybackService][com.untar.ultimusic.playback.PlaybackService] guarda su propia copia
     * de cada [Song] en `currentSong`/`queue`, así que editar el álbum en Room no la actualiza ahí
     * sola. Sin esto, el título del álbum en el subtítulo "Artista | Álbum | Año" del iPod (tanto en
     * la canción actual como en cada fila de la cola) se quedaría con el valor viejo hasta que esa
     * canción concreta volviera a arrancar.
     *
     * Se filtra ANTES a las que de verdad estén sonando o en cola: [PlayerViewModel.refreshSong]
     * recorre la cola entera en cada llamada, y la mayoría de las canciones de un álbum no van a
     * estar ahí.
     */
    private fun refreshQueuedAlbumSongs(songs: List<Song>) {
        val relevantIds = playerViewModel.queue.value.mapTo(mutableSetOf()) { it.id }
        playerViewModel.currentSong.value?.let { relevantIds.add(it.id) }
        songs.filter { it.id in relevantIds }.forEach { playerViewModel.refreshSong(it) }
    }

    companion object {
        private const val ARG_ALBUM_ID = "albumId"

        fun newInstance(albumId: Long): AlbumEditorDialogFragment =
            AlbumEditorDialogFragment().apply {
                arguments = Bundle().apply { putLong(ARG_ALBUM_ID, albumId) }
            }
    }
}
