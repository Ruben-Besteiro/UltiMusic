package com.untar.ultimusic.ui.library

import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.lists.attachScrollbarDrag
import com.untar.ultimusic.helpers.lists.sectionLetter
import com.untar.ultimusic.ui.PlayerViewModel
import com.untar.ultimusic.ui.common.highlightNowPlaying
import com.untar.ultimusic.covers.CoverArt
import com.untar.ultimusic.ui.common.followImageColor
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Pestaña de Artistas. */
class PeopleFragment : Fragment(R.layout.fragment_library_list) {

    private val libraryViewModel: LibraryViewModel by activityViewModels()
    private val playerViewModel: PlayerViewModel by activityViewModels()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val recycler = view.findViewById<RecyclerView>(R.id.recyclerLibrary)
        val emptyView = view.findViewById<TextView>(R.id.emptyView)
        emptyView.followImageColor(viewLifecycleOwner)
        emptyView.setText(R.string.no_artists)

        val adapter = PeopleAdapter(
            onPersonClick = { person -> DetailDialogFragment.showArtist(this, person.id) }
        )
        // Con "Ver países" marcado en el ojo (ver LibraryViewModel.showCountries) la pestaña lista
        // solo países y se cambia de adaptador; los artistas se ocultan.
        val countriesAdapter = CountriesAdapter(
            onCountryClick = { country -> DetailDialogFragment.showCountry(this, country.code) }
        )
        val showingCountries = { libraryViewModel.showCountries.value }
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = if (showingCountries()) countriesAdapter else adapter
        val source = libraryViewModel.artists
        val scrollbar = recycler.attachScrollbarDrag { position ->
            if (showingCountries()) sectionLetter(countriesAdapter.countryAt(position)?.let {
                com.untar.ultimusic.appearance.CountryFlags.displayName(requireContext(), it.code)
            })
            else sectionLetter(source.value.getOrNull(position)?.name)
        }

        scrollbar.highlightNowPlaying(viewLifecycleOwner, playerViewModel) { pos, song, kind, name ->
            if (showingCountries()) {
                val code = countriesAdapter.countryAt(pos)?.code
                code != null && song.artists.any { it.country?.uppercase() == code }
            } else {
                val id = adapter.personAt(pos)?.id
                id != null && song.artists.any { it.id == id }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    // Ver el comentario de CoverArt.revision (mismo motivo que en SongsFragment): la
                    // carátula de una persona sin imagen propia sale de sus canciones (ver
                    // GroupCoverFetcher en CoverArt.kt), así que editar solo esa carátula tampoco
                    // cambiaría nada en el PersonSummary sin esto.
                    combine(
                        libraryViewModel.showCountries, source, libraryViewModel.countries, CoverArt.revision
                    ) { countries, people, countryList, _ -> Triple(countries, people, countryList) }
                        .collect { (countries, people, countryList) ->
                            val target = if (countries) countriesAdapter else adapter
                            if (recycler.adapter !== target) {
                                recycler.adapter = target
                                recycler.scrollToPosition(0)
                            }
                            if (countries) {
                                countriesAdapter.submit(countryList)
                                emptyView.setText(R.string.no_countries)
                            } else {
                                adapter.submit(people)
                                emptyView.setText(R.string.no_artists)
                            }
                            val empty = if (countries) countryList.isEmpty() else people.isEmpty()
                            emptyView.visibility = if (empty) View.VISIBLE else View.GONE
                        }
                }
                // La barra de scroll sigue el amarillo dinámico de lo que suena, igual que en el
                // resto de pestañas.
                launch {
                    playerViewModel.accentColor.collect { accent -> scrollbar.setAccentColor(accent) }
                }
            }
        }
    }
}
