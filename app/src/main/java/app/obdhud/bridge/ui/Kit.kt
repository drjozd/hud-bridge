/*
 * Copyright 2026 UsuCap.io
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.obdhud.bridge.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obdhud.bridge.R

/** Dark only, in the glasses' green: it is used in a car, often at night. */
object Ink {
    val green = Color(0xFF2BD98F)
    val onGreen = Color(0xFF00271A)
    val background = Color(0xFF0B0F0E)
    val card = Color(0xFF161C1A)
    val raised = Color(0xFF232B28)
    val text = Color(0xFFF1F5F3)
    val dim = Color(0xFFA3AFAA)
    val line = Color(0xFF34403B)
    val amber = Color(0xFFFFC266)
}

@Composable
fun BridgeTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Ink.green, onPrimary = Ink.onGreen, secondary = Ink.green, onSecondary = Ink.onGreen,
        background = Ink.background, onBackground = Ink.text, surface = Ink.background, onSurface = Ink.text,
        surfaceVariant = Ink.card, onSurfaceVariant = Ink.dim, surfaceContainerHigh = Ink.raised, surfaceContainerHighest = Ink.raised,
        outline = Ink.line, outlineVariant = Ink.line, error = Color(0xFFFFA498),
    ),
    content = content,
)

/** Scrolling page with an optional back arrow and a bottom area that stays in view. */
@Composable
fun Page(
    title: String?,
    onBack: (() -> Unit)? = null,
    action: @Composable () -> Unit = {},
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) = Surface(Modifier.fillMaxSize(), color = Ink.background) {
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val width = Modifier.widthIn(max = 600.dp).fillMaxWidth()
        if (title != null || onBack != null) Row(
            width.heightIn(min = 64.dp).padding(start = if (onBack == null) 20.dp else 8.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), "Back") }
            Text(
                title.orEmpty(),
                Modifier.weight(1f).padding(start = if (onBack == null) 0.dp else 4.dp).semantics { if (!title.isNullOrEmpty()) heading() },
                fontSize = 22.sp, fontWeight = FontWeight.SemiBold,
            )
            action()
        }
        Column(
            width.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content,
        )
        if (bottom != null) Column(
            width.padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally, content = bottom,
        )
    }
}

@Composable
fun Headline(text: String) =
    Text(text, Modifier.semantics { heading() }, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)

@Composable
fun Section(text: String) =
    Text(text, Modifier.padding(top = 12.dp).semantics { heading() }, fontSize = 15.sp, color = Ink.green, fontWeight = FontWeight.Medium)

@Composable
fun Body(text: String, modifier: Modifier = Modifier) = Text(text, modifier, fontSize = 16.sp, lineHeight = 23.sp, color = Ink.dim)

@Composable
fun Warn(text: String) = Text(text, fontSize = 16.sp, lineHeight = 23.sp, color = Ink.amber)

@Composable
fun Panel(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Ink.card)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(18.dp),
    content = content,
)

/** Icon, title, some detail, and a chevron when it leads somewhere. */
@Composable
fun RowPanel(@DrawableRes icon: Int, title: String, detail: String, onClick: (() -> Unit)? = null, tint: Color = Ink.green) =
    Panel(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Ink.raised), Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(22.dp), tint = tint)
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.Medium)
                if (detail.isNotEmpty()) Text(detail, fontSize = 14.sp, lineHeight = 20.sp, color = Ink.dim)
            }
            if (onClick != null) Icon(painterResource(R.drawable.ic_chevron), null, tint = Ink.dim)
        }
    }

@Composable
fun BigButton(text: String, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(18.dp),
) { Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center) }

@Composable
fun QuietButton(text: String, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = RoundedCornerShape(18.dp),
    border = BorderStroke(1.dp, Ink.line),
) { Text(text, fontSize = 16.sp, color = if (enabled) Ink.text else Ink.dim, textAlign = TextAlign.Center) }

@Composable
fun LinkButton(text: String, onClick: () -> Unit) =
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(text, fontSize = 15.sp, color = Ink.dim) }

@Composable
fun <T> Choice(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit) = Row(
    Modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(16.dp)).background(Ink.card).padding(4.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp),
) {
    options.forEach { (value, label) ->
        val on = value == selected
        Box(
            Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Ink.green else Color.Transparent)
                .selectable(on, role = Role.RadioButton) { onSelect(value) },
            Alignment.Center,
        ) { Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (on) Ink.onGreen else Ink.text, maxLines = 1) }
    }
}
