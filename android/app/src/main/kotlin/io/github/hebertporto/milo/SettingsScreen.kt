package io.github.hebertporto.milo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.conversation.Rhythm
import io.github.hebertporto.milo.faces.Person
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val Cyan = Color(0xFF6BE8FF)
internal val Green = Color(0xFF7CF2A4)
internal val Amber = Color(0xFFFFD27A)
internal val Red = Color(0xFFFF8A80)
internal val Light = Color(0xFFDCE8EC)
internal val Off = Color(0xFF8FA3AD)
internal val Card = Color(0xFF12191C)

@Composable
fun SettingsScreen(
    people: List<Person>,
    opensAtBoot: Boolean,
    rhythm: Rhythm,
    onChangeRhythm: (Rhythm) -> Unit,
    heyMilo: Boolean,
    onChangeHeyMilo: (Boolean) -> Unit,
    onOpenRoutines: () -> Unit,
    onEnroll: (Person?) -> Unit,
    onErase: (Person) -> Unit,
    onChangePin: (String) -> Unit,
    onChangeHomeScreen: () -> Unit,
    onLeave: () -> Unit,
    /** "192.168.0.10", or null without a paired computer. */
    computer: String? = null,
    onPair: suspend (code: String, address: String) -> Pairing = { _, _ -> Pairing.NOT_FOUND },
    onTestComputer: suspend () -> Boolean = { false },
    onForgetComputer: () -> Unit = {},
) {
    var erasing by remember { mutableStateOf<String?>(null) }
    var changingPin by remember { mutableStateOf(false) }
    if (changingPin) {
        NewPin("Choose a new PIN", onCreate = { onChangePin(it); changingPin = false }, onLeave = { changingPin = false })
        return
    }
    Sheet("Settings", "Done", onLeave) {
        Title("Family")
        Text(
            if (people.isEmpty()) "Milo does not know anyone yet. Add the first person so he can say hi by name."
            else "Milo looks for these faces while he is awake.",
            color = Off, fontSize = 15.sp,
        )
        for (p in people) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(Modifier.size(46.dp).background(Color(0xFF1F3B43), CircleShape), contentAlignment = Alignment.Center) {
                    Text(p.name.take(1).uppercase(), color = Cyan, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                }
                Column(Modifier.weight(1f)) {
                    Text(p.name, color = Light, fontSize = 19.sp)
                    Text(if (p.signatures.isEmpty()) "Needs a new face scan" else p.role.text, color = if (p.signatures.isEmpty()) Amber else Off, fontSize = 14.sp)
                }
            }
            if (erasing == p.id) {
                Text("Delete ${p.name}? Milo forgets this face for good.", color = Light, fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Action("Delete", Red) { erasing = null; onErase(p) }
                    Action("Keep") { erasing = null }
                }
            } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("Scan again") { onEnroll(p) }
                Action("Delete") { erasing = p.id }
            }
        }
        FilledButton("Add a person") { onEnroll(null) }
        Spacer(Modifier.height(10.dp))
        Title("Routines")
        Text("Steps before leaving home, days off, and when Milo sleeps.", color = Off, fontSize = 15.sp)
        Action("Open routines", onClick = onOpenRoutines)
        Spacer(Modifier.height(10.dp))
        Title("Saying hi")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Rhythm.entries.forEach { r -> Button(r.text, r == rhythm) { onChangeRhythm(r) } } }
        Text(rhythm.explanation, color = Off, fontSize = 15.sp)
        Spacer(Modifier.height(10.dp))
        Title("Hey Milo")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button("On", heyMilo) { onChangeHeyMilo(true) }; Button("Off", !heyMilo) { onChangeHeyMilo(false) } }
        Text(if (heyMilo) "Say \"Hey Milo\", \"Hi Milo\" or \"Hello Milo\". When you are in front of him, \"Milo\" is enough. Wait for his face to change, then talk. While he waits, the sound stays on this phone and is not saved." else "Tap Milo's face to talk to him.", color = Off, fontSize = 15.sp)
        Spacer(Modifier.height(10.dp))
        Title("Home computer")
        HomeComputer(computer, onPair, onTestComputer, onForgetComputer)
        Spacer(Modifier.height(10.dp))
        Title("Phone")
        Action(if (opensAtBoot) "Stop opening when the phone starts" else "Open when the phone starts", onClick = onChangeHomeScreen)
        Action("Change PIN") { changingPin = true }
        Text("Faces stay on this phone, as numbers. No photos are saved.", color = Off, fontSize = 13.sp)
    }
}

@Composable
internal fun HomeComputer(computer: String?, onPair: suspend (String, String) -> Pairing, onTest: suspend () -> Boolean, onForget: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Text(
        if (computer == null) "It is Milo's brain: it works out what people mean and answers. Run \"milo pair\" on the computer and type the 8 numbers here. This app sends your words only to that computer. Android's speech recognizer may use the internet."
        else "Connected to $computer. Milo sends it the words he hears after you call him and the last three answers. When you ask about reminders, shopping or this phone, he sends that too. Never faces or sound.",
        color = Off, fontSize = 15.sp,
    )
    if (computer == null) {
        Field("8-digit code", code, KeyboardType.Number) { code = it.filter(Char::isDigit).take(8) }
        Field("Address (only if Milo can't find it)", address, KeyboardType.Uri) { address = it.trim().take(60) }
        FilledButton(if (busy) "Connecting…" else "Connect", on = code.length == 8 && !busy) {
            busy = true; note = ""
            scope.launch { try { note = onPair(code, address).text; code = "" } finally { busy = false } }
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Action(if (busy) "Testing…" else "Test") {
            if (!busy) { busy = true; scope.launch { try { note = if (onTest()) "It is working." else "No answer from the home computer." } finally { busy = false } } }
        }
        Action("Disconnect") { note = ""; onForget() }
    }
    if (note.isNotEmpty()) Text(note, color = Light, fontSize = 15.sp)
}

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType, onChange: (String) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(label, color = Off, fontSize = 14.sp)
    BasicTextField(
        value, onChange, singleLine = true, textStyle = TextStyle(color = Light, fontSize = 20.sp), cursorBrush = SolidColor(Cyan),
        keyboardOptions = KeyboardOptions(keyboardType = keyboard, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).padding(horizontal = 16.dp, vertical = 14.dp).semantics { contentDescription = label },
    )
}

/** Asks for the PIN, or creates one the first time. */
@Composable
fun PinScreen(vault: Vault, onOpen: () -> Unit, onLeave: () -> Unit) {
    if (!vault.hasPin) {
        NewPin("Create a PIN", onCreate = { vault.create(it); onOpen() }, onLeave = onLeave)
        return
    }
    var error by remember { mutableStateOf("") }
    var waiting by remember { mutableLongStateOf(vault.waiting) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(waiting > 0) { while (waiting > 0) { delay(500); waiting = vault.waiting }; error = "" }
    Keyboard(
        "Enter your PIN", if (waiting > 0) "Too many tries. Wait ${(waiting + 999) / 1000} s" else error, locked = waiting > 0, onLeave = onLeave,
    ) { pin ->
        scope.launch {
            if (withContext(Dispatchers.Default) { vault.open(pin) }) onOpen()
            else { error = "That is not the PIN"; waiting = vault.waiting }
        }
    }
}

@Composable
private fun NewPin(title: String, onCreate: (String) -> Unit, onLeave: () -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf("It protects the family list and these settings") }
    Keyboard(if (first == null) title else "Enter it again", error, locked = false, onLeave = onLeave) { pin ->
        when (first) {
            null -> { first = pin; error = "To make sure it is right" }
            pin -> onCreate(pin)
            else -> { first = null; error = "They did not match. Start over" }
        }
    }
}

@Composable
private fun Keyboard(title: String, note: String, locked: Boolean, onLeave: () -> Unit, onComplete: (String) -> Unit) {
    var digits by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().background(Color.Black).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Text(title, color = Light, fontSize = 26.sp)
        Text(note, color = Off, fontSize = 15.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).heightIn(min = 24.dp))
        Row(Modifier.padding(vertical = 28.dp).semantics { contentDescription = "${digits.length} of 4 digits" }, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            repeat(4) { Box(Modifier.size(16.dp).background(if (it < digits.length) Cyan else Color(0xFF26343A), CircleShape)) }
        }
        for (line in listOf("123", "456", "789", "←0")) Row(Modifier.padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            for (t in line) Box(
                Modifier.size(72.dp).clip(CircleShape).background(Card).clickable(enabled = !locked, role = Role.Button, onClickLabel = if (t == '←') "Erase" else null) {
                    if (t == '←') digits = digits.dropLast(1)
                    else if (digits.length < 4) {
                        digits += t
                        if (digits.length == 4) { val pin = digits; digits = ""; onComplete(pin) }
                    }
                },
                contentAlignment = Alignment.Center,
            ) { Text(t.toString(), color = if (locked) Off else Light, fontSize = 26.sp) }
            if (line.length == 2) Box(Modifier.size(72.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onLeave), contentAlignment = Alignment.Center) { Text("Cancel", color = Off, fontSize = 15.sp) }
        }
    }
}

@Composable
internal fun Sheet(title: String, leave: String, onLeave: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 36.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Light, fontSize = 30.sp, modifier = Modifier.weight(1f))
            Box(Modifier.clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = onLeave).heightIn(min = 48.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) { Text(leave, color = Cyan, fontSize = 17.sp) }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun Title(text: String) = Text(text, color = Light, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))

@Composable
internal fun FilledButton(text: String, on: Boolean = true, onClick: () -> Unit) = Box(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(if (on) Cyan else Color(0xFF26343A))
        .clickable(enabled = on, role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp),
    contentAlignment = Alignment.Center,
) { Text(text, color = if (on) Color.Black else Off, fontSize = 18.sp, fontWeight = FontWeight.Medium) }

@Composable
internal fun Action(text: String, color: Color = Light, onClick: () -> Unit) = Box(
    Modifier.clip(RoundedCornerShape(24.dp)).border(1.dp, Color(0xFF34454C), RoundedCornerShape(24.dp))
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 18.dp),
    contentAlignment = Alignment.Center,
) { Text(text, color = color, fontSize = 16.sp) }
