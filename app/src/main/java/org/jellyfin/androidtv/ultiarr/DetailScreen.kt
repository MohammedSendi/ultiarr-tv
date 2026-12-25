package org.jellyfin.androidtv.ultiarr

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.data.repository.ItemMutationRepository
import org.jellyfin.androidtv.data.service.BackgroundService
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.base.button.IconButton
import org.jellyfin.androidtv.ui.base.dialog.DialogBase
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.util.apiclient.chapterImages
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.primaryImage
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaStreamType
import org.jellyfin.sdk.model.api.PersonKind
import org.jellyfin.sdk.model.serializer.toUUID
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import kotlinx.serialization.json.Json
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import timber.log.Timber
import java.util.Locale

/** The page of a film, series, episode or person on Jellyfin. */
class DetailFragment : Fragment() {
	private val api by inject<ApiClient>()
	private val navigation by inject<NavigationRepository>()
	private val backgroundService by inject<BackgroundService>()
	private val state by lazy {
		// Adding something goes on after the page is closed, when the page itself has no context any more.
		val context = requireContext().applicationContext
		DetailState(
			id = requireArguments().getString("ItemId")!!.toUUID(),
			scope = lifecycleScope,
			api = api,
			findClient = { UltiarrClient.find(context, api.baseUrl) },
			onClassic = { navigation.navigate(Destinations.classicDetails(it), replace = true) },
			prefs = context.getSharedPreferences("ultiarr", Context.MODE_PRIVATE),
			known = arguments?.getString("Known")?.let { runCatching { Json.decodeFromString<BaseItemDto>(it) }.getOrNull() },
		)
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) { DetailScreen(state) }
	}

	override fun onResume() {
		super.onResume()
		backgroundService.clearBackgrounds()
		state.load(follow = true)
	}
}

@Composable
private fun DetailScreen(state: DetailState) {
	val api = koinInject<ApiClient>()
	val navigation = koinInject<NavigationRepository>()
	val actions = rememberActions()
	val scope = rememberCoroutineScope()
	val primary = remember { FocusRequester() }
	val place = remember { FocusRequester() }
	var menu by remember { mutableStateOf<BaseItemDto?>(null) }
	var lacking by remember { mutableStateOf<Slot?>(null) }
	val item = state.item

	if (item == null) {
		Box(Modifier.fillMaxSize().background(PAGE_COLOR), contentAlignment = Alignment.Center) {
			if (state.failed) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
				LaunchedEffect(Unit) { primary.take() }
				Text("This title could not be loaded.", fontSize = 18.sp)
				Button(onClick = { state.load() }, modifier = Modifier.focusRequester(primary)) { Text("Try again") }
			} else Spinner()
		}
		return
	}

	// A series opens with the remote on the episode to play next, everything else on the play button. After coming
	// back it is on the card that was opened.
	LaunchedEffect(state.ready, state.moved) {
		if (!state.ready) return@LaunchedEffect
		if (state.focus == null && state.isSeries && (state.opensOnEpisode || item.userData?.played != true)) {
			val target = state.next?.takeIf { n -> state.episodes[state.open]?.any { it.id == n.id } == true }
			if (target != null) state.focus = "episodes" to target.id.toString()
		}
		if (state.focus == null && item.type == BaseItemKind.PERSON) {
			(state.films.firstOrNull()?.let { "films" to it } ?: state.series.firstOrNull()?.let { "series" to it })?.let { (row, first) -> state.focus = row to first.id.toString() }
		}
		if (state.focus == null || !place.take()) {
			state.focus = null
			primary.take()
		}
	}
	val scrolled by remember { derivedStateOf { state.list.firstVisibleItemIndex > 0 || state.list.firstVisibleItemScrollOffset > 60 } }
	val toTop = {
		scope.launch {
			state.list.animateScrollToItem(0)
			primary.take()
		}
		Unit
	}
	BackHandler(enabled = scrolled, onBack = toTop)

	fun here(row: String) = state.focus?.takeIf { it.first == row }?.second

	Box(Modifier.fillMaxSize()) {
		Backdrop(item.backdropUrl(api), dim = scrolled)
		GentleScroll(lead = 44.dp, trail = 18.dp) {
			LazyColumn(state = state.list, contentPadding = PaddingValues(bottom = 60.dp), modifier = Modifier.fillMaxSize()) {
				item(key = "header") {
					if (item.type == BaseItemKind.PERSON) PersonHeader(item)
					else Header(state, item, primary, onFocus = { state.focus = null; scope.launch { state.list.animateScrollToItem(0) } })
				}

				if (state.tabs.size > 1) item(key = "tabs") { SeasonTabs(state, navigation, onMenu = { menu = it }) }
				val open = state.openTab
				val episodes = open?.let { state.episodes[it.key] }.orEmpty()
				if (open != null && episodes.isNotEmpty()) item(key = "episodes") {
					val here = here("episodes")
					val slots = remember(open, episodes, state.missing) { slotsOf(open, episodes, state.missing) }
					val start = slots.indexOfFirst { it is Slot.Has && it.episode.id == state.next?.id }.takeIf { it >= 0 }
						?: slots.indexOfFirst { it is Slot.Has && it.episode.userData?.played != true }.coerceAtLeast(0)
					androidx.compose.runtime.key(open.key) {
						CardRow(
							title = missingNote(slots), items = slots, key = { it.key },
							state = state.rowState("episodes-${open.key}", start - 1),
							focusKey = here, focusRequester = place, start = start, modifier = Modifier.padding(top = 4.dp),
						) { slot, modifier ->
							val onFocus = { state.focus = "episodes" to slot.key }
							if (slot is Slot.Has) EpisodeCard(
								slot.episode, modifier,
								mark = if (slot.episode.id == state.next?.id) "Next to play" else null,
								onFocus = onFocus,
								onClick = { actions.playFrom(slot.episode, state.fromHere(slot.episode)) },
								onMenu = { menu = slot.episode },
							) else LackingCard(slot, modifier, onFocus) { lacking = slot }
						}
					}
				}

				for (set in state.sets) item(key = "set-${set.name}") {
					val row = "set-${set.name}"
					CardRow(
						title = listOfNotNull(set.name, "in watch order", if (set.missing > 0) "${set.missing} not in your library" else null).joinToString("  ·  "),
						items = set.parts, key = { it.key }, state = state.rowState(row), focusKey = here(row), focusRequester = place,
						start = set.parts.indexOfFirst { it.item?.id == item.id }.coerceAtLeast(0), modifier = Modifier.padding(top = 22.dp),
					) { part, modifier ->
						val onFocus = { state.focus = row to part.key }
						if (part.item != null) LibraryCard(part.item, modifier, onFocus = onFocus, onMenu = { menu = part.item }, mark = if (part.item.id == item.id) "This one" else null, onClick = if (part.item.id == item.id) toTop else null)
						else MissingCard(part, modifier, onFocus) { navigation.navigate(TitleFragment.of(part.title)) }
					}
				}

				ShelfOf("films", "Films in your library", state.films, state, place, { menu = it })
				ShelfOf("series", "Series in your library", state.series, state, place, { menu = it })

				val chapters = item.chapters.orEmpty().takeIf { item.type == BaseItemKind.MOVIE && it.size > 2 }.orEmpty()
				if (chapters.isNotEmpty()) item(key = "scenes") {
					val pictures = item.chapterImages
					CardRow("Scenes", chapters.indices.toList(), { "$it" }, state.rowState("scenes"), focusKey = here("scenes"), focusRequester = place, modifier = Modifier.padding(top = 22.dp)) { index, modifier ->
						val at = (chapters[index].startPositionTicks / 10_000).toInt()
						val seconds = at / 1000
						Card(
							width = 170.dp, ratio = WIDE, title = chapters[index].name ?: "Scene ${index + 1}",
							caption = String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60),
							onClick = { actions.play(state.version ?: item, at.coerceAtLeast(1)) }, onFocus = { state.focus = "scenes" to "$index" }, modifier = modifier,
						) { if (!chapters[index].imageTag.isNullOrEmpty()) pictures.getOrNull(index)?.let { Poster(it.getUrl(api, maxWidth = 400)) } }
					}
				}

				val about = aboutLines(item, state)
				if (about.isNotEmpty()) item(key = "about") {
					Column(verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.fillMaxWidth(0.8f).padding(start = EDGE, end = EDGE, top = 20.dp)) {
						for ((name, words) in about) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
							Text(name, fontSize = 13.sp, color = DIM_TEXT, modifier = Modifier.width(92.dp))
							Text(words, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
						}
					}
				}

				val people = item.people.orEmpty().distinctBy { it.id }.take(30)
				if (people.isNotEmpty()) item(key = "people") {
					CardRow("Cast and crew", people, { it.id.toString() }, state.rowState("people"), focusKey = here("people"), focusRequester = place, modifier = Modifier.padding(top = 22.dp)) { person, modifier ->
						Card(
							width = 96.dp, ratio = POSTER, title = person.name.orEmpty(),
							caption = person.role?.takeIf { it.isNotBlank() } ?: when (person.type) { PersonKind.DIRECTOR -> "Director"; PersonKind.WRITER -> "Writer"; PersonKind.PRODUCER -> "Producer"; else -> null },
							onClick = { navigation.navigate(Destinations.person(person)) }, onFocus = { state.focus = "people" to person.id.toString() }, modifier = modifier,
						) {
							CardName(person.name.orEmpty())
							person.primaryImage?.let { Poster(it.getUrl(api, maxHeight = 300)) }
						}
					}
				}

				if (state.extras.isNotEmpty()) item(key = "extras") {
					CardRow("Extras", state.extras, { it.id.toString() }, state.rowState("extras"), focusKey = here("extras"), focusRequester = place, modifier = Modifier.padding(top = 22.dp)) { extra, modifier ->
						Card(
							width = 170.dp, ratio = WIDE, title = extra.name.orEmpty(), caption = extra.minutes()?.let { timeOf(it) },
							onClick = { actions.play(extra, 0) }, onFocus = { state.focus = "extras" to extra.id.toString() }, modifier = modifier,
						) { CardName(extra.name.orEmpty()); extra.wideUrl(api)?.let { Poster(it) } }
					}
				}
				ShelfOf("similar", "More like this in your library", state.similar, state, place, { menu = it })
			}
		}
	}
	menu?.let { chosen ->
		// Episodes and seasons of this series are on this page already, so there is nothing to open.
		val onItsPage = chosen.id == item.id || chosen.seriesId == item.id
		ItemMenu(chosen, onClose = { menu = null }, onChanged = { state.load() }, onItsPage = onItsPage, onPlay = if (onItsPage) { at -> actions.playFrom(chosen, state.fromHere(chosen), at) } else null)
	}
	lacking?.let { slot -> LackingDialog(state, slot, onClose = { lacking = null }) }
}

private fun androidx.compose.foundation.lazy.LazyListScope.ShelfOf(row: String, title: String, list: List<BaseItemDto>, state: DetailState, place: FocusRequester, onMenu: (BaseItemDto) -> Unit) {
	if (list.isNotEmpty()) item(key = row) {
		CardRow(title, list, { it.id.toString() }, state.rowState(row), focusKey = state.focus?.takeIf { it.first == row }?.second, focusRequester = place, modifier = Modifier.padding(top = 22.dp)) { entry, modifier ->
			LibraryCard(entry, modifier, onFocus = { state.focus = row to entry.id.toString() }, onMenu = { onMenu(entry) })
		}
	}
}

@Composable
private fun Header(state: DetailState, item: BaseItemDto, primary: FocusRequester, onFocus: () -> Unit) {
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	val navigation = koinInject<NavigationRepository>()
	val mutations = koinInject<ItemMutationRepository>()
	val playback = koinInject<PlaybackLauncher>()
	val actions = rememberActions()
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	var hint by remember { mutableStateOf<String?>(null) }
	var dialog by remember { mutableStateOf<String?>(null) }
	val series = item.type == BaseItemKind.SERIES
	// What the play button plays: the next episode, the chosen version, or the title itself.
	val target = if (series) state.next else state.version ?: item
	val left = target?.minutesLeft()
	val played = item.userData?.played == true
	val favorite = item.userData?.isFavorite == true
	val trailer = remember(item.id) { TrailerActivity.videoOf(item) }
	val localTrailers = item.localTrailerCount ?: 0

	fun change(what: suspend () -> Unit) {
		scope.launch {
			runCatching { what() }.onSuccess { state.load() }.onFailure {
				Timber.w(it, "Could not change the item")
				Toast.makeText(context, "Jellyfin did not accept the change.", Toast.LENGTH_LONG).show()
			}
		}
	}

	Column(
		verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom),
		modifier = Modifier.fillMaxWidth().height(if (item.type == BaseItemKind.MOVIE) 372.dp else 312.dp).padding(start = EDGE, end = EDGE, top = 28.dp, bottom = 12.dp),
	) {
		TitleOrLogo(item, item.name.orEmpty(), height = if (item.type == BaseItemKind.MOVIE) 92.dp else 60.dp)
		Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
			ScoreChip(item)
			Text(item.factsLine(), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
		item.overview?.takeIf { it.isNotBlank() }?.let {
			Text(it, fontSize = 14.sp, lineHeight = 19.sp, color = Color(0xFFDCDCE4), maxLines = if (item.type == BaseItemKind.MOVIE) 4 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.6f))
		}
		if (series) WhereLine(state) else FileLine(state.version ?: item)

		Row(
			horizontalArrangement = Arrangement.spacedBy(8.dp),
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier.padding(top = 4.dp).onFocusChanged { if (it.hasFocus) onFocus() else hint = null }.focusRestorer(primary).focusGroup(),
		) {
			val white = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black)
			Button(onClick = { target?.let { actions.playFrom(it, state.fromHere(it)) } }, colors = white, modifier = Modifier.focusRequester(primary).onFocusChanged { if (it.isFocused) hint = null }) {
				Text(
					"▶  " + when {
						series && target == null -> "Nothing to play"
						series -> "${if (left != null) "Continue" else "Play"} ${if (state.guide?.special == true) target?.indexNumber?.let { "episode $it" }.orEmpty() else target?.episodeCode().orEmpty()}"
						left != null -> "Continue"
						else -> "Play"
					} + (left?.let { "  ·  ${timeOf(it)} left" } ?: ""),
					fontWeight = FontWeight.Bold,
				)
			}
			if (left != null && target != null) IconAction(R.drawable.ic_loop, "Play from the start", { hint = it }) { actions.playFrom(target, state.fromHere(target), 0) }
			if (trailer != null || localTrailers > 0) IconAction(R.drawable.ic_trailer, "Trailer", { hint = it }) {
				if (localTrailers > 0) scope.launch {
					runCatching { withContext(Dispatchers.IO) { api.userLibraryApi.getLocalTrailers(item.id).content } }
						.onSuccess { playback.launch(context, it) }
						.onFailure { trailer?.let { id -> TrailerActivity.play(context, id, item.name) } }
				} else trailer?.let { TrailerActivity.play(context, it, item.name) }
			}
			IconAction(R.drawable.ic_watch, if (played) "Watched. Press to undo" else "Mark as watched", { hint = it }, on = played) { change { mutations.setPlayed(item.id, !played) } }
			IconAction(R.drawable.ic_heart, if (favorite) "In your favourites. Press to remove" else "Add to favourites", { hint = it }, on = favorite) { change { mutations.setFavorite(item.id, !favorite) } }
			if (!series) IconAction(R.drawable.ic_select_subtitle, "Get or change subtitles", { hint = it }) { dialog = "subtitles" }
			val orders = state.guide?.orders.orEmpty()
			if (series && orders.size > 1) Button(
				onClick = { dialog = "order" },
				colors = ButtonDefaults.colors(focusedContainerColor = Color.White, focusedContentColor = Color.Black),
				modifier = Modifier.onFocusChanged { if (it.isFocused) hint = null },
			) { Text(orders.firstOrNull { it.key == state.order }?.name ?: orders.first().name) }
			IconAction(R.drawable.ic_more, "More", { hint = it }) { dialog = "more" }
			hint?.let { Text(it, fontSize = 13.sp, color = DIM_TEXT, modifier = Modifier.padding(start = 6.dp)) }
		}
	}

	val versions = item.mediaSources.orEmpty()
	when (dialog) {
		"more" -> OptionDialog(
			title = item.name.orEmpty(),
			options = listOfNotNull(
				if (!item.overview.isNullOrBlank()) Option("plot", "Read the whole description") else null,
				if (series) Option("subtitles", "Subtitles for the whole series…") else null,
				if (series && state.missing != null) Option("missing", if (state.missing?.hidden == true) "Mention missing episodes" else "Don't mention missing episodes") else null,
				if (series) Option("shuffle", "Play episodes in random order") else null,
				if (versions.size > 1) Option("version", "Choose a version (${versions.size})") else null,
				if (item.canDelete == true) Option("delete", "Delete from the server") else null,
			).ifEmpty { listOf(Option("none", "Nothing more to do here")) },
			selected = emptySet(),
			onPick = { pick ->
				dialog = pick.takeIf { it in setOf("plot", "version", "delete", "subtitles") }
				if (pick == "shuffle") actions.play(item, 0, shuffle = true)
				if (pick == "missing") change { state.hideMissing(state.missing?.hidden != true) }
			},
			onClose = { dialog = null },
		)

		"subtitles" -> SubtitleDialog(state.version ?: item, onClose = { dialog = null }, onChanged = { state.load() })

		"order" -> OptionDialog(
			title = "Order to watch in",
			options = state.guide?.orders.orEmpty().map { Option(it.key, it.name) },
			selected = setOf(state.order),
			onPick = { pick -> dialog = null; if (pick != state.order) state.changeOrder(pick) },
			onClose = { dialog = null },
			note = "The play button and the next episode follow it.",
		)

		"version" -> OptionDialog(
			title = "Version to play",
			options = versions.map { Option(it.id.orEmpty(), it.name.orEmpty()) },
			selected = setOfNotNull((state.version ?: item).mediaSources?.firstOrNull()?.id),
			onPick = { pick -> dialog = null; pick.toUUIDOrNull()?.let { state.choose(it) } },
			onClose = { dialog = null },
		)

		"delete" -> DeleteDialog(item, onClose = { dialog = null }, onDeleted = { if (navigation.canGoBack) navigation.goBack() else navigation.reset(Destinations.home, clearHistory = true) })

		"plot" -> DialogBase(visible = true, onDismissRequest = { dialog = null }) {
			val close = remember { FocusRequester() }
			LaunchedEffect(Unit) { close.take() }
			Column(
				verticalArrangement = Arrangement.spacedBy(14.dp),
				modifier = Modifier.width(620.dp).background(CARD_COLOR, RoundedCornerShape(14.dp)).padding(26.dp),
			) {
				Text(item.name.orEmpty(), fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
				Text(item.overview.orEmpty(), fontSize = 15.sp, lineHeight = 22.sp, color = Color.White, maxLines = 14, overflow = TextOverflow.Ellipsis)
				Button(onClick = { dialog = null }, modifier = Modifier.focusRequester(close)) { Text("Close") }
			}
		}
	}
}

@Composable
private fun IconAction(icon: Int, label: String, onHint: (String) -> Unit, on: Boolean = false, onClick: () -> Unit) {
	var focused by remember { mutableStateOf(false) }
	// The words follow what the button does now, also when a press has just changed that.
	LaunchedEffect(focused, label) { if (focused) onHint(label) }
	IconButton(
		onClick = onClick,
		colors = if (on) ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White, focusedContentColor = ACCENT_COLOR, focusedContainerColor = Color.White)
		else ButtonDefaults.colors(focusedContainerColor = Color.White, focusedContentColor = Color.Black),
		modifier = Modifier.onFocusChanged { focused = it.isFocused },
	) { Icon(ImageVector.vectorResource(icon), contentDescription = label, modifier = Modifier.size(20.dp)) }
}

/** The quality of the file and the languages of its subtitles. */
@Composable
private fun FileLine(item: BaseItemDto) {
	val source = item.mediaSources?.firstOrNull() ?: return
	val streams = source.mediaStreams.orEmpty()
	val video = streams.firstOrNull { it.type == MediaStreamType.VIDEO }
	val audio = streams.filter { it.type == MediaStreamType.AUDIO }
	val subs = streams.filter { it.type == MediaStreamType.SUBTITLE }.map { languageName(it.language) }.distinct()
	val width = video?.width ?: 0
	val quality = when { width >= 3200 -> "4K"; width >= 1800 -> "1080p"; width >= 1200 -> "720p"; width > 0 -> "SD"; else -> null }
	val range = video?.videoRangeType?.serialName?.uppercase()?.let { if ("DOVI" in it) "Dolby Vision" else if ("HDR" in it) "HDR" else if (it == "HLG") "HDR" else null }
	val sound = audio.maxOfOrNull { it.channels ?: 0 }?.let { when { it >= 8 -> "7.1"; it >= 6 -> "5.1"; it > 0 -> "Stereo"; else -> null } }
	Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
		for (text in listOfNotNull(quality, range, sound)) Chip(text, Color(0x33FFFFFF), Color.White)
		Text(
			if (subs.isEmpty()) "No subtitles" else "Subtitles: " + subs.take(5).joinToString(", ") + if (subs.size > 5) " and ${subs.size - 5} more" else "",
			fontSize = 12.sp, color = DIM_TEXT, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
	}
}

private fun languageName(code: String?): String {
	if (code.isNullOrBlank() || code == "und") return "Unknown"
	return Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH).takeIf { it.isNotBlank() && it != code } ?: code
}

@Composable
private fun SeasonTabs(state: DetailState, navigation: NavigationRepository, onMenu: (BaseItemDto) -> Unit) {
	val current = remember { FocusRequester() }
	val openColors = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black)
	val plain = ButtonDefaults.colors(containerColor = Color(0x26FFFFFF), contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black)
	val away = ButtonDefaults.colors(containerColor = Color(0x12FFFFFF), contentColor = DIM_TEXT, focusedContainerColor = Color.White, focusedContentColor = Color.Black)
	LazyRow(
		state = state.tabList,
		contentPadding = PaddingValues(horizontal = EDGE, vertical = 4.dp),
		horizontalArrangement = Arrangement.spacedBy(8.dp),
		// Coming up from the episodes lands on the season they belong to.
		modifier = Modifier.fillMaxWidth().focusRestorer(current).focusGroup(),
	) {
		items(state.tabs, key = { it.key }) { tab ->
			val padding = PaddingValues(horizontal = 14.dp, vertical = 7.dp)
			when (tab) {
				is SeasonTab.Here -> {
					val open = tab.key == state.open
					Button(
						onClick = { state.showSeason(tab.key) }, onLongClick = tab.season?.let { season -> { onMenu(season) } }, colors = if (open) openColors else plain, contentPadding = padding,
						modifier = Modifier.then(if (open) Modifier.focusRequester(current) else Modifier).onFocusChanged { if (it.isFocused) state.showSeason(tab.key) },
					) {
						Text(tab.label + if (tab.played) "  ✓" else if (tab.left > 0) "  ·  ${tab.left}" else "", fontSize = 13.sp, fontWeight = FontWeight.Bold)
					}
				}

				is SeasonTab.Away -> Button(onClick = { navigation.navigate(TitleFragment.of(tab.show, tab.season, tab.name, tab.episodes)) }, colors = away, contentPadding = padding) {
					val s = tab.season
					Text(
						"${tab.label}  ·  " + when {
							s.downloading -> "Downloading"
							s.listed -> "On your list"
							s.state == "out" || s.state == "airing" -> "Get it"
							else -> s.date?.let { shortDate(it) } ?: "Announced"
						}, fontSize = 13.sp,
					)
				}
			}
		}
	}
}

@Composable
private fun EpisodeCard(episode: BaseItemDto, modifier: Modifier, mark: String?, onFocus: () -> Unit, onClick: () -> Unit, onMenu: () -> Unit) {
	val api = koinInject<ApiClient>()
	val actions = rememberActions()
	val number = episode.indexNumber?.let { n -> episode.indexNumberEnd?.takeIf { it != n }?.let { "$n–$it" } ?: "$n" }
	Card(
		width = 214.dp, ratio = WIDE,
		title = listOfNotNull(number?.let { "$it." }, episode.name).joinToString(" "),
		caption = listOfNotNull(episode.minutesLeft()?.let { "${timeOf(it)} left" } ?: episode.minutes()?.let { timeOf(it) }, episode.premiereDate?.toLocalDate()?.let { shortDate(it.toString()) }).joinToString("  ·  "),
		extra = episode.overview?.takeIf { it.isNotBlank() },
		onClick = onClick, onMenu = onMenu, onPlay = { actions.play(episode) }, onFocus = onFocus, modifier = modifier,
	) {
		CardName("Episode ${number.orEmpty()}")
		episode.wideUrl(api)?.let { Poster(it) }
		WatchedMark(episode)
		if (mark != null) Chip(mark, ACCENT_COLOR, Color.White, Modifier.align(Alignment.TopStart).padding(6.dp))
		episode.progress()?.let { ProgressLine(it) }
	}
}

@Composable
private fun MissingCard(part: Part, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) = Card(
	width = 112.dp, ratio = POSTER, title = part.title.title, caption = part.caption, onClick = onClick, onFocus = onFocus, modifier = modifier,
) {
	CardName(part.title.title)
	part.title.poster?.let { Poster(it) }
	Box(Modifier.fillMaxSize().background(Color(0x73000000)))
	val listed = part.title.state != "none"
	Chip(part.chip, if (listed) ACCENT_COLOR else if (part.title.upcoming) RATING_COLOR else Color.White, if (listed) Color.White else Color.Black, Modifier.align(Alignment.BottomCenter).padding(6.dp))
}

@Composable
private fun PersonHeader(person: BaseItemDto) {
	val api = koinInject<ApiClient>()
	Row(horizontalArrangement = Arrangement.spacedBy(26.dp), modifier = Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 34.dp)) {
		Box(Modifier.width(140.dp).height(210.dp).clip(RoundedCornerShape(10.dp)).background(CARD_COLOR)) {
			CardName(person.name.orEmpty())
			person.posterUrl(api, 500)?.let { Poster(it) }
		}
		Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
			Text(person.name.orEmpty(), fontSize = 30.sp, fontWeight = FontWeight.Bold)
			val born = person.premiereDate?.toLocalDate()?.let { "Born ${longDate(it.toString())}" }
			val died = person.endDate?.toLocalDate()?.let { "Died ${longDate(it.toString())}" }
			Text(listOfNotNull(born, died, person.productionLocations?.firstOrNull()).joinToString("  ·  "), fontSize = 14.sp, color = DIM_TEXT)
			Text(person.overview?.takeIf { it.isNotBlank() } ?: "", fontSize = 14.sp, lineHeight = 20.sp, maxLines = 7, overflow = TextOverflow.Ellipsis)
		}
	}
}

/** Under the description of a series: where you are in it. */
@Composable
private fun WhereLine(state: DetailState) {
	val next = state.next ?: return
	val tab = state.nextTab
	val episodes = tab?.let { state.episodes[it.key] }.orEmpty()
	val place = episodes.indexOfFirst { it.id == next.id }
	val left = next.minutesLeft()
	val started = state.item?.userData?.let { (it.playedPercentage ?: 0.0) > 0 || it.played } == true || next.userData?.lastPlayedDate != null || state.tabs.any { it is SeasonTab.Here && it.played } || episodes.any { it.userData?.played == true }
	Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
		Chip(tab?.label ?: next.seasonName ?: "Season ${next.parentIndexNumber ?: 1}", ACCENT_COLOR, Color.White)
		Text(
			(if (left != null) "Continue with " else if (started) "Up next: " else "Start with ") +
				listOfNotNull(
					(if (place >= 0) "episode ${place + 1} of ${episodes.size}" else next.indexNumber?.let { "episode $it" }),
					next.name, left?.let { "${timeOf(it)} left" },
				).joinToString("  ·  "),
			fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
		)
	}
}

/** More about a series, further down the page. */
private fun aboutLines(item: BaseItemDto, state: DetailState): List<Pair<String, String>> {
	if (item.type != BaseItemKind.SERIES) return emptyList()
	val from = item.premiereDate?.toLocalDate()?.let { longDate(it.toString()) }
	val until = item.endDate?.toLocalDate()?.let { longDate(it.toString()) }
	val part = state.openTab?.key?.removePrefix("part-")?.toIntOrNull()?.let { state.guide?.parts?.getOrNull(it) }
	return listOfNotNull(
		part?.`when`?.let { "Takes place" to it.replaceFirstChar { c -> c.uppercase() } },
		when (item.status) { "Ended" -> "Ended"; "Continuing" -> "Still running"; else -> null }?.let { "Status" to it },
		from?.let { "On air" to if (until != null && until != from) "$it to $until" else "Since $it" },
		item.studios?.mapNotNull { it.name }?.take(3)?.takeIf { it.isNotEmpty() }?.let { "Studio" to it.joinToString(", ") },
		item.genres?.takeIf { it.isNotEmpty() }?.let { "Genres" to it.take(6).joinToString(", ") },
		state.guide?.really?.let { "Note" to "These files look like $it. Jellyfin has them under another title, so the picture and description may be wrong." },
	)
}

private fun missingNote(slots: List<Slot>): String {
	val single = slots.filterIsInstance<Slot.Lacks>().filter { it.episode.state == "missing" }.map { it.episode.episode }
	if (single.isEmpty()) return ""
	return if (single.size == 1) "Episode ${single.first()} is missing" else "${single.size} episodes missing: " + single.take(8).joinToString(", ") + if (single.size > 8) "…" else ""
}

/** The place of an episode, or of many, that the library does not have. */
@Composable
private fun LackingCard(slot: Slot, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
	val one = (slot as? Slot.Lacks)?.episode
	val many = slot as? Slot.LacksMany
	val number = many?.gap?.episodes?.count { it.state != "upcoming" } ?: 0
	Card(
		width = 214.dp, ratio = WIDE,
		title = if (one != null) listOfNotNull("${one.episode}.", one.title).joinToString(" ") else "$number more episodes",
		caption = if (many != null) "You have ${many.held} of ${many.held + number}" else one?.date?.let { if (one.state == "upcoming") "Comes out ${shortDate(it)}" else shortDate(it) },
		onClick = onClick, onFocus = onFocus, modifier = modifier,
	) {
		CardName(if (one != null) "Episode ${one.episode}" else "+$number")
		Box(Modifier.fillMaxSize().background(Color(0x14FFFFFF)).border(1.dp, Color(0x40FFFFFF), RoundedCornerShape(8.dp)))
		val chip = when (one?.state) { "downloading" -> "Downloading"; "listed" -> "On your list"; "upcoming" -> "Not out yet"; "missing" -> "Missing"; else -> "Not in your library" }
		val busy = one?.state == "downloading" || one?.state == "listed"
		Chip(chip, if (busy) ACCENT_COLOR else if (one?.state == "upcoming") RATING_COLOR else Color.White, if (busy) Color.White else Color.Black, Modifier.align(Alignment.TopStart).padding(6.dp))
	}
}

/** Offers what is missing. Nothing is fetched without a press here. */
@Composable
private fun LackingDialog(state: DetailState, slot: Slot, onClose: () -> Unit) {
	val context = LocalContext.current
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	val one = (slot as? Slot.Lacks)?.episode
	val season = (slot as? Slot.Lacks)?.season ?: (slot as Slot.LacksMany).gap.season
	val all = remember { ((slot as? Slot.LacksMany)?.gap ?: state.missing?.gaps?.firstOrNull { it.season == season })?.episodes.orEmpty().filter { it.state == "missing" } }
	var choosing by remember { mutableStateOf(false) }
	var chosen by remember { mutableStateOf(emptySet<String>()) }

	fun run(what: suspend () -> String) {
		onClose()
		scope.launch {
			val said = runCatching { what() }.getOrElse { Timber.w(it, "Could not change what is missing"); it.message ?: "That did not work." }
			Toast.makeText(context, said, Toast.LENGTH_LONG).show()
		}
	}
	fun fetch(numbers: List<Int>) = run {
		Toast.makeText(context, "Asking ultiarr…", Toast.LENGTH_SHORT).show()
		state.getEpisodes(season, numbers)
	}

	if (choosing) return OptionDialog(
		title = "Which episodes?",
		options = all.map { Option("${it.episode}", listOfNotNull("${it.episode}.", it.title).joinToString(" ")) },
		selected = chosen,
		onPick = { pick -> chosen = if (pick in chosen) chosen - pick else chosen + pick },
		onClose = { if (chosen.isEmpty()) onClose() else fetch(chosen.map { it.toInt() }.sorted()) },
		doneLabel = if (chosen.isEmpty()) "Cancel" else "Get ${chosen.size}",
		onDismiss = onClose,
	)
	OptionDialog(
		title = if (one != null) listOfNotNull("Episode ${one.episode}", one.title).joinToString("  ·  ") else "${all.size} episodes are not in your library",
		note = when (one?.state) {
			"upcoming" -> listOfNotNull(one.date?.let { "Comes out ${longDate(it)}." } ?: "Not out yet.", if (state.missing?.followed == true) "ultiarr gets it when it is out." else null).joinToString(" ")
			"downloading" -> "ultiarr is downloading it."
			"listed" -> "It is on your list. ultiarr keeps looking for it."
			"missing" -> "This episode came out${one.date?.let { " on ${longDate(it)}" }.orEmpty()} and is not in your library."
			else -> null
		},
		options = listOfNotNull(
			if (one?.state == "missing") Option("one", "Get this episode") else null,
			if (one?.state == "upcoming" && state.missing?.followed != true) Option("one", "Get it when it is out") else null,
			if (all.size > 1) Option("choose", "Choose episodes…") else null,
			if (all.size > 1) Option("all", "Get all ${all.size} missing ones") else null,
			Option("hide", "Don't mention missing episodes for this series"),
			Option("close", "Close"),
		),
		selected = emptySet(),
		onPick = { pick ->
			when (pick) {
				"one" -> fetch(listOf(one!!.episode))
				"all" -> fetch(all.map { it.episode })
				"choose" -> choosing = true
				"hide" -> run { state.hideMissing(true); "Missing episodes are no longer mentioned here. More > Mention missing episodes brings them back." }
				else -> onClose()
			}
		},
		onClose = onClose,
		width = 480,
	)
}
