package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.data.local.CardEntity
import com.example.data.local.DeckWithEntries
import com.example.domain.CardIntelligence
import com.example.ui.viewmodel.DeckDetailViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hoisted above the analytics tab so a deck edit does not discard the baseline. */
internal class DeckIntelligenceTrialState {
    var report by mutableStateOf<CardIntelligence.TrialReport?>(null)
    var previous by mutableStateOf<CardIntelligence.TrialReport?>(null)
    var reportDeck by mutableStateOf<DeckWithEntries?>(null)
}

@Composable
internal fun DeckIntelligencePanel(
    deck: DeckWithEntries, viewModel: DeckDetailViewModel, trials: DeckIntelligenceTrialState, onInspect: (CardEntity) -> Unit
) {
    val scope = rememberCoroutineScope()
    val targets = remember(deck) { deck.mainboardEntries.map { it.card }.distinctBy { it.oracleId.ifBlank { it.id } }.sortedBy { it.name } }
    var selectedId by remember(deck.deck.id) { mutableStateOf<String?>(null) }
    val target = targets.firstOrNull { it.id == selectedId } ?: targets.firstOrNull()
    var role by remember { mutableStateOf<CardIntelligence.Role?>(null) }
    var maxMana by remember { mutableStateOf<Double?>(null) }
    var ownedOnly by remember { mutableStateOf(false) }
    var suggestions by remember(deck, target, role, maxMana, ownedOnly) { mutableStateOf<List<CardIntelligence.Suggestion>?>(null) }
    var combos by remember(deck) { mutableStateOf<List<CardIntelligence.ComboMatch>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun runAnalysis(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Analysis could not be completed. Try again." }
            finally { busy = false }
        }
    }

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Deck Intelligence", style = MaterialTheme.typography.titleMedium)
            Text("Offline role detection, candidate cards and sample draws. Rule-text matches are approximate; check the card text and format.", style = MaterialTheme.typography.bodySmall)
            Text("Smart Swap & role search", style = MaterialTheme.typography.titleSmall)
            if (target == null) Text("Add a mainboard card to begin.")
            else {
                Choice("Reference: ${target.name}", targets, { it.name }, { selectedId = it.id }, !busy)
                Choice(role?.label ?: "Match the reference card", listOf<CardIntelligence.Role?>(null) + CardIntelligence.Role.entries,
                    { it?.label ?: "Match the reference card" }, { role = it }, !busy)
                Choice(maxMana?.let { "Mana value ≤ ${it.toInt()}" } ?: "Any mana value", listOf<Double?>(null, 1.0, 2.0, 3.0, 4.0, 6.0),
                    { it?.let { n -> n.toInt().toString() } ?: "Any mana value" }, { maxMana = it }, !busy)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = ownedOnly, onCheckedChange = { ownedOnly = it }, enabled = !busy)
                    Text("Only cards in saved collections")
                }
                Button(onClick = { runAnalysis { suggestions = viewModel.findAlternatives(deck, target, ownedOnly, role, maxMana) } }, enabled = !busy) {
                    Text("Find candidates")
                }
                suggestions?.let { results ->
                    if (results.isEmpty()) Text("No matching verified candidates. Check format, commander, selected role or ownership.")
                    results.forEach { result ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(result.card.name, style = MaterialTheme.typography.titleSmall)
                            Text("${result.matchingRoles.joinToString { it.label }} · MV ${result.card.cmc} · owned in one list: ${result.ownedCopies}", style = MaterialTheme.typography.bodySmall)
                            Text(result.evidence, style = MaterialTheme.typography.bodySmall, maxLines = 4)
                            OutlinedButton(onClick = { onInspect(result.card) }) { Text("Inspect card") }
                        }
                    }
                }
            }

            Text("Combo finder", style = MaterialTheme.typography.titleSmall)
            Text("Curated starting patterns and missing pieces; prerequisites and legality still need checking.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { runAnalysis { combos = viewModel.findCombos(deck) } }, enabled = !busy) { Text("Check known combos") }
            combos?.let { results ->
                if (results.isEmpty()) Text("None of the current curated patterns match this deck.")
                results.forEach { match ->
                    Text(match.combo.name, style = MaterialTheme.typography.titleSmall)
                    Text(match.combo.cards.joinToString(" + "), style = MaterialTheme.typography.bodySmall)
                    Text(if (match.missing.isEmpty()) "All listed pieces present" else "Missing: ${match.missing.joinToString()}", style = MaterialTheme.typography.bodySmall)
                    if (match.ownedMissing.isNotEmpty()) Text("In saved collections: ${match.ownedMissing.joinToString()}", style = MaterialTheme.typography.bodySmall)
                    Text(match.combo.requirement, style = MaterialTheme.typography.bodySmall)
                }
            }

            Text("Mass playtesting", style = MaterialTheme.typography.titleSmall)
            Text("1,000 random opening draws. No spell resolution, mulligans or gameplay; comparisons use a fixed seed.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = {
                runAnalysis {
                    val next = withContext(Dispatchers.Default) { CardIntelligence.sampleDraws(deck) }
                    if (next == null) message = "Use a resolved mainboard with 10–1,000 cards."
                    else {
                        if (trials.reportDeck != deck) trials.previous = trials.report
                        trials.report = next
                        trials.reportDeck = deck
                    }
                }
            }, enabled = !busy) { Text("Run 1,000 draws") }
            trials.report?.let { result ->
                if (trials.reportDeck != deck) Text("Deck changed. Run again to compare.")
                TrialRow("2–4 lands in opening hand", result.openingTwoToFour, result.trials, trials.previous?.openingTwoToFour)
                TrialRow("3+ lands by turn 3 (play)", result.turn3Play, result.trials, trials.previous?.turn3Play)
                TrialRow("3+ lands by turn 3 (draw)", result.turn3Draw, result.trials, trials.previous?.turn3Draw)
                TrialRow("Ramp candidate in opening hand", result.openingRamp, result.trials, trials.previous?.openingRamp)
            }
            if (busy) Text("Analyzing…")
            message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun TrialRow(label: String, count: Int, trials: Int, earlier: Int?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        val delta = earlier?.let { " (%+.1f pp)".format(100.0 * (count - it) / trials) }.orEmpty()
        Text("${"%.1f".format(100.0 * count / trials)}%$delta", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun <T> Choice(label: String, options: List<T>, display: (T) -> String, choose: (T) -> Unit, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    Column {
        OutlinedButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(label, maxLines = 2)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(display(option)) }, onClick = { choose(option); open = false })
            }
        }
    }
}
