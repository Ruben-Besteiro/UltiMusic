package com.untar.ultimusic.model

data class Artist(
    val id: Long = 0,
    val name: String,
    val imageName: String?,
    /** País según MusicBrainz (ver [com.untar.ultimusic.data.db.entities.ArtistEntity.country]). */
    val country: String? = null
)
