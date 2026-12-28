package com.seuapp.backup.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Tela feita só com componentes básicos, para abrir mesmo se o problema estiver no resto do app. */
fun crashView(activity: Activity, details: String, onRetry: () -> Unit): View {
    val pad = (24 * activity.resources.displayMetrics.density).toInt()
    val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, pad, pad, pad)
    }
    fun add(view: View) = column.addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    add(TextView(activity).apply { textSize = 22f; text = "O app fechou por causa de um erro" })
    add(TextView(activity).apply { textSize = 16f; text = "Copie os detalhes e envie para quem cuida do app." })
    add(Button(activity).apply {
        text = "Copiar detalhes"
        setOnClickListener { copyText(activity, details) }
    })
    add(Button(activity).apply {
        text = "Continuar"
        setOnClickListener { onRetry() }
    })
    add(TextView(activity).apply { textSize = 12f; text = details; setTextIsSelectable(true) })
    return ScrollView(activity).apply { fitsSystemWindows = true; addView(column) }
}
