package com.untar.ultimusic.ui.library

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.untar.ultimusic.R
import com.untar.ultimusic.helpers.lists.DiffedList
import com.untar.ultimusic.helpers.lists.PersonRow
import com.untar.ultimusic.model.PersonSummary

/**
 * Lista de la pestaña de Artistas: una imagen circular con el nombre y, debajo, cuántos álbumes y
 * canciones tiene.
 */
class PeopleAdapter(
    private val onPersonClick: (PersonSummary) -> Unit
) : RecyclerView.Adapter<PersonRow>() {

    /** Ver [DiffedList]: solo se repintan las filas que cambian de verdad. */
    private val people = DiffedList<PersonSummary>(this) { it.id }

    fun submit(list: List<PersonSummary>) = people.submit(list)

    fun personAt(position: Int): PersonSummary? = if (position in 0 until people.size) people[position] else null

    override fun getItemCount(): Int = people.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PersonRow {
        val inflater = LayoutInflater.from(parent.context)
        return PersonRow(inflater.inflate(R.layout.item_person, parent, false))
    }

    override fun onBindViewHolder(holder: PersonRow, position: Int) {
        holder.bind(people[position], onPersonClick)
    }
}
