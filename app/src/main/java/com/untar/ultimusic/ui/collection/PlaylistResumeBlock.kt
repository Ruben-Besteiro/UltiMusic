package com.untar.ultimusic.ui.collection

import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import com.google.android.material.button.MaterialButton
import com.untar.ultimusic.R
import com.untar.ultimusic.model.Song

/** "Posición actual" y botón REANUDAR de la cabecera de una lista. Oculto hasta que se llama a [show]. */
internal class PlaylistResumeBlock(root: View) {
    private val block: View = root.findViewById(R.id.collectionResumeBlock)
    private val icon: ImageView = root.findViewById(R.id.collectionResumeIcon)
    private val text: TextView = root.findViewById(R.id.collectionResumeText)
    private val button: MaterialButton = root.findViewById(R.id.btnResumePlaylist)

    /** [song] es donde se quedó la lista (null = no hay nada guardado). El botón sobra mientras ella misma
     *  está sonando ([playing]); el texto no. */
    fun show(song: Song?, playing: Boolean, onResume: () -> Unit) {
        block.isVisible = song != null
        if (song == null) return
        text.text = text.context.getString(R.string.playlist_current_song, song.title)
        button.isVisible = !playing
        button.setOnClickListener { onResume() }
    }

    fun setColor(color: Int) {
        icon.setColorFilter(color)
        text.setTextColor(color)
        button.setTextColor(color)
        button.iconTint = ColorStateList.valueOf(color)
    }
}
