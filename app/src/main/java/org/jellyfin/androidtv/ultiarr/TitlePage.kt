package org.jellyfin.androidtv.ultiarr

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.navigation.Destination
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.navigation.fragmentDestination
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One season of a series that is already known, when the page is about adding just that season. */
data class SeasonChoice(val ref: String, val season: Int, val date: String?, val listed: Boolean, val downloading: Boolean, val out: Boolean, val name: String? = null, val episodes: List<Int> = emptyList()) {
	val label get() = name ?: "Season $season"
}

/** A title that is not on Jellyfin, opened from a row or the calendar. */
class TitleFragment : Fragment() {
	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		val navigation = koinInject<NavigationRepository>()
		val args = requireArguments()
		val item = remember {
			DiscoverItem(
				id = args.getString(ID) ?: args.getString(IMDB).orEmpty(),
				imdb = args.getString(IMDB).orEmpty(),
				kind = args.getString(KIND) ?: "movie",
				title = args.getString(TITLE).orEmpty(),
				year = args.getInt(YEAR).takeIf { it > 0 },
				poster = args.getString(POSTER),
				original = args.getString(ORIGINAL),
				format = args.getString(FORMAT),
				because = args.getString(BECAUSE),
				why = args.getString(WHY),
			)
		}
		val season = remember {
			args.getString(REF)?.let { ref ->
				SeasonChoice(ref, args.getInt(SEASON), args.getString(DATE), args.getBoolean(LISTED), args.getBoolean(DOWNLOADING), args.getBoolean(OUT), args.getString(PART), args.getIntArray(EPISODES)?.toList().orEmpty())
			}
		}
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) {
			WithUltiarr { client ->
				TitlePage(item, client, onClose = { navigation.goBack() }, season = season, upcoming = args.getBoolean(UPCOMING), releaseDate = args.getString(DATE))
			}
		}
	}

	companion object {
		private const val IMDB = "imdb"
		private const val ID = "id"
		private const val ORIGINAL = "original"
		private const val FORMAT = "format"
		private const val BECAUSE = "because"
		private const val WHY = "why"
		private const val KIND = "kind"
		private const val TITLE = "title"
		private const val YEAR = "year"
		private const val POSTER = "poster"
		private const val UPCOMING = "upcoming"
		private const val DATE = "date"
		private const val REF = "ref"
		private const val SEASON = "season"
		private const val LISTED = "listed"
		private const val DOWNLOADING = "downloading"
		private const val OUT = "out"
		private const val PART = "part"
		private const val EPISODES = "episodes"

		fun of(item: RelatedTitle): Destination.Fragment = fragmentDestination<TitleFragment> {
			putString(IMDB, item.imdb)
			putString(KIND, item.kind)
			putString(TITLE, item.title)
			putInt(YEAR, item.year ?: 0)
			putString(POSTER, item.poster)
			putBoolean(UPCOMING, item.upcoming)
			putString(DATE, item.released)
		}

		fun of(item: DiscoverItem): Destination.Fragment = fragmentDestination<TitleFragment> {
			putString(ID, item.id)
			putString(IMDB, item.imdb)
			putString(KIND, item.kind)
			putString(TITLE, item.title)
			putString(ORIGINAL, item.original)
			putString(FORMAT, item.format)
			putInt(YEAR, item.year ?: 0)
			putString(POSTER, item.poster)
			putString(BECAUSE, item.because)
			putString(WHY, item.why)
		}

		fun of(entry: CalendarEntry): Destination.Fragment = fragmentDestination<TitleFragment> {
			putString(IMDB, entry.imdb)
			// The details of anime are looked up like any other series here, as the calendar has no MyAnimeList number.
			putString(KIND, if (entry.season > 0) "show" else "movie")
			putString(TITLE, entry.title)
			putString(POSTER, entry.poster)
		}

		fun of(show: MissingSeasons, season: MissingSeason, name: String? = null, episodes: IntRange? = null): Destination.Fragment = fragmentDestination<TitleFragment> {
			putString(PART, name)
			putIntArray(EPISODES, episodes?.toList()?.toIntArray())
			putString(IMDB, show.imdb)
			putString(KIND, "show")
			putString(TITLE, show.title)
			putString(POSTER, show.poster)
			putString(REF, show.ref)
			putInt(SEASON, season.season)
			putString(DATE, season.date)
			putBoolean(LISTED, season.listed)
			putBoolean(DOWNLOADING, season.downloading)
			putBoolean(OUT, season.state == "out" || season.state == "airing")
		}
	}
}

/** One title on a page of its own: what it is about, who made it, its trailer, and the button that adds it. */
@Composable
internal fun TitlePage(
	item: DiscoverItem,
	client: UltiarrClient,
	onClose: () -> Unit,
	onAdded: (mediaId: Int) -> Unit = {},
	season: SeasonChoice? = null,
	upcoming: Boolean = false,
	releaseDate: String? = null,
) {
	// Adding goes on when the page is closed right after the press.
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	val context = LocalContext.current
	val open = remember { booleanArrayOf(true) }
	DisposableEffect(Unit) { onDispose { open[0] = false } }
	val primary = remember { FocusRequester() }
	var busy by remember { mutableStateOf(false) }
	var message by remember { mutableStateOf<String?>(null) }
	var failed by remember { mutableStateOf(false) }
	var added by remember { mutableStateOf(false) }
	var detail by remember { mutableStateOf<DiscoverDetail?>(null) }
	var loaded by remember { mutableStateOf(false) }
	var lookedUp by remember { mutableStateOf<Picked?>(null) }
	var presets by remember { mutableStateOf(Presets()) }
	var preset by remember { mutableStateOf<String?>(null) }
	var choosing by remember { mutableStateOf(false) }

	LaunchedEffect(item.kind, item.id) {
		launch {
			detail = runCatching { client.detail(item) }.getOrNull()
			loaded = true
		}
		launch { runCatching { client.presets() }.onSuccess { presets = it; preset = it.default } }
		// The server also knows if the title is already there, under any of its names.
		if (season == null) lookedUp = runCatching { client.pick(item) }.getOrNull()
	}

	val d = detail
	val date = if (season != null) season.date else d?.released ?: releaseDate
	val waiting = if (season != null) !season.out else date?.let { isLater(it) } ?: upcoming
	val state = when {
		season != null -> if (season.downloading) "downloading" else if (season.listed || added) "listed" else null
		added -> "listed"
		else -> lookedUp?.let { it.libraryState ?: it.inLibrary?.let { "available" } }
			?: d?.libraryState
			?: item.inLibrary?.let { "available" }
	}
	val canAdd = state == null || state == "idle" || state == "partial"

	val add = {
		busy = true
		failed = false
		message = "Adding ${item.title}…"
		scope.launch {
			try {
				val ref = season?.ref ?: (lookedUp ?: client.pick(item).also { lookedUp = it }).ref
				val result = client.request(ref, series = item.kind != "movie" && lookedUp?.kind != "movie", season = season?.season, preset = preset, episodes = season?.episodes.orEmpty())
				failed = !result.ok
				message = result.message.ifBlank { if (result.ok) "Added." else "The request was not accepted." }
				if (result.ok) {
					added = true
					onAdded(result.mediaId ?: 0)
				}
			} catch (e: UltiarrException) {
				failed = true
				message = e.message
			} finally {
				busy = false
				if (!open[0]) message?.let { Toast.makeText(context.applicationContext, it, Toast.LENGTH_LONG).show() }
			}
		}
		Unit
	}

	val overview = d?.overview ?: lookedUp?.overview ?: item.overview
	val caption = JellyfinTheme.colorScheme.listCaption

	ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) {
		Box(Modifier.fillMaxSize().background(PAGE_COLOR)) {
			d?.backdrop?.let { url ->
				AsyncImage(
					model = url,
					contentDescription = null,
					imageLoader = koinInject<ImageLoader>(),
					contentScale = ContentScale.Crop,
					alpha = 0.22f,
					modifier = Modifier.fillMaxSize(),
				)
			}
			Row(
				horizontalArrangement = Arrangement.spacedBy(32.dp),
				modifier = Modifier.fillMaxSize().padding(horizontal = 56.dp, vertical = 40.dp),
			) {
				Box(
					Modifier
						.width(250.dp)
						.aspectRatio(2f / 3f)
						.clip(RoundedCornerShape(10.dp))
						.background(JellyfinTheme.colorScheme.surface)
				) {
					(item.poster ?: d?.poster)?.let { Poster(it) }
				}
				Column(verticalArrangement = Arrangement.spacedBy(9.dp), modifier = Modifier.weight(1f)) {
					Text(
						item.title + (season?.let { "  ·  ${it.label}" } ?: ""),
						fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
					)
					val original = d?.original ?: item.original
					if (!original.isNullOrBlank() && original != item.title) {
						Text(original, color = caption, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
					}
					Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
						val rating = item.rating ?: d?.rating
						if (rating != null) Chip(
							text = "${if (item.kind == "anime") "MAL" else "IMDb"} ${ratingText(rating)}",
							background = if (item.kind == "anime") MAL_COLOR else RATING_COLOR,
							color = if (item.kind == "anime") Color.White else Color.Black,
						)
						Text(factsLine(item, d), fontSize = 14.sp)
					}
					if (waiting) Text(
						if (date != null) "Comes out ${longDate(date)}" else "Not out yet, no date announced",
						fontSize = 15.sp, fontWeight = FontWeight.Bold, color = RATING_COLOR,
					)
					val genres = d?.genres?.takeIf { it.isNotEmpty() } ?: item.genres
					if (genres.isNotEmpty()) Text(genres.take(6).joinToString("  ·  "), fontSize = 14.sp, fontWeight = FontWeight.Bold)
					if (!item.because.isNullOrBlank()) {
						Text("Suggested because of ${item.because}. ${item.why.orEmpty()}", fontSize = 13.sp, color = RATING_COLOR)
					}
					Text(
						text = overview?.takeIf { it.isNotBlank() } ?: if (!loaded) "Loading the details…" else "No description is available.",
						fontSize = 14.sp,
						lineHeight = 20.sp,
						maxLines = if (waiting) 5 else 6,
						overflow = TextOverflow.Ellipsis,
					)
					if (d != null) {
						PeopleLine("Cast", d.cast.take(6))
						PeopleLine("Directed by", d.directors)
						PeopleLine("Written by", d.writers)
						PeopleLine("Studio", d.studios)
						d.awards?.let { PeopleLine("Awards", listOf(it)) }
					}
					Spacer(Modifier.weight(1f))
					message?.let { Text(it, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, color = if (failed) RATING_COLOR else Color.White) }
					Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.focusGroup()) {
						if (canAdd) {
							Button(onClick = { if (!busy) add() }, modifier = Modifier.focusRequester(primary)) {
								Text(
									when {
										failed && !busy -> "Try again"
										waiting -> "Add to my list"
										season != null -> if (season.name != null) "Get ${season.name}" else "Get season ${season.season}"
										state == "partial" -> "Get what is missing"
										else -> "Add to library"
									}
								)
							}
							presets.items.firstOrNull { it.id == preset }?.let {
								Button(onClick = { choosing = true }) { Text("Quality: ${it.name}") }
							}
						}
						d?.trailer?.let { id ->
							Button(onClick = { TrailerActivity.play(context, id, item.title) }, modifier = if (!canAdd) Modifier.focusRequester(primary) else Modifier) { Text("▶  Trailer") }
						}
						Button(onClick = onClose, modifier = if (!canAdd && d?.trailer == null) Modifier.focusRequester(primary) else Modifier) {
							Text("Back")
						}
						if (busy) CircularProgressIndicator(Modifier.width(22.dp).height(22.dp))
						stateChip(state)?.let { (text, color) -> Chip(text = text, background = color, color = Color.White) }
					}
					if (canAdd && message == null) Text(
						when {
							waiting -> "ultiarr puts it on your list and downloads it once it is out."
							season?.episodes?.isNotEmpty() == true -> "ultiarr downloads these ${season.episodes.size} episodes and nothing else."
							season != null -> "ultiarr downloads this season and keeps up with new episodes."
							item.kind == "movie" -> "ultiarr finds a good copy and downloads it."
							else -> "ultiarr downloads every season and keeps up with new episodes."
						},
						fontSize = 11.sp,
						color = caption,
					)
				}
			}
		}
	}
	// A trailer that comes in later does not pull the remote away from the button that adds.
	LaunchedEffect(canAdd, if (canAdd) null else d?.trailer) {
		if (!choosing) primary.focusSoon()
	}

	if (choosing) OptionDialog(
		title = "Quality for this download",
		options = presets.items.map { Option(it.id, "${it.name}  ·  ${it.summary}") },
		selected = setOfNotNull(preset),
		onPick = { preset = it; choosing = false },
		onClose = { choosing = false },
	)
}

internal fun stateChip(state: String?): Pair<String, Color>? = when (state) {
	"available" -> "In your library" to OWNED_COLOR
	"partial" -> "Partly in your library" to OWNED_COLOR
	"downloading" -> "Downloading" to ACCENT_COLOR
	"listed" -> "On your list" to ACCENT_COLOR
	else -> null
}

@Composable
private fun PeopleLine(label: String, names: List<String>) {
	if (names.isEmpty()) return
	Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
		Text(label, fontSize = 13.sp, color = JellyfinTheme.colorScheme.listCaption)
		Text(names.joinToString(", "), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
	}
}

private fun factsLine(item: DiscoverItem, d: DiscoverDetail?): String {
	val year = d?.year ?: item.year
	val end = d?.endYear
	val runtime = d?.runtime ?: item.runtime
	val episodes = d?.episodes ?: item.episodes
	return listOfNotNull(
		year?.let { if (item.kind != "movie" && end != null && end != it) "$it–$end" else "$it" },
		runtime?.let { if (item.kind == "movie") "$it min" else "$it min an episode" },
		d?.seasons?.let { "$it season${if (it == 1) "" else "s"}" },
		episodes?.let { "$it episodes" },
		item.format,
		d?.status,
		item.votes?.let { "${compact(it)} ${if (item.kind == "anime") "members" else "votes"}" },
	).joinToString("  ·  ")
}

internal fun parseDate(date: String): LocalDate? = runCatching { LocalDate.parse(date.take(10)) }.getOrNull()
internal fun isLater(date: String): Boolean = parseDate(date)?.isAfter(LocalDate.now()) == true
internal fun longDate(date: String): String = parseDate(date)?.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.US)) ?: date
internal fun shortDate(date: String): String = parseDate(date)?.let {
	it.format(DateTimeFormatter.ofPattern(if (it.year == LocalDate.now().year) "d MMM" else "d MMM yyyy", Locale.US))
} ?: date
