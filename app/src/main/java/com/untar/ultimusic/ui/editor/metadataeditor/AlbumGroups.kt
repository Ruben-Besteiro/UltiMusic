package com.untar.ultimusic.ui.editor.metadataeditor

import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputLayout
import com.untar.ultimusic.R
import com.untar.ultimusic.model.SongAlbumEntry
import com.untar.ultimusic.ui.editor.AlbumSlot
import com.untar.ultimusic.ui.editor.intOrNull
import com.untar.ultimusic.ui.editor.setSuggestions
import com.untar.ultimusic.ui.editor.textOrNull

/**
 * Los álbumes adicionales de una canción, más allá del principal (que usa los campos fijos del
 * formulario): un grupo de título, disco y pista por cada "+ Añadir otro álbum" pulsado, o ya
 * reconstruidos al abrir una canción que estuviera en más de uno.
 *
 * Solo existen al editar UNA canción: con varias no se enseñan y cada una conserva los suyos.
 *
 * [onAdded] y [onRemoved] avisan de los campos creados y quitados, para engancharlos al color dinámico y
 * al seguimiento de cambios como si hubieran estado siempre en el XML.
 */
class AlbumGroups(
    private val container: LinearLayout,
    private val onAdded: (List<TextInputLayout>, List<EditText>) -> Unit,
    private val onRemoved: (List<TextInputLayout>, List<EditText>) -> Unit
) {

    private class Group(root: View) {
        val album: MaterialAutoCompleteTextView = root.findViewById(R.id.groupInputAlbum)
        val discNumber: EditText = root.findViewById(R.id.groupInputDiscNumber)
        val trackNumber: EditText = root.findViewById(R.id.groupInputTrackNumber)
    }

    private val groups = mutableListOf<Group>()

    /** Los títulos que ofrece el desplegable de cada grupo, también el de los que se creen después. */
    var titles: List<String> = emptyList()
        set(value) {
            field = value
            groups.forEach { setSuggestions(it.album, value) }
        }

    /** Añade un grupo al final, vacío o ya relleno con [prefill]. */
    fun add(prefill: SongAlbumEntry? = null) {
        val root = LayoutInflater.from(container.context).inflate(R.layout.item_editor_album_group, container, false)
        val group = Group(root)
        if (prefill != null) {
            group.album.setText(prefill.album.title, false)
            group.discNumber.setText(prefill.discNumber?.toString().orEmpty())
            group.trackNumber.setText(prefill.trackNumber?.toString().orEmpty())
        }
        setSuggestions(group.album, titles)
        groups.add(group)
        container.addView(root)

        val layouts = listOf<TextInputLayout>(
            root.findViewById(R.id.groupLayoutAlbum), root.findViewById(R.id.groupLayoutDiscNumber),
            root.findViewById(R.id.groupLayoutTrackNumber)
        )
        val fields = listOf(group.album, group.discNumber, group.trackNumber)
        onAdded(layouts, fields)
        root.findViewById<View>(R.id.btnRemoveAlbumGroup).setOnClickListener {
            groups.remove(group)
            container.removeView(root)
            onRemoved(layouts, fields)
        }
    }

    fun collect(): List<AlbumSlot> = groups.map {
        AlbumSlot(it.album.textOrNull(), it.trackNumber.intOrNull(), it.discNumber.intOrNull())
    }
}
