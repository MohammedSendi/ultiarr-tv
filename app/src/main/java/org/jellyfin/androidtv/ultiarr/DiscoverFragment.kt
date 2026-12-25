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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import coil3.ImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.base.dialog.DialogBase
import org.jellyfin.androidtv.ui.search.composable.SearchTextInput
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.sdk.api.client.ApiClient
import org.koin.compose.koinInject
import java.util.Locale

private const val COLUMNS = 7
/** Apps that play a YouTube link on a TV, in order; null is whichever app claims YouTube's own kind of link. */
private val YOUTUBE_APPS = listOf(
	"com.google.android.youtube.tv", "com.amazon.firetv.youtube", "org.smarttube.stable",
	"com.teamsmart.videomanager.tv", "com.google.android.youtube", null,
)
private val EDGE = 48.dp
private val RATING_COLOR = Color(0xFFF5C518)
private val MAL_COLOR = Color(0xFF4F74C8)
/** Marks what is switched on (the open tab, a filter in use), so it reads apart from where the remote's focus is. */
private val ACCENT_COLOR = Color(0xFF6A5AE0)
private val OWNED_COLOR = Color(0xFF2E9E5B)

/** Browse and request films, series and anime through the ultiarr server, with a TV remote. */
class DiscoverFragment : Fragment() {
	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = JellyfinTheme.colorScheme.onBackground)) {
			Column(Modifier.fillMaxSize()) {
				MainToolbar(MainToolbarActiveButton.Discover)
				DiscoverRoot()
			}
		}
	}
}

/** Finds the ultiarr server, asking for its address only when it is not next to Jellyfin. */
@Composable
private fun DiscoverRoot() {
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	val scope = rememberCoroutineScope()
	var client by remember { mutableStateOf<UltiarrClient?>(null) }
	var searching by remember { mutableStateOf(true) }
	var setupError by remember { mutableStateOf<String?>(null) }

	LaunchedEffect(Unit) {
		client = UltiarrClient.find(context, api.baseUrl)
		searching = false
	}

	val current = client
	when {
		current != null -> DiscoverScreen(remember(current) { DiscoverState(scope, current) })
		searching -> Centered { CircularProgressIndicator() }
		else -> ServerSetup(
			initial = UltiarrClient.savedUrl(context).orEmpty(),
			error = setupError,
			onConnect = { input ->
				val url = UltiarrClient.normalize(input)
				if (url == null) {
					setupError = "Type the address of your ultiarr server, for example 192.168.1.20:8787."
				} else scope.launch {
					searching = true
					val candidate = UltiarrClient(url)
					if (candidate.healthy()) {
						UltiarrClient.saveUrl(context, url)
						setupError = null
						client = candidate
					} else {
						setupError = "No ultiarr server answered at $url."
					}
					searching = false
				}
			},
		)
	}
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
	Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun ServerSetup(initial: String, error: String?, onConnect: (String) -> Unit) {
	var address by remember { mutableStateOf(initial) }
	val buttonFocus = remember { FocusRequester() }
	val fieldFocus = remember { FocusRequester() }
	LaunchedEffect(Unit) { fieldFocus.focusSoon() }

	Column(
		modifier = Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 40.dp),
		verticalArrangement = Arrangement.spacedBy(14.dp),
	) {
		Text("Connect to ultiarr", fontSize = 24.sp, fontWeight = FontWeight.Bold)
		Text(
			"Discover gets its lists from your ultiarr server. It was not found next to Jellyfin, so type its address.",
			color = JellyfinTheme.colorScheme.listCaption,
		)
		SearchTextInput(
			query = address,
			onQueryChange = { address = it },
			onQuerySubmit = { runCatching { buttonFocus.requestFocus() } },
			modifier = Modifier.fillMaxWidth().focusRequester(fieldFocus),
		)
		Button(onClick = { onConnect(address) }, modifier = Modifier.focusRequester(buttonFocus)) { Text("Connect") }
		if (error != null) Text(error, color = RATING_COLOR)
	}
}

@Composable
private fun DiscoverScreen(state: DiscoverState) {
	val grid = rememberLazyGridState()
	val scope = rememberCoroutineScope()
	val tabFocus = remember { FocusRequester() }
	var dialog by remember { mutableStateOf<String?>(null) }
	var opened by remember { mutableStateOf<DiscoverItem?>(null) }

	LaunchedEffect(Unit) {
		state.reload()
		tabFocus.focusSoon()
	}

	// Load the next page a few rows before the end is reached.
	LaunchedEffect(grid, state) {
		snapshotFlow { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
			if (last >= grid.layoutInfo.totalItemsCount - COLUMNS * 3) state.loadMore()
		}
	}

	// Back goes to the top of the list first, so the tabs and filters are one press away from anywhere.
	val scrolled by remember { derivedStateOf { grid.firstVisibleItemIndex > 0 } }
	BackHandler(enabled = scrolled) {
		scope.launch {
			grid.scrollToItem(0)
			tabFocus.focusSoon()
		}
	}

	val sections = if (state.tab == DiscoverTab.ForYou) {
		listOf("Films" to "movie", "Series" to "show", "Anime" to "anime")
			.map { (label, kind) -> label to state.items.filter { it.kind == kind } }
			.filter { it.second.isNotEmpty() }
	} else listOf("" to state.items.toList())

	// Typing happens on the page itself. In a popup, the TV keyboard closing hands the remote to the page behind it.
	if (dialog == "search") {
		val leave = {
			dialog = null
			scope.launch { tabFocus.focusSoon() }
			Unit
		}
		BackHandler(onBack = leave)
		SearchPage(
			tab = state.tab,
			initial = state.filters.query,
			onSearch = { state.change(state.filters.copy(query = it.trim())); leave() },
			onClose = leave,
		)
		return
	}

	LazyVerticalGrid(
		columns = GridCells.Fixed(COLUMNS),
		state = grid,
		contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 4.dp, bottom = 40.dp),
		horizontalArrangement = Arrangement.spacedBy(14.dp),
		verticalArrangement = Arrangement.spacedBy(14.dp),
		modifier = Modifier.fillMaxSize(),
	) {
		item(key = "header", span = { GridItemSpan(maxLineSpan) }) {
			Header(state, tabFocus, onDialog = { dialog = it })
		}

		for ((label, list) in sections) {
			if (label.isNotEmpty()) item(key = "section-$label", span = { GridItemSpan(maxLineSpan) }) {
				Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
			}
			items(list.size, key = { "${list[it].kind}-${list[it].id}" }) { index ->
				PosterCard(list[index], forYou = state.tab == DiscoverTab.ForYou, onClick = { opened = list[index] })
			}
		}

		item(key = "footer", span = { GridItemSpan(maxLineSpan) }) {
			Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
				val error = state.error
				when {
					state.loading -> CircularProgressIndicator()
					error != null -> Text(error, color = RATING_COLOR)
					state.thinking -> Text("ultiarr is still choosing titles for you. This takes a few minutes the first time.", color = JellyfinTheme.colorScheme.listCaption)
					state.items.isEmpty() -> Text("Nothing matches these filters.", color = JellyfinTheme.colorScheme.listCaption)
				}
			}
		}
	}

	when (dialog) {
		"sort" -> OptionDialog(
			title = "Order",
			options = DiscoverOptions.sorts(state.tab),
			selected = setOf(state.filters.sort),
			onPick = { state.change(state.filters.copy(sort = it)); dialog = null },
			onClose = { dialog = null },
		)

		"year" -> OptionDialog(
			title = "Year",
			options = DiscoverOptions.years.mapIndexed { index, range -> Option(index.toString(), range.label) },
			selected = setOf(state.filters.year.toString()),
			onPick = { state.change(state.filters.copy(year = it.toIntOrNull() ?: 0)); dialog = null },
			onClose = { dialog = null },
		)

		"rating" -> OptionDialog(
			title = if (state.tab == DiscoverTab.Anime) "MyAnimeList score" else "IMDb rating",
			options = DiscoverOptions.ratings,
			selected = setOf(state.filters.rating),
			onPick = { state.change(state.filters.copy(rating = it)); dialog = null },
			onClose = { dialog = null },
		)

		"genres" -> {
			// Several genres can be ticked; the list reloads when the dialog closes.
			var picked by remember { mutableStateOf(state.filters.genres) }
			val close = { state.change(state.filters.copy(genres = picked)); dialog = null }
			OptionDialog(
				title = "Genres",
				options = listOf(Option("", "Any genre")) + state.genres.map { Option(it, it) },
				selected = picked.ifEmpty { setOf("") },
				onPick = { picked = if (it.isEmpty()) emptySet() else if (it in picked) picked - it else picked + it },
				onClose = close,
				doneLabel = "Done",
			)
		}

	}

	opened?.let { item ->
		DetailDialog(
			item = state.items.firstOrNull { it.id == item.id && it.kind == item.kind } ?: item,
			state = state,
			onClose = { opened = null },
		)
	}
}

@Composable
private fun Header(state: DiscoverState, tabFocus: FocusRequester, onDialog: (String) -> Unit) {
	val active = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)
	val filters = state.filters

	Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 4.dp)) {
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.focusGroup()) {
			for (tab in DiscoverTab.entries) {
				Button(
					onClick = { state.open(tab) },
					colors = if (tab == state.tab) active else ButtonDefaults.colors(),
					modifier = if (tab == state.tab) Modifier.focusRequester(tabFocus) else Modifier,
				) { Text(tab.label, fontWeight = FontWeight.Bold) }
			}
		}

		if (state.tab == DiscoverTab.ForYou) {
			Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
				Button(onClick = { state.suggestOthers() }) { Text("Suggest others") }
				Text("Picked by ultiarr from what you watched and what is in your library.", color = JellyfinTheme.colorScheme.listCaption)
			}
		} else {
			Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.focusGroup()) {
				Button(onClick = { onDialog("search") }, colors = if (filters.query.isNotEmpty()) active else ButtonDefaults.colors()) {
					Text(if (filters.query.isEmpty()) "Search" else "Search: ${filters.query}", maxLines = 1)
				}
				Button(onClick = { onDialog("sort") }) {
					Text(DiscoverOptions.sorts(state.tab).firstOrNull { it.value == filters.sort }?.label ?: "Order")
				}
				Button(onClick = { onDialog("genres") }, colors = if (filters.genres.isNotEmpty()) active else ButtonDefaults.colors()) {
					Text(
						when (filters.genres.size) {
							0 -> "Genres"
							1 -> filters.genres.first()
							else -> "${filters.genres.size} genres"
						}
					)
				}
				Button(onClick = { onDialog("year") }, colors = if (filters.year != 0) active else ButtonDefaults.colors()) {
					Text(DiscoverOptions.years.getOrNull(filters.year)?.label ?: "Any year")
				}
				Button(onClick = { onDialog("rating") }, colors = if (filters.rating.isNotEmpty()) active else ButtonDefaults.colors()) {
					Text(DiscoverOptions.ratings.firstOrNull { it.value == filters.rating }?.label ?: "Any rating")
				}
				Button(
					onClick = { state.change(filters.copy(hideOwned = !filters.hideOwned)) },
					colors = if (filters.hideOwned) active else ButtonDefaults.colors(),
				) { Text(if (filters.hideOwned) "Hiding what I have" else "Showing what I have") }
			}

			val total = state.total
			val count = state.items.size
			if (count > 0) Text(
				text = when {
					total != null && total > count -> "Showing $count of ${"%,d".format(Locale.US, total)}. More load as you go down."
					state.hasMore -> "Showing $count so far. More load as you go down."
					else -> "$count titles"
				},
				color = JellyfinTheme.colorScheme.listCaption,
				fontSize = 12.sp,
			)
		}
	}
}

@Composable
private fun PosterCard(item: DiscoverItem, forYou: Boolean, onClick: () -> Unit) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	val shape = RoundedCornerShape(8.dp)

	Column(
		modifier = Modifier
			.zIndex(if (focused) 1f else 0f)
			.scale(if (focused) 1.07f else 1f)
			.clickable(interactionSource = interaction, indication = null, onClick = onClick),
	) {
		Box(
			modifier = Modifier
				.fillMaxWidth()
				.aspectRatio(2f / 3f)
				.clip(shape)
				.background(JellyfinTheme.colorScheme.surface)
				.border(3.dp, if (focused) Color.White else Color.Transparent, shape),
		) {
			if (item.poster != null) {
				Poster(item.poster)
			} else {
				Text(item.title, modifier = Modifier.align(Alignment.Center).padding(8.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
			}
			if (item.rating != null) Chip(
				text = "${if (item.kind == "anime") "MAL" else "IMDb"} ${ratingText(item.rating)}",
				background = if (item.kind == "anime") MAL_COLOR else RATING_COLOR,
				color = if (item.kind == "anime") Color.White else Color.Black,
				modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
			)
			if (item.inLibrary != null) Chip(
				text = "In library",
				background = OWNED_COLOR,
				color = Color.White,
				modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
			)
		}
		Text(
			item.title,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			fontSize = 13.sp,
			fontWeight = FontWeight.Bold,
			modifier = Modifier.padding(top = 6.dp),
		)
		Text(
			text = if (forYou && !item.because.isNullOrBlank()) "Like ${item.because}" else metaLine(item),
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			fontSize = 11.sp,
			color = JellyfinTheme.colorScheme.listCaption,
		)
	}
}

/** A poster picture. A failed download is tried again a few times, so a short network hiccup does not leave a blank card. */
@Composable
private fun Poster(url: String) {
	var attempt by remember(url) { mutableStateOf(0) }
	var failed by remember(url) { mutableStateOf(false) }

	LaunchedEffect(url, failed) {
		if (failed && attempt < 4) {
			delay(1500L * (attempt + 1))
			failed = false
			attempt += 1
		}
	}

	key(attempt) {
		AsyncImage(
			model = url,
			contentDescription = null,
			imageLoader = koinInject<ImageLoader>(),
			contentScale = ContentScale.Crop,
			onError = { failed = true },
			modifier = Modifier.fillMaxSize(),
		)
	}
}

@Composable
private fun Chip(text: String, background: Color, color: Color, modifier: Modifier = Modifier) {
	Text(
		text = text,
		color = color,
		fontSize = 10.sp,
		fontWeight = FontWeight.Bold,
		modifier = modifier.background(background, RoundedCornerShape(50)).padding(horizontal = 7.dp, vertical = 2.dp),
	)
}

@Composable
private fun Panel(width: Int, content: @Composable () -> Unit) {
	Box(
		modifier = Modifier
			.width(width.dp)
			.background(JellyfinTheme.colorScheme.surface, RoundedCornerShape(14.dp))
			.padding(20.dp),
	) {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = JellyfinTheme.colorScheme.onBackground)) { content() }
	}
}

/** A list to pick from. Up and down move, OK picks, Back closes. */
@Composable
private fun OptionDialog(
	title: String,
	options: List<Option>,
	selected: Set<String>,
	onPick: (String) -> Unit,
	onClose: () -> Unit,
	doneLabel: String? = null,
) {
	val first = remember { FocusRequester() }
	val start = remember { options.indexOfFirst { it.value in selected }.coerceAtLeast(0) }
	val active = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)

	DialogBase(visible = true, onDismissRequest = onClose) {
		Panel(width = if (doneLabel != null) 470 else 340) {
			Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
				Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
				// The closing button sits beside the list, so it is one press to the right from any row.
				Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					LazyColumn(
						verticalArrangement = Arrangement.spacedBy(6.dp),
						modifier = Modifier.weight(1f).heightIn(max = 340.dp).focusGroup(),
					) {
						items(options, key = { it.value }) { option ->
							val index = options.indexOf(option)
							Button(
								onClick = { onPick(option.value) },
								colors = if (option.value in selected) active else ButtonDefaults.colors(),
								modifier = Modifier.fillMaxWidth().then(if (index == start) Modifier.focusRequester(first) else Modifier),
							) { Text((if (option.value in selected) "✓  " else "") + option.label) }
						}
					}
					if (doneLabel != null) Button(onClick = onClose) { Text(doneLabel) }
				}
			}
		}
		LaunchedEffect(Unit) {
			first.focusSoon()
		}
	}
}

@Composable
private fun SearchPage(tab: DiscoverTab, initial: String, onSearch: (String) -> Unit, onClose: () -> Unit) {
	var query by remember { mutableStateOf(initial) }
	val input = remember { FocusRequester() }
	val go = remember { FocusRequester() }

	LaunchedEffect(Unit) { input.focusSoon() }

	Column(
		verticalArrangement = Arrangement.spacedBy(14.dp),
		modifier = Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 30.dp),
	) {
		Text("Search ${tab.label.lowercase(Locale.US)} by title", fontSize = 22.sp, fontWeight = FontWeight.Bold)
		SearchTextInput(
			query = query,
			onQueryChange = { query = it },
			// Focus has to leave the field when the keyboard is done, or some TVs keep the keyboard up.
			onQuerySubmit = { runCatching { go.requestFocus() } },
			modifier = Modifier.fillMaxWidth().focusRequester(input),
		)
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.focusGroup()) {
			Button(onClick = { onSearch(query) }, modifier = Modifier.focusRequester(go)) { Text("Search") }
			if (initial.isNotEmpty()) Button(onClick = { onSearch("") }) { Text("Clear search") }
			Button(onClick = onClose) { Text("Cancel") }
		}
	}
}

/** One title on a page of its own: what it is about, who made it, its trailer, and the button that adds it. */
@Composable
private fun DetailDialog(item: DiscoverItem, state: DiscoverState, onClose: () -> Unit) {
	val scope = rememberCoroutineScope()
	val context = LocalContext.current
	val primary = remember { FocusRequester() }
	var busy by remember { mutableStateOf(false) }
	var message by remember { mutableStateOf<String?>(null) }
	var failed by remember { mutableStateOf(false) }
	var detail by remember { mutableStateOf<DiscoverDetail?>(null) }
	var lookedUp by remember { mutableStateOf<Picked?>(null) }
	val owned = item.inLibrary != null

	LaunchedEffect(item.kind, item.id) {
		launch { detail = runCatching { state.client.detail(item) }.getOrNull() }
		// The server also knows if the title is already there, under any of its names.
		val picked = runCatching { state.client.pick(item) }.getOrNull() ?: return@LaunchedEffect
		lookedUp = picked
		if (picked.inLibrary != null) state.markAdded(item, picked.inLibrary)
	}

	val add = {
		busy = true
		failed = false
		message = "Looking it up…"
		scope.launch {
			try {
				val picked = lookedUp ?: state.client.pick(item)
				if (picked.inLibrary != null) {
					state.markAdded(item, picked.inLibrary)
					message = "${picked.title} is already in your library."
				} else {
					message = "Adding ${picked.title}…"
					val result = state.client.request(picked)
					failed = !result.ok
					message = result.message.ifBlank { if (result.ok) "Added." else "The request was not accepted." }
					if (result.ok) state.markAdded(item, result.mediaId ?: 0)
				}
			} catch (e: UltiarrException) {
				failed = true
				message = e.message
			} finally {
				busy = false
			}
		}
		Unit
	}

	val playTrailer = { id: String ->
		// Asked for by name: left to Android, the link can go to a placeholder browser that does nothing.
		// A TV without any of these gets told so instead.
		val opened = YOUTUBE_APPS.any { app ->
			val link = if (app == null) "vnd.youtube:$id" else "https://www.youtube.com/watch?v=$id"
			runCatching {
				context.startActivity(
					android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link))
						.setPackage(app)
						.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
				)
			}.isSuccess
		}
		if (!opened) {
			failed = true
			message = "The trailer needs the YouTube app, which is not on this TV."
		}
		Unit
	}

	val d = detail
	val overview = d?.overview ?: lookedUp?.overview ?: item.overview
	val caption = JellyfinTheme.colorScheme.listCaption

	DialogBase(visible = true, onDismissRequest = onClose, scrimColor = Color.Black) {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) {
			Box(Modifier.fillMaxSize().background(Color(0xFF101014))) {
				d?.backdrop?.let { url ->
					AsyncImage(
						model = url,
						contentDescription = null,
						imageLoader = koinInject<ImageLoader>(),
						contentScale = ContentScale.Crop,
						alpha = 0.32f,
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
						Text(item.title, fontSize = 30.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
						val genres = d?.genres?.takeIf { it.isNotEmpty() } ?: item.genres
						if (genres.isNotEmpty()) Text(genres.take(6).joinToString("  ·  "), fontSize = 14.sp, fontWeight = FontWeight.Bold)
						if (!item.because.isNullOrBlank()) {
							Text("Because you watched or have ${item.because}. ${item.why.orEmpty()}", fontSize = 13.sp, color = RATING_COLOR)
						}
						Text(
							text = overview?.takeIf { it.isNotBlank() } ?: if (d == null) "Loading the details…" else "No description is available.",
							fontSize = 14.sp,
							lineHeight = 20.sp,
							maxLines = 6,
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
						message?.let { Text(it, fontSize = 14.sp, color = if (failed) RATING_COLOR else Color.White) }
						Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.focusGroup()) {
							if (!owned) Button(onClick = add, enabled = !busy, modifier = Modifier.focusRequester(primary)) {
								Text(if (failed && message != null && !busy) "Try again" else "Add to library")
							}
							d?.trailer?.let { id ->
								Button(onClick = { playTrailer(id) }, modifier = if (owned) Modifier.focusRequester(primary) else Modifier) { Text("▶  Watch trailer") }
							}
							Button(onClick = onClose, modifier = if (owned && d?.trailer == null) Modifier.focusRequester(primary) else Modifier) {
								Text("Back")
							}
							if (busy) CircularProgressIndicator(Modifier.width(22.dp).height(22.dp))
							if (owned) Chip(text = "In your library", background = OWNED_COLOR, color = Color.White)
						}
						if (!owned && message == null) Text(
							if (item.kind == "movie") "ultiarr finds a good copy and downloads it." else "ultiarr downloads every season and keeps up with new episodes.",
							fontSize = 11.sp,
							color = caption,
						)
					}
				}
			}
		}
		LaunchedEffect(owned, d?.trailer) {
			primary.focusSoon()
		}
	}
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

/** Focus can only be given once the target is on screen, which may be a frame or two after it is asked for. */
private suspend fun FocusRequester.focusSoon() {
	repeat(30) {
		awaitFrame()
		if (runCatching { requestFocus() }.isSuccess) return
	}
}

private fun ratingText(rating: Double): String = String.format(Locale.US, if (rating >= 10) "%.0f" else "%.1f", rating)

private fun compact(number: Double): String = when {
	number >= 1_000_000 -> String.format(Locale.US, "%.1fM", number / 1_000_000)
	number >= 1_000 -> String.format(Locale.US, "%.0fK", number / 1_000)
	else -> String.format(Locale.US, "%.0f", number)
}

private fun metaLine(item: DiscoverItem): String = listOfNotNull(
	item.year?.toString(),
	item.votes?.let { "${compact(it)} ${if (item.kind == "anime") "members" else "votes"}" },
).joinToString(" · ")
