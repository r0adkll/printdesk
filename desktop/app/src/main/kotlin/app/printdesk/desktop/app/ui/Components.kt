package app.printdesk.desktop.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composeunstyled.DropdownMenuPanel
import com.composeunstyled.UnstyledButton
import com.composeunstyled.UnstyledDropdownMenu
import com.composeunstyled.UnstyledDropdownMenuItem

@Composable
fun Text(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, maxLines: Int = Int.MAX_VALUE) {
  BasicText(text, modifier, style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** [Danger] is for what cannot be undone. */
enum class ButtonKind { Primary, Quiet, Danger }

@Composable
fun Button(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: ButtonKind = ButtonKind.Quiet, enabled: Boolean = true) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  val shape = RoundedCornerShape(Space.radius)
  val fill = when (kind) {
    ButtonKind.Primary -> Ink.accent
    ButtonKind.Quiet, ButtonKind.Danger -> if (hovered) Ink.hover else Ink.raised
  }
  UnstyledButton(
    onClick = onClick,
    enabled = enabled,
    interactionSource = interaction,
    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    modifier = modifier
      .alpha(if (enabled) 1f else 0.45f)
      .clip(shape)
      .background(fill)
      .then(if (kind != ButtonKind.Primary) Modifier.border(1.dp, Ink.border, shape) else Modifier)
      .hoverable(interaction),
  ) {
    Text(label, style = Type.body.copy(color = when (kind) { ButtonKind.Primary -> Ink.onAccent; ButtonKind.Quiet -> Ink.text; ButtonKind.Danger -> Ink.danger }, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), maxLines = 1)
  }
}

/** A small square button with a picture in place of words, which [description] gives. */
@Composable
fun IconButton(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
  val interaction = remember { MutableInteractionSource() }
  val hovered by interaction.collectIsHoveredAsState()
  val shape = RoundedCornerShape(6.dp)
  UnstyledButton(
    onClick = onClick,
    enabled = enabled,
    interactionSource = interaction,
    contentPadding = PaddingValues(0.dp),
    modifier = modifier.size(24.dp).alpha(if (enabled) 1f else 0.45f).clip(shape).background(if (hovered) Ink.hover else Ink.raised).border(1.dp, Ink.border, shape)
      .hoverable(interaction).semantics { contentDescription = description },
  ) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Image(icon, null) }
  }
}

@Composable
fun Field(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, secret: Boolean = false, placeholder: String = "", description: String = label, enabled: Boolean = true) {
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    // A field in a toolbar row says what it is by its placeholder and has no label above it.
    if (label.isNotEmpty()) Text(label, style = Type.label)
    val shape = RoundedCornerShape(Space.radius)
    // The field owns its text while it is on screen and reports every change.
    // A secret is left out of what is saved for coming back to a screen, so it goes when the field does.
    val state = if (secret) remember { TextFieldState(value) } else rememberTextFieldState(value)
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { onChange(it) } }
    val decorator = TextFieldDecorator { inner ->
      Box(Modifier.clip(shape).background(Ink.ground).border(1.dp, Ink.border, shape).padding(horizontal = 10.dp, vertical = 9.dp)) {
        if (state.text.isEmpty()) Text(placeholder, style = Type.body.copy(color = Ink.subtle))
        inner()
      }
    }
    val fieldModifier = Modifier.fillMaxWidth().semantics {
      contentDescription = description
      // A secure field draws dots but still describes itself with what was typed, so it is given dots there too.
      if (secret) {
        val dots = AnnotatedString("•".repeat(state.text.length))
        inputText = dots
        editableText = dots
      }
    }
    if (secret) {
      BasicSecureTextField(state, fieldModifier, enabled = enabled, textStyle = Type.body, cursorBrush = SolidColor(Ink.accent), decorator = decorator)
    } else {
      BasicTextField(state, fieldModifier, enabled = enabled, textStyle = Type.body, cursorBrush = SolidColor(Ink.accent), lineLimits = TextFieldLineLimits.SingleLine, decorator = decorator)
    }
  }
}

/** A drop-down of named choices. In the open list a choice can have a [detail] after its name, said more quietly. */
@Composable
fun <T> Select(label: String, options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit, modifier: Modifier = Modifier, labelled: Boolean = true, enabled: Boolean = true, detail: (T) -> String? = { null }) {
  var open by remember { mutableStateOf(false) }
  Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    // Unlabelled, the label is still what the control is called, for those who cannot see it.
    if (labelled && label.isNotEmpty()) Text(label, style = Type.label)
    UnstyledDropdownMenu(
      expanded = open,
      onExpandedChange = { open = it },
      panel = {
        DropdownMenuPanel(
          Modifier.width(240.dp).clip(RoundedCornerShape(Space.radius)).background(Ink.raised).border(1.dp, Ink.border, RoundedCornerShape(Space.radius))
            .heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(Space.xs),
        ) {
          for ((value, name) in options) {
            val interaction = remember(name) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            UnstyledDropdownMenuItem(
              onClick = { open = false; onChoose(value) },
              interactionSource = interaction,
              modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(if (hovered) Ink.hover else Color.Transparent).hoverable(interaction).padding(horizontal = 10.dp, vertical = 7.dp),
            ) {
              val more = detail(value)
              BasicText(
                buildAnnotatedString {
                  append(name)
                  if (more != null) withStyle(SpanStyle(color = Ink.muted)) { append(" · $more") }
                },
                style = Type.body.copy(color = if (value == chosen) Ink.accent else Ink.text),
              )
            }
          }
        }
      },
    ) {
      Button((options.firstOrNull { it.first == chosen }?.second ?: "") + "  ▾", onClick = { open = !open }, modifier = Modifier.semantics { contentDescription = label }, enabled = enabled)
    }
  }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
  val shape = RoundedCornerShape(12.dp)
  Column(modifier.clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape), content = content)
}

enum class Tone { Plain, Good, Warning, Bad }

@Composable
fun Notice(lines: List<String>, tone: Tone, modifier: Modifier = Modifier) {
  val color = when (tone) { Tone.Plain -> Ink.muted; Tone.Good -> Ink.ok; Tone.Warning -> Ink.warn; Tone.Bad -> Ink.danger }
  val shape = RoundedCornerShape(Space.radius)
  Column(modifier.fillMaxWidth().clip(shape).border(1.dp, color.copy(alpha = 0.4f), shape).background(color.copy(alpha = 0.08f)).padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
    lines.forEach { Text(it, style = Type.body.copy(color = color)) }
  }
}

/** A tick box's box. The row it sits in is what gets clicked. */
@Composable
fun Tick(on: Boolean, modifier: Modifier = Modifier) {
  val box = RoundedCornerShape(5.dp)
  Box(
    modifier.size(18.dp).clip(box).background(if (on) Ink.accent else Color.Transparent).border(1.5.dp, if (on) Ink.accent else Ink.subtle, box),
    contentAlignment = androidx.compose.ui.Alignment.Center,
  ) {
    if (on) Text("✓", style = Type.label.copy(color = Ink.onAccent, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold))
  }
}

@Composable
fun Swatch(hex: String, modifier: Modifier = Modifier) {
  val color = hex.removePrefix("#").toLongOrNull(16)?.let { Color(0xFF000000 or it) } ?: Ink.subtle
  Box(modifier.size(12.dp).clip(CircleShape).background(color).border(1.dp, Ink.subtle, CircleShape))
}

/** PNG bytes from the server, compared by identity so states holding one stay cheap to compare. */
class Picture(val bytes: ByteArray) {
  val bitmap: ImageBitmap? by lazy {
    try {
      org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
    } catch (e: Exception) {
      null
    }
  }
}

@Composable
fun PictureBox(picture: Picture?, description: String, modifier: Modifier = Modifier) {
  Box(modifier.clip(RoundedCornerShape(Space.radius)).background(Ink.ground), contentAlignment = Alignment.Center) {
    val bitmap = picture?.bitmap
    if (bitmap != null) Image(bitmap, description, Modifier.fillMaxSize().padding(Space.s), contentScale = ContentScale.Fit)
  }
}

@Composable
fun Labelled(label: String, content: @Composable () -> Unit) {
  Row(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalAlignment = Alignment.CenterVertically) {
    Text(label, style = Type.label)
    content()
  }
}

/**
 * A choice shown as a box as wide as it is given, which opens a list as wide. [item] draws one of the
 * list, which says by itself what it is; [shown] draws the one in hand.
 */
@Composable
fun <T> PickBox(label: String, options: List<T>, chosen: T?, onChoose: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, allowed: (T) -> Boolean = { true }, item: @Composable (T) -> Unit, shown: @Composable () -> Unit) {
  var open by remember { mutableStateOf(false) }
  val shape = RoundedCornerShape(Space.radius)
  androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    val width = maxWidth
    PickMenu(open, { open = it }, options, chosen, onChoose, width, allowed, item) {
      val interaction = remember { MutableInteractionSource() }
      val hovered by interaction.collectIsHoveredAsState()
      Row(
        Modifier.width(width).heightIn(min = 34.dp).alpha(if (enabled) 1f else 0.45f).clip(shape).background(if (hovered && enabled) Ink.hover else Ink.raised).border(1.dp, Ink.border, shape)
          .hoverable(interaction).clickable(enabled = enabled, role = Role.DropdownList) { open = !open }.semantics { contentDescription = label }
          .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
      ) {
        Box(Modifier.weight(1f)) { shown() }
        Text("▾", style = Type.muted)
      }
    }
  }
}

/** A list that opens under [anchor], with the one in hand ticked. One that is not [allowed] is shown and cannot be chosen. */
@Composable
fun <T> PickMenu(open: Boolean, onOpen: (Boolean) -> Unit, options: List<T>, chosen: T?, onChoose: (T) -> Unit, width: Dp, allowed: (T) -> Boolean = { true }, item: @Composable (T) -> Unit, anchor: @Composable () -> Unit) {
  val shape = RoundedCornerShape(Space.radius)
  UnstyledDropdownMenu(
    expanded = open,
    onExpandedChange = onOpen,
    panel = {
      DropdownMenuPanel(Modifier.width(width).clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape).heightIn(max = 320.dp).verticalScroll(rememberScrollState()).padding(Space.xs)) {
        for (option in options) {
          val interaction = remember(option) { MutableInteractionSource() }
          val hovered by interaction.collectIsHoveredAsState()
          UnstyledDropdownMenuItem(
            onClick = { onOpen(false); onChoose(option) },
            enabled = allowed(option),
            interactionSource = interaction,
            modifier = Modifier.fillMaxWidth().alpha(if (allowed(option)) 1f else 0.45f).clip(RoundedCornerShape(6.dp)).background(if (hovered) Ink.hover else Color.Transparent).hoverable(interaction).padding(horizontal = 10.dp, vertical = 7.dp),
          ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
              Box(Modifier.weight(1f)) { item(option) }
              if (option == chosen) Text("✓", style = Type.body.copy(color = Ink.accentText))
            }
          }
        }
      }
    },
  ) { anchor() }
}

/** A whole number that goes up and down a step at a time. */
@Composable
fun Stepper(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
  val shape = RoundedCornerShape(Space.radius)
  Row(modifier.width(96.dp).height(34.dp).clip(shape).background(Ink.raised).border(1.dp, Ink.border, shape), verticalAlignment = Alignment.CenterVertically) {
    @Composable
    fun step(sign: String, what: String, to: Int) = Box(
      Modifier.width(30.dp).height(34.dp).clickable(enabled = to in range, role = Role.Button) { onChange(to) }.semantics { contentDescription = "$label: $what" }.alpha(if (to in range) 1f else 0.35f),
      contentAlignment = Alignment.Center,
    ) { Text(sign, style = Type.heading) }
    step("−", "one less", value - 1)
    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { Text("$value", Modifier.semantics { contentDescription = "$label: $value" }, style = Type.heading) }
    step("+", "one more", value + 1)
  }
}
