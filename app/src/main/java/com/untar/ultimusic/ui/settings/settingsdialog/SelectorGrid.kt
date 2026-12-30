package com.untar.ultimusic.ui.settings.settingsdialog

import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.GridLayout
import androidx.annotation.LayoutRes
import com.untar.ultimusic.R

/**
 * Añade la casilla número [index] a una cuadrícula de opciones que se eligen tocándolas (banderas de
 * idioma, colores del tema) y la devuelve. [size] es el lado en píxeles, o null para el del [layout].
 */
internal fun GridLayout.addOption(
    @LayoutRes layout: Int,
    index: Int,
    description: String,
    size: Int? = null,
    onClick: () -> Unit
): View {
    val cell = LayoutInflater.from(context).inflate(layout, this, false)
    cell.contentDescription = description
    cell.setOnClickListener { onClick() }
    cell.layoutParams = GridLayout.LayoutParams(
        GridLayout.spec(index / columnCount),
        GridLayout.spec(index % columnCount, 1f),
    ).apply {
        if (size != null) {
            width = size
            height = size
        }
        setGravity(Gravity.CENTER)
        if (index >= columnCount) topMargin = resources.getDimensionPixelSize(R.dimen.language_grid_row_gap)
    }
    addView(cell)
    return cell
}
