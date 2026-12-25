package org.jellyfin.androidtv.ultiarr

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val COLUMNS = 7
private const val DAYS_AHEAD = 90
private val STUCK_COLOR = Color(0xFFD9822B)

/** What comes out when, and what is being downloaded right now. */
class CalendarFragment : Fragment() {
	private val memory = CalendarMemory()

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = JellyfinTheme.colorScheme.onBackground)) {
			Column(Modifier.fillMaxSize()) {
				MainToolbar(MainToolbarActiveButton.Calendar)
				WithUltiarr { CalendarScreen(it, memory) }
			}
		}
	}
}

/** What was on the page, so coming back from a title finds it as it was left. */
private class CalendarMemory {
	var days by mutableStateOf<List<Pair<String, List<Release>>>?>(null)
	val grid = LazyGridState()
	/** The card the remote is on; null while it is on the tabs. */
	var focus by mutableStateOf<String?>(null)
}

@Composable
private fun CalendarScreen(client: UltiarrClient, memory: CalendarMemory) {
	var downloads by rememberSaveable { mutableStateOf(false) }
	val tabFocus = remember { FocusRequester() }
	val cardFocus = remember { FocusRequester() }
	val active = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)

	Column(Modifier.fillMaxSize()) {
		Row(
			horizontalArrangement = Arrangement.spacedBy(8.dp),
			modifier = Modifier.padding(start = EDGE, end = EDGE, top = 4.dp, bottom = 10.dp).onFocusChanged { if (it.hasFocus) memory.focus = null }.focusGroup(),
		) {
			Button(
				onClick = { downloads = false },
				colors = if (!downloads) active else ButtonDefaults.colors(),
				modifier = if (!downloads) Modifier.focusRequester(tabFocus) else Modifier,
			) { Text("Coming up", fontWeight = FontWeight.Bold) }
			Button(
				onClick = { downloads = true },
				colors = if (downloads) active else ButtonDefaults.colors(),
				modifier = if (downloads) Modifier.focusRequester(tabFocus) else Modifier,
			) { Text("Downloads", fontWeight = FontWeight.Bold) }
		}
		if (downloads) Downloads(client) else ComingUp(client, memory, tabFocus, cardFocus)
	}
	LaunchedEffect(Unit) { if (downloads || memory.focus == null || !cardFocus.focusSoon()) tabFocus.focusSoon() }
}

/** The episodes of one series on one day, or one film. */
private data class Release(val first: CalendarEntry, val count: Int, val lastEpisode: Int, val states: Set<String>) {
	val key get() = "${first.date}-${first.mediaId}-${first.season}"
	val line: String
		get() = when {
			first.season <= 0 -> "Film"
			count > 1 -> "S%02dE%02d–E%02d".format(Locale.US, first.season, first.episode, lastEpisode)
			else -> listOfNotNull("S%02dE%02d".format(Locale.US, first.season, first.episode), first.episodeTitle).joinToString("  ")
		}
}

private fun dayName(date: String): String {
	val day = parseDate(date) ?: return date
	return when (day) {
		LocalDate.now() -> "Today"
		LocalDate.now().plusDays(1) -> "Tomorrow"
		LocalDate.now().minusDays(1) -> "Yesterday"
		else -> day.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.US))
	}
}

private fun byDay(entries: List<CalendarEntry>): List<Pair<String, List<Release>>> {
	val today = LocalDate.now()
	fun releases(list: List<CalendarEntry>) = list.groupBy { Triple(it.date, it.mediaId, it.season) }.values.map { eps ->
		val sorted = eps.sortedBy { it.episode }
		Release(sorted.first(), sorted.size, sorted.last().episode, sorted.map { it.state }.toSet())
	}
	val dated = entries.mapNotNull { e -> parseDate(e.date)?.let { it to e } }
	// Few titles come out on one day, so days share a section and each card says which day it is.
	val coming = dated.filter { !it.first.isBefore(today) }.sortedBy { it.first }.groupBy(
		{ (day, _) ->
			if (day.isBefore(today.plusDays(7))) "Next 7 days"
			else day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "MMMM" else "MMMM yyyy", Locale.US))
		},
		{ it.second },
	).map { (name, list) -> name to releases(list) }
	val past = dated.filter { it.first.isBefore(today) }.sortedByDescending { it.first }.map { it.second }
	return coming + if (past.isEmpty()) emptyList() else listOf("The past week" to releases(past))
}

@Composable
private fun ComingUp(client: UltiarrClient, memory: CalendarMemory, tabFocus: FocusRequester, cardFocus: FocusRequester) {
	val navigation = koinInject<NavigationRepository>()
	val scope = rememberCoroutineScope()
	val grid = memory.grid
	var error by remember { mutableStateOf<String?>(null) }
	var tries by remember { mutableStateOf(0) }

	LaunchedEffect(client, tries) {
		try {
			memory.days = byDay(client.calendar(DAYS_AHEAD))
		} catch (e: UltiarrException) {
			error = e.message
		}
	}
	val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
	BackHandler(enabled = scrolled) {
		scope.launch {
			grid.scrollToItem(0)
			tabFocus.focusSoon()
		}
	}

	val list = memory.days
	when {
		error != null && list == null -> Centered {
			Trouble(error.orEmpty()) {
				error = null
				tries++
				scope.launch { tabFocus.focusSoon() }
			}
		}
		list == null -> Centered { Spinner() }
		list.isEmpty() -> Centered { Text("Nothing is planned in the next three months.", color = JellyfinTheme.colorScheme.listCaption) }
		else -> LazyVerticalGrid(
			columns = GridCells.Fixed(COLUMNS),
			state = grid,
			contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 4.dp, bottom = 40.dp),
			horizontalArrangement = Arrangement.spacedBy(14.dp),
			verticalArrangement = Arrangement.spacedBy(14.dp),
			modifier = Modifier.fillMaxSize(),
		) {
			for ((day, releases) in list) {
				item(key = day, span = { GridItemSpan(maxLineSpan) }) {
					Text(day, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
				}
				items(releases.size, key = { "$day-${releases[it].key}" }) { index ->
					val release = releases[index]
					ReleaseCard(
						release, onClick = { if (release.first.imdb != null) navigation.navigate(TitleFragment.of(release.first)) },
						modifier = (if (release.key == memory.focus) Modifier.focusRequester(cardFocus) else Modifier).onFocusChanged { if (it.hasFocus) memory.focus = release.key },
					)
				}
			}
		}
	}
}

@Composable
private fun ReleaseCard(release: Release, onClick: () -> Unit, modifier: Modifier = Modifier) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	val shape = RoundedCornerShape(8.dp)
	val chip = when {
		release.states == setOf("available") -> "In library" to OWNED_COLOR
		"downloading" in release.states -> "Downloading" to ACCENT_COLOR
		"wanted" in release.states || (release.first.tracked && "unaired" in release.states) -> "On your list" to ACCENT_COLOR
		else -> null
	}

	Column(
		modifier = modifier
			.zIndex(if (focused) 1f else 0f)
			.scale(if (focused) 1.07f else 1f)
			.clickable(interactionSource = interaction, indication = null, onClick = onClick),
	) {
		Box(
			Modifier
				.fillMaxWidth()
				.aspectRatio(2f / 3f)
				.clip(shape)
				.background(JellyfinTheme.colorScheme.surface)
				.border(3.dp, if (focused) Color.White else Color.Transparent, shape),
		) {
			if (release.first.poster != null) Poster(release.first.poster)
			else Text(release.first.title, modifier = Modifier.align(Alignment.Center).padding(8.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
			Chip(dayName(release.first.date), Color.White, Color.Black, Modifier.align(Alignment.TopStart).padding(6.dp))
			if (chip != null) Chip(chip.first, chip.second, Color.White, Modifier.align(Alignment.BottomStart).padding(6.dp))
		}
		Text(release.first.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
		Text(release.line, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = JellyfinTheme.colorScheme.listCaption)
	}
}

private data class Work(val searching: List<JobEntry>, val running: List<DownloadEntry>, val done: List<DownloadEntry>)

@Composable
private fun Downloads(client: UltiarrClient) {
	var work by remember { mutableStateOf<Work?>(null) }
	var error by remember { mutableStateOf<String?>(null) }
	val lifecycle = LocalLifecycleOwner.current.lifecycle

	// Kept fresh only while this page is on screen.
	LaunchedEffect(client) {
		lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
			while (true) {
				try {
					val all = client.downloads()
					val running = all.filter { it.state in setOf("checking", "downloading", "stalled", "paused", "importing") }
					val busy = running.map { it.mediaTitle }.toSet()
					work = Work(
						searching = client.jobs().filter { it.state in setOf("active", "needs_choice", "needs_approval") && it.title !in busy },
						running = running,
						// Failed attempts are left out: ultiarr looks for another copy by itself.
						done = all.filter { it.state in setOf("imported", "seeding") },
					)
					error = null
				} catch (e: UltiarrException) {
					error = e.message
				}
				delay(3000)
			}
		}
	}

	val w = work
	when {
		w == null && error != null -> Centered { Text(error.orEmpty(), color = RATING_COLOR) }
		w == null -> Centered { Spinner() }
		w.running.isEmpty() && w.searching.isEmpty() && w.done.isEmpty() ->
			Centered { Text("Nothing is being downloaded.", color = JellyfinTheme.colorScheme.listCaption) }
		else -> LazyColumn(
			contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 4.dp, bottom = 40.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp),
			modifier = Modifier.fillMaxSize(),
		) {
			if (w.running.isNotEmpty()) {
				item(key = "h-running") { SectionTitle("Downloading") }
				items(w.running, key = { "d${it.id}" }) { DownloadRow(it) }
			}
			if (w.searching.isNotEmpty()) {
				item(key = "h-searching") { SectionTitle("Waiting for a copy") }
				items(w.searching, key = { "j${it.id}" }) { job ->
					WorkRow(
						title = listOf(job.title, job.scope).filter { it.isNotBlank() && it != "Movie" }.joinToString("  ·  "),
						right = if (job.state == "active") "" else "Needs your answer in ultiarr",
						caption = job.message,
					)
				}
			}
			if (w.done.isNotEmpty()) {
				item(key = "h-done") { SectionTitle("Added in the last day") }
				items(w.done, key = { "f${it.id}" }) { d ->
					WorkRow(title = listOf(d.mediaTitle, d.covers).filter { it.isNotBlank() && it != "Movie" }.joinToString("  ·  "), right = "In your library", caption = sizeText(d.size))
				}
			}
		}
	}
}

@Composable
private fun SectionTitle(text: String) = Text(text, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun DownloadRow(d: DownloadEntry) = WorkRow(
	title = listOf(d.mediaTitle, d.covers).filter { it.isNotBlank() && it != "Movie" }.joinToString("  ·  "),
	right = when (d.state) {
		"downloading" -> "${(d.progress * 100).toInt()}%"
		"checking" -> "Checking the files"
		"importing" -> "Moving into the library"
		"stalled" -> "Waiting for people to share it"
		else -> "Paused"
	},
	caption = listOfNotNull(
		sizeText(d.size),
		d.speed.takeIf { it > 0 }?.let { "${sizeText(it)}/s" },
		d.eta?.takeIf { it > 0 && it < 8640000 }?.let { "${timeText(it)} left" },
	).joinToString("  ·  "),
	progress = d.progress.toFloat(),
	color = if (d.state == "stalled") STUCK_COLOR else ACCENT_COLOR,
)

/** Rows can hold the focus so a long list scrolls with the remote; pressing them does nothing. */
@Composable
private fun WorkRow(title: String, right: String, caption: String, progress: Float? = null, color: Color = ACCENT_COLOR) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	val shape = RoundedCornerShape(10.dp)
	Column(
		verticalArrangement = Arrangement.spacedBy(5.dp),
		modifier = Modifier
			.fillMaxWidth()
			.background(JellyfinTheme.colorScheme.surface, shape)
			.border(2.dp, if (focused) Color.White else Color.Transparent, shape)
			.clickable(interactionSource = interaction, indication = null, onClick = {})
			.padding(horizontal = 16.dp, vertical = 10.dp),
	) {
		Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
			Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
			if (right.isNotEmpty()) Text(right, fontSize = 13.sp)
		}
		if (progress != null) Box(Modifier.fillMaxWidth().height(5.dp).background(Color(0x33FFFFFF), RoundedCornerShape(50))) {
			Box(Modifier.fillMaxWidth(progress.coerceIn(0f, 1f)).fillMaxHeight().background(color, RoundedCornerShape(50)))
		}
		if (caption.isNotBlank()) Text(caption, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = JellyfinTheme.colorScheme.listCaption)
	}
}

private fun sizeText(bytes: Double): String = when {
	bytes >= 1024.0 * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
	bytes >= 1024.0 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
	else -> String.format(Locale.US, "%.0f KB", bytes / 1024)
}

private fun timeText(seconds: Double): String {
	val minutes = (seconds / 60).toInt()
	return when {
		minutes < 1 -> "less than a minute"
		minutes < 60 -> "$minutes min"
		minutes < 48 * 60 -> "${minutes / 60} h ${minutes % 60} min"
		else -> "${minutes / 1440} days"
	}
}
