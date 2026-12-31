package io.github.hebertporto.milo

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hebertporto.milo.conversation.DayOff
import io.github.hebertporto.milo.conversation.RoutineStep
import io.github.hebertporto.milo.conversation.Routine
import io.github.hebertporto.milo.faces.Person
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle as DateStyle
import java.util.Locale

private val TIME = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.US)

@OptIn(ExperimentalLayoutApi::class)
/** The home's routines, the days without school and the time Milo wakes up. */
@Composable
fun RoutinesScreen(
    routines: List<Routine>,
    dayOff: DayOff?,
    today: LocalDate,
    wakes: LocalTime,
    sleeps: LocalTime,
    people: List<Person>,
    onTest: (Person) -> Unit,
    onEdit: (Routine?) -> Unit,
    onChangeDayOff: (DayOff?) -> Unit,
    onChangeSleep: (LocalTime, LocalTime) -> Unit,
    onLeave: () -> Unit,
) = Sheet("Routines", "Back", onLeave) {
    if (routines.isEmpty()) Text("A routine is a short list of steps before leaving home. Milo says one step at a time and cheers when it is done.", color = Off, fontSize = 15.sp)
    for (r in routines) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(r.name, color = Light, fontSize = 19.sp)
        Text("${r.onlyOn?.format(DAY) ?: days(r.days)} · ${r.starts.format(TIME)}${r.exits?.let { " to ${it.format(TIME)}" } ?: " on"}", color = Off, fontSize = 15.sp)
        Text(r.steps.joinToString(" · ") { it.text }, color = Off, fontSize = 15.sp)
        Action("Edit") { onEdit(r) }
    }
    FilledButton("Add a routine") { onEdit(null) }

    if (people.isNotEmpty()) {
        Section("Quick test")
        Text("Three small tasks for one person, the next morning Milo sees them. Who is it for?", color = Off, fontSize = 15.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { people.forEach { p -> Action(p.name) { onTest(p) } } }
    }

    Section("Days off")
    val active = dayOff?.takeIf { it.back > today }
    if (active == null) {
        Text("On a day off, Milo skips the routines.", color = Off, fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("Today") { onChangeDayOff(DayOff(today, today.plusDays(1))) }
            Action("Tomorrow") { onChangeDayOff(DayOff(today.plusDays(1), today.plusDays(2))) }
        }
    } else {
        Text("Off from ${active.from.format(DAY)}. Routines are back on:", color = Light, fontSize = 16.sp)
        Setting(active.back.format(DAY), "one day", less = { if (active.back > active.from.plusDays(1)) onChangeDayOff(active.copy(back = active.back.minusDays(1))) }, more = { onChangeDayOff(active.copy(back = active.back.plusDays(1))) })
        Action("Cancel the days off") { onChangeDayOff(null) }
    }

    Section("Milo's sleep")
    Text("Asleep, he does not start conversations. A tap still wakes him, and a routine wakes him earlier.", color = Off, fontSize = 15.sp)
    Schedule("Wakes up", wakes, step = 10) { onChangeSleep(it, sleeps) }
    Schedule("Goes to sleep", sleeps, step = 10) { onChangeSleep(wakes, it) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RoutineScreen(original: Routine?, people: List<Person>, onSave: (Routine) -> Unit, onErase: () -> Unit, onLeave: () -> Unit) {
    var r by remember { mutableStateOf(original ?: Routine(null, "", emptyList())) }
    var newOne by remember { mutableStateOf("") }
    var erasing by remember { mutableStateOf(false) }
    fun append(t: String) {
        // Two steps with the same text would be the same step.
        if (t.isNotBlank() && r.steps.none { it.text.equals(t.trim(), ignoreCase = true) }) r = r.copy(steps = r.steps + RoutineStep(t.trim()))
    }
    Sheet(if (original == null) "New routine" else "Edit routine", "Cancel", onLeave) {
        Section("Who")
        if (people.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            people.forEach { p -> Button(p.name, p.id == r.person) { r = r.copy(person = p.id, name = p.name) } }
        } else Field(r.name, "Name", limit = 24) { r = r.copy(name = it) }
        Text(
            if (r.person != null) "Milo starts when he sees this face." else "Without a registered face, it starts by voice, by touch, or at the time you pick below.",
            color = Off, fontSize = 15.sp,
        )

        Section("Days")
        if (r.onlyOn != null) Text("Only on ${r.onlyOn!!.format(DAY)}", color = Light, fontSize = 17.sp)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DayOfWeek.entries.forEach { d -> Button(d.getDisplayName(DateStyle.SHORT, Locale.US), d in r.days) { r = r.copy(days = if (d in r.days) r.days - d else r.days + d) } }
        }

        Section("Time")
        Schedule("Milo pays attention from", r.starts) { r = r.copy(starts = it) }
        if (r.exits == null) { Text("No set time to leave: it lasts all day.", color = Off, fontSize = 15.sp); Action("Set a time to leave") { r = r.copy(exits = r.starts.plusHours(1)) } }
        else { Schedule("Leaves home at", r.exits!!) { r = r.copy(exits = it) }; Action("No set time") { r = r.copy(exits = null) } }
        if (r.calls == null) Action("Call out if it has not started") { r = r.copy(calls = r.starts.plusMinutes(10)) }
        else {
            Schedule("Not started yet? Calls out at", r.calls!!) { r = r.copy(calls = it) }
            Action("Do not call out") { r = r.copy(calls = null) }
        }

        Section("Steps")
        Text("Short works best: “Eat breakfast”. Milo says them in this order.", color = Off, fontSize = 15.sp)
        r.steps.forEachIndexed { i, p ->
            fun change(newItems: List<RoutineStep>) { r = r.copy(steps = newItems) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${i + 1}. ${p.text}", color = Light, fontSize = 18.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button("Tell a parent", p.check) { change(r.steps.map { if (it == p) p.copy(check = !p.check) else it }) }
                    if (i > 0) Button("Move up", false) { change(r.steps.toMutableList().apply { removeAt(i); add(i - 1, p) }) }
                    Button("Remove", false) { change(r.steps - p) }
                }
                if (p.check) Text("Milo only asks if it is already done. If the answer is unsure, he says to ask a grown-up. Then he tells the first parent or adult he sees.", color = Off, fontSize = 14.sp)
            }
        }
        Field(newOne, "New step", limit = 60, onComplete = { append(newOne); newOne = "" }) { newOne = it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (newOne.isNotBlank()) Button("Add “${newOne.trim()}”", true) { append(newOne); newOne = "" }
            else SUGGESTIONS.filter { s -> r.steps.none { it.text == s } }.forEach { s -> Button("+ $s", false) { append(s) } }
        }

        // What is typed and has not become a step yet counts too.
        val ready = r.copy(name = r.name.trim(), steps = if (newOne.isBlank()) r.steps else r.steps + RoutineStep(newOne.trim()))
        val missing = when {
            ready.name.isEmpty() -> "Choose who this is for."
            ready.onlyOn == null && ready.days.isEmpty() -> "Choose at least one day."
            ready.steps.isEmpty() -> "Add at least one step."
            ready.exits?.let { it <= ready.starts } == true -> "Leaving has to be after the start."
            ready.calls?.let { it < ready.starts || (ready.exits != null && it >= ready.exits!!) } == true -> "The call has to be between the start and leaving."
            else -> null
        }
        if (missing != null) Text(missing, color = Amber, fontSize = 15.sp)
        FilledButton("Save", on = missing == null) { onSave(ready) }
        if (original != null) {
            if (!erasing) Action("Delete this routine") { erasing = true }
            else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Action("Delete", Red, onErase); Action("Keep") { erasing = false } }
        }
    }
}

/** Three short tasks to try out, on the next morning Milo wakes up. */
fun morningTest(p: Person, now: LocalDateTime, wakes: LocalTime) = Routine(
    p.id, p.name, listOf("Drink a glass of water", "Open the kitchen blinds", "Check if we have milk").map { RoutineStep(it) },
    starts = wakes, exits = null, onlyOn = if (now.toLocalTime() < wakes) now.toLocalDate() else now.toLocalDate().plusDays(1), id = "test",
)

private val SUGGESTIONS = listOf("Get dressed", "Eat breakfast", "Brush your teeth", "Pack your backpack", "Pack your lunch", "Put on your shoes")

private fun days(d: Set<DayOfWeek>): String {
    val useful = DayOfWeek.entries.take(5).toSet()
    return when (d) {
        useful -> "Monday to Friday"
        DayOfWeek.entries.toSet() -> "Every day"
        else -> d.sorted().joinToString(", ") { it.getDisplayName(DateStyle.SHORT, Locale.US) }
    }
}

@Composable
private fun Section(text: String) = Text(text, color = Light, fontSize = 20.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 14.dp))

@Composable
private fun Schedule(text: String, clockTime: LocalTime, step: Long = 5, onChange: (LocalTime) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(text, color = Off, fontSize = 15.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        Action("−1 h") { onChange(clockTime.minusHours(1)) }
        Setting(clockTime.format(TIME), "$step minutes", { onChange(clockTime.minusMinutes(step)) }, { onChange(clockTime.plusMinutes(step)) }, Modifier.weight(1f))
        Action("+1 h") { onChange(clockTime.plusHours(1)) }
    }
}

@Composable
private fun Setting(value: String, howMuch: String, less: () -> Unit, more: () -> Unit, modifier: Modifier = Modifier) =
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.semantics { contentDescription = "Less $howMuch" }) { Action("−", onClick = less) }
        Text(value, color = Light, fontSize = 18.sp, maxLines = 1)
        Box(Modifier.semantics { contentDescription = "More $howMuch" }) { Action("+", onClick = more) }
    }

@Composable
private fun Field(value: String, name: String, limit: Int, onComplete: () -> Unit = {}, onChange: (String) -> Unit) = BasicTextField(
    value, { onChange(it.take(limit)) }, singleLine = true,
    textStyle = TextStyle(color = Light, fontSize = 20.sp), cursorBrush = SolidColor(Cyan),
    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
    keyboardActions = KeyboardActions(onDone = { onComplete() }),
    modifier = Modifier.fillMaxWidth().semantics { contentDescription = name },
    decorationBox = { field ->
        Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Card).border(1.dp, Color(0xFF34454C), RoundedCornerShape(16.dp)).padding(16.dp)) {
            if (value.isEmpty()) Text(name, color = Off, fontSize = 20.sp)
            field()
        }
    },
)
