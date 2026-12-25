package org.jellyfin.androidtv.ultiarr

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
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
		DetailState(
			id = requireArguments().getString("ItemId")!!.toUUID(),
			scope = lifecycleScope,
			api = api,
			findClient = { UltiarrClient.find(requireContext(), api.baseUrl) },
			onClassic = { navigation.navigate(Destinations.classicDetails(it), replace = true) },
			known = arguments?.getString("Known")?.let { runCatching { Json.decodeFromString<BaseItemDto>(it) }.getOrNull() },
		)
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) { DetailScreen(state) }
	}

	override fun onResume() {
		super.onResume()
		backgroundService.clearBackgrounds()
		state.load()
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
	LaunchedEffect(state.ready) {
		if (!state.ready) return@LaunchedEffect
		if (state.focus == null && state.isSeries && item.userData?.played != true) {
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

				if (state.tabs.size > 1) item(key = "tabs") { SeasonTabs(state, navigation) }
				val open = state.open
				val episodes = open?.let { state.episodes[it] }.orEmpty()
				if (episodes.isNotEmpty()) item(key = "episodes") {
					val here = here("episodes")
					val start = episodes.indexOfFirst { it.id == (if (item.type == BaseItemKind.EPISODE) item.id else state.next?.id) }.takeIf { it >= 0 }
						?: episodes.indexOfFirst { it.userData?.played != true }.coerceAtLeast(0)
					androidx.compose.runtime.key(open) {
						CardRow(
							title = "", items = episodes, key = { it.id.toString() },
							state = state.rowState("episodes-$open", start - 1),
							focusKey = here, focusRequester = place, start = start, modifier = Modifier.padding(top = 4.dp),
						) { episode, modifier ->
							EpisodeCard(
								episode, modifier,
								mark = if (episode.id == item.id) "This episode" else if (episode.id == state.next?.id && state.isSeries) "Next to play" else null,
								onFocus = { state.focus = "episodes" to episode.id.toString() },
								onClick = { if (episode.id == item.id) actions.play(episode) else actions.open(episode) },
								onMenu = { menu = episode },
							)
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
	menu?.let { chosen -> ItemMenu(chosen, onClose = { menu = null }, onChanged = { state.load() }) }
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
	val episode = item.type == BaseItemKind.EPISODE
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
		modifier = Modifier.fillMaxWidth().height(if (item.type == BaseItemKind.MOVIE) 372.dp else 286.dp).padding(start = EDGE, end = EDGE, top = 28.dp, bottom = 12.dp),
	) {
		TitleOrLogo(item, (if (episode) item.seriesName else null) ?: item.name.orEmpty(), height = if (item.type == BaseItemKind.MOVIE) 92.dp else 60.dp)
		if (episode) Text(listOfNotNull(item.episodeCode(), item.name).joinToString("  ·  "), fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
		Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
			ScoreChip(item)
			Text(item.factsLine(), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
		item.overview?.takeIf { it.isNotBlank() }?.let {
			Text(it, fontSize = 14.sp, lineHeight = 19.sp, color = Color(0xFFDCDCE4), maxLines = if (item.type == BaseItemKind.MOVIE) 4 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.6f))
		}
		if (!series) FileLine(state.version ?: item)

		Row(
			horizontalArrangement = Arrangement.spacedBy(8.dp),
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier.padding(top = 4.dp).onFocusChanged { if (it.hasFocus) onFocus() else hint = null }.focusRestorer(primary).focusGroup(),
		) {
			val white = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black)
			Button(onClick = { target?.let { actions.play(it) } }, colors = white, modifier = Modifier.focusRequester(primary).onFocusChanged { if (it.isFocused) hint = null }) {
				Text(
					"▶  " + when {
						series && target == null -> "Nothing to play"
						series -> "${if (left != null) "Continue" else "Play"} ${target?.episodeCode().orEmpty()}"
						left != null -> "Continue"
						else -> "Play"
					} + (left?.let { "  ·  ${timeOf(it)} left" } ?: ""),
					fontWeight = FontWeight.Bold,
				)
			}
			if (left != null && target != null) IconAction(R.drawable.ic_loop, "Play from the start", { hint = it }) { actions.play(target, 0) }
			if (trailer != null || localTrailers > 0) IconAction(R.drawable.ic_trailer, "Trailer", { hint = it }) {
				if (localTrailers > 0) scope.launch {
					runCatching { withContext(Dispatchers.IO) { api.userLibraryApi.getLocalTrailers(item.id).content } }
						.onSuccess { playback.launch(context, it) }
						.onFailure { trailer?.let { id -> TrailerActivity.play(context, id, item.name) } }
				} else trailer?.let { TrailerActivity.play(context, it, item.name) }
			}
			IconAction(R.drawable.ic_watch, if (played) "Watched. Press to undo" else "Mark as watched", { hint = it }, on = played) { change { mutations.setPlayed(item.id, !played) } }
			IconAction(R.drawable.ic_heart, if (favorite) "In your favourites. Press to remove" else "Add to favourites", { hint = it }, on = favorite) { change { mutations.setFavorite(item.id, !favorite) } }
			if (episode && item.seriesId != null) IconAction(R.drawable.ic_tv, "Go to the series", { hint = it }) { navigation.navigate(Destinations.itemDetails(item.seriesId!!)) }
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
				if (series) Option("shuffle", "Play episodes in random order") else null,
				if (versions.size > 1) Option("version", "Choose a version (${versions.size})") else null,
				if (item.canDelete == true) Option("delete", "Delete from the server") else null,
			).ifEmpty { listOf(Option("none", "Nothing more to do here")) },
			selected = emptySet(),
			onPick = { pick ->
				dialog = pick.takeIf { it in setOf("plot", "version", "delete") }
				if (pick == "shuffle") actions.play(item, 0, shuffle = true)
			},
			onClose = { dialog = null },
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
private fun SeasonTabs(state: DetailState, navigation: NavigationRepository) {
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
					val open = tab.season.id == state.open
					val left = tab.season.userData?.unplayedItemCount ?: 0
					Button(
						onClick = { state.showSeason(tab.season.id) }, colors = if (open) openColors else plain, contentPadding = padding,
						modifier = Modifier.then(if (open) Modifier.focusRequester(current) else Modifier).onFocusChanged { if (it.isFocused) state.showSeason(tab.season.id) },
					) {
						Text((tab.season.name ?: "Season ${tab.number}") + if (tab.season.userData?.played == true) "  ✓" else if (left > 0) "  ·  $left" else "", fontSize = 13.sp, fontWeight = FontWeight.Bold)
					}
				}

				is SeasonTab.Away -> Button(onClick = { navigation.navigate(TitleFragment.of(tab.show, tab.season)) }, colors = away, contentPadding = padding) {
					val s = tab.season
					Text(
						"Season ${s.season}  ·  " + when {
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
