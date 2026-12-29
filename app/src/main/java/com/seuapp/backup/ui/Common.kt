package com.seuapp.backup.ui

import android.content.Context
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seuapp.backup.R
import com.seuapp.backup.domain.FileKind
import java.text.NumberFormat

/** Toda tela usa esta margem lateral: títulos, linhas e botões começam no mesmo eixo. */
val Edge = 20.dp

fun Context.bytes(value: Long): String = Formatter.formatShortFileSize(this, value)

fun count(value: Int): String = NumberFormat.getIntegerInstance().format(value)

fun files(value: Int) = "${count(value)} ${if (value == 1) "arquivo" else "arquivos"}"

@DrawableRes
fun FileKind.icon() = when (this) {
    FileKind.PHOTO -> R.drawable.ic_photo
    FileKind.VIDEO -> R.drawable.ic_video
    FileKind.AUDIO -> R.drawable.ic_audio
    FileKind.DOCUMENT -> R.drawable.ic_document
    FileKind.OTHER -> R.drawable.ic_other
}

@Composable
fun ScreenTitle(text: String, detail: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = Edge, end = Edge, top = 20.dp, bottom = 12.dp)) {
        Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        if (detail != null) Text(
            detail, Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun SectionTitle(text: String) = Text(
    text, Modifier.padding(start = Edge, end = Edge, top = 24.dp, bottom = 4.dp).semantics { heading() },
    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary
)

/** Barra das telas que abrem por cima, com o botão de voltar. */
@Composable
fun BackBar(title: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 8.dp, end = Edge),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), "Voltar") }
        Text(
            title, Modifier.padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
    }
}

/** Linha padrão das listas: ícone, título com detalhe e algo à direita. */
@Composable
fun ItemRow(
    title: String,
    detail: String? = null,
    @DrawableRes icon: Int? = null,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    detailColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    titleLines: Int = 1,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit = {}
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(modifier).heightIn(min = 64.dp).padding(horizontal = Edge, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) Box(Modifier.width(40.dp)) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = iconTint)
        }
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(
                detail, style = MaterialTheme.typography.bodySmall, color = detailColor, maxLines = 3, overflow = TextOverflow.Ellipsis
            )
        }
        trailing()
    }
}

@Composable
fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) = ItemRow(
    title, detail, titleLines = 2,
    modifier = Modifier.toggleable(checked, role = Role.Switch, onValueChange = onChange)
) { Switch(checked, onCheckedChange = null) }

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) =
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 54.dp), enabled, shape = MaterialTheme.shapes.medium) { Text(text) }

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) =
    OutlinedButton(onClick, modifier.fillMaxWidth().heightIn(min = 54.dp), shape = MaterialTheme.shapes.medium) { Text(text) }

/** Ação de texto no fim de uma linha, encostada na margem como os outros controles. */
@Composable
fun RowAction(text: String, onClick: () -> Unit) =
    TextButton(onClick, contentPadding = PaddingValues(start = 12.dp, top = 8.dp, bottom = 8.dp)) { Text(text) }

/** Indica que a linha abre outra tela. */
@Composable
fun Chevron() = Icon(painterResource(R.drawable.ic_forward), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.outline)

/** Aviso com o que aconteceu e o botão que resolve. */
@Composable
fun Notice(text: String, action: String? = null, error: Boolean = false, modifier: Modifier = Modifier, onAction: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 6.dp),
        shape = MaterialTheme.shapes.medium,
        color = if (error) colors.errorContainer else colors.primaryContainer,
        contentColor = if (error) colors.onErrorContainer else colors.onPrimaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (action != null) Button(onAction, shape = MaterialTheme.shapes.small) { Text(action) }
        }
    }
}
