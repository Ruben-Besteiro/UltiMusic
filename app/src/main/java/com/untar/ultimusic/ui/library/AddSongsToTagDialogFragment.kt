package com.untar.ultimusic.ui.library

import androidx.core.os.bundleOf
import androidx.fragment.app.activityViewModels
import com.untar.ultimusic.R
import com.untar.ultimusic.ui.common.AddSongsDialogFragment
import kotlinx.coroutines.flow.Flow

/** Añadir canciones de golpe a una etiqueta (ver [AddSongsDialogFragment]). */
class AddSongsToTagDialogFragment : AddSongsDialogFragment() {

    private val tagsViewModel: TagsViewModel by activityViewModels()

    private val tagId: Long by lazy { requireArguments().getLong(ARG_TAG_ID) }
    private val tagName: String by lazy { requireArguments().getString(ARG_TAG_NAME).orEmpty() }

    override val title get() = getString(R.string.add_songs_to_tag_title, tagName)

    override fun songs(query: Flow<String>) = tagsViewModel.songsNotInTag(tagId, query)

    override fun add(songIds: List<Long>) {
        tagsViewModel.applyTagsToSongs(songIds, addTagIds = setOf(tagId), removeTagIds = emptySet())
    }

    companion object {
        private const val ARG_TAG_ID = "tagId"
        private const val ARG_TAG_NAME = "tagName"
        const val TAG = "addSongsToTag"

        fun newInstance(tagId: Long, tagName: String): AddSongsToTagDialogFragment =
            AddSongsToTagDialogFragment().apply {
                arguments = bundleOf(ARG_TAG_ID to tagId, ARG_TAG_NAME to tagName)
            }
    }
}
