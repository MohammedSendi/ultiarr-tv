package org.jellyfin.androidtv.ultiarr

import android.os.Bundle
import android.view.KeyEvent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.compose.AsyncImage
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.auth.repository.UserRepository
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
internal val EDGE = 48.dp
internal val RATING_COLOR = Color(0xFFF5C518)
internal val MAL_COLOR = Color(0xFF4F74C8)
/** Marks what is switched on (the open tab, a filter in use), so it reads apart from where the remote's focus is. */
internal val ACCENT_COLOR = Color(0xFF6A5AE0)
internal val OWNED_COLOR = Color(0xFF2E9E5B)

/** Browse and request films, series and anime through the ultiarr server, with a TV remote. */
class DiscoverFragment : Fragment() {
	// The state belongs to the page, not to its view, so the tab, filters and list survive a visit to another page.
	private var state: DiscoverState? = null

	override fun onCreateView(
		inflater: LayoutInflater,
		container: ViewGroup?,
		savedInstanceState: Bundle?,
	) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = JellyfinTheme.colorScheme.onBackground)) {
			Column(Modifier.fillMaxSize()) {
				MainToolbar(MainToolbarActiveButton.Discover)
				WithUltiarr { client ->
					DiscoverScreen(remember(client) {
						state?.takeIf { it.client.baseUrl == client.baseUrl } ?: DiscoverState(lifecycleScope, client).also { state = it }
					})
				}
			}
		}
	}
}

/** Finds the ultiarr server, asking for its address only when it is not next to Jellyfin. */
@Composable
internal fun WithUltiarr(content: @Composable (UltiarrClient) -> Unit) {
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	val scope = rememberCoroutineScope()
	var client by remember { mutableStateOf<UltiarrClient?>(null) }
	var searching by remember { mutableStateOf(true) }
	var setupError by remember { mutableStateOf<String?>(null) }
	var typed by remember { mutableStateOf<String?>(null) }

	LaunchedEffect(Unit) {
		client = UltiarrClient.find(context, api.baseUrl)
		searching = false
		// The network of a TV that just woke up, or a server that restarts, needs a moment: it goes on by itself.
		while (client == null) {
			delay(5000)
			if (!searching && typed == null) UltiarrClient.find(context, api.baseUrl)?.let { client = it }
		}
	}

	val current = client
	when {
		current != null -> content(current)
		searching -> Centered { Spinner() }
		else -> ServerSetup(
			initial = typed ?: UltiarrClient.savedUrl(context).orEmpty(),
			error = setupError,
			known = UltiarrClient.savedUrl(context),
			onConnect = { input ->
				typed = input
				val url = UltiarrClient.normalize(input)
				if (url == null) {
					setupError = "Type the address of your ultiarr server, for example 192.168.1.5:8787."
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
internal fun Centered(content: @Composable () -> Unit) {
	Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

/** Something went wrong, with a button to try again, so the remote has somewhere to go. */
@Composable
internal fun Trouble(text: String, modifier: Modifier = Modifier, onRetry: () -> Unit) {
	Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
		Text(text, color = RATING_COLOR)
		Button(onClick = onRetry, modifier = modifier) { Text("Try again") }
	}
}

@Composable
private fun ServerSetup(initial: String, error: String?, known: String?, onConnect: (String) -> Unit) {
	var address by remember { mutableStateOf(initial) }
	val buttonFocus = remember { FocusRequester() }
	val fieldFocus = remember { FocusRequester() }
	// With a known address there is nothing to type, so the keyboard stays away.
	LaunchedEffect(Unit) { if (known != null) buttonFocus.focusSoon() else fieldFocus.focusSoon() }

	Column(
		modifier = Modifier.fillMaxSize().padding(horizontal = 160.dp, vertical = 40.dp),
		verticalArrangement = Arrangement.spacedBy(14.dp),
	) {
		Text("Connect to ultiarr", fontSize = 24.sp, fontWeight = FontWeight.Bold)
		Text(
			if (known != null) "Your ultiarr server at $known does not answer. It is tried again every few seconds. Check that it is running, or type another address."
			else "This page gets its lists from your ultiarr server. It was not found next to Jellyfin, so type its address.",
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
	val grid = state.grid
	val scope = rememberCoroutineScope()
	val tabFocus = remember { FocusRequester() }
	val cardFocus = remember { FocusRequester() }
	val users = koinInject<UserRepository>()
	val person by remember { users.currentUser.filterNotNull() }.collectAsState(users.currentUser.value)
	var dialog by remember { mutableStateOf<String?>(null) }
	var opened by remember { mutableStateOf<DiscoverItem?>(null) }

	LaunchedEffect(state, person?.id) { state.start(person?.id) }
	// The remote starts on the open tab, and after coming back on the poster it was on.
	LaunchedEffect(state.handOver) {
		if (state.focus != null && cardFocus.focusSoon()) return@LaunchedEffect
		if (grid.firstVisibleItemIndex > 0) grid.scrollToItem(0)
		tabFocus.focusSoon()
	}

	// Load the next page a few rows before the end is reached.
	LaunchedEffect(grid, state) {
		// Also looked at when a page has come in: it may not have filled the screen.
		snapshotFlow { !state.loading && (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= state.items.size - COLUMNS * 3 }.collect { near ->
			if (near) state.loadMore()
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
			Header(state, person?.name, tabFocus, onDialog = { dialog = it }, modifier = Modifier.onFocusChanged { if (it.hasFocus) state.focus = null })
		}

		for ((label, list) in sections) {
			if (label.isNotEmpty()) item(key = "section-$label", span = { GridItemSpan(maxLineSpan) }) {
				Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
			}
			items(list.size, key = { list[it].key }) { index ->
				val item = list[index]
				PosterCard(
					item, forYou = state.tab == DiscoverTab.ForYou, onClick = { opened = item },
					modifier = (if (item.key == state.focus) Modifier.focusRequester(cardFocus) else Modifier).onFocusChanged { if (it.hasFocus) state.focus = item.key },
				)
			}
		}

		item(key = "footer", span = { GridItemSpan(maxLineSpan) }) {
			Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
				val error = state.error
				when {
					state.loading -> Spinner()
					error != null -> Trouble(error) {
						state.retry()
						// The button goes away: back to the last poster, or to the tabs when there is none.
						scope.launch { if (state.focus == null || !cardFocus.focusSoon()) tabFocus.focusSoon() }
					}
					state.thinking -> Text(
						if (state.items.isEmpty()) "ultiarr is choosing titles for you. This takes a few minutes the first time. They appear here by themselves."
						else "ultiarr is choosing new titles for you. They appear here by themselves.",
						color = JellyfinTheme.colorScheme.listCaption,
					)
					state.items.isEmpty() && state.tab == DiscoverTab.ForYou -> Text("There are no suggestions right now.", color = JellyfinTheme.colorScheme.listCaption)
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
		DialogBase(visible = true, onDismissRequest = { opened = null }, scrimColor = Color.Black) {
			TitlePage(
				item = state.items.firstOrNull { it.key == item.key } ?: item,
				client = state.client,
				onClose = { opened = null },
				onAdded = { state.markAdded(item, it) },
			)
		}
	}
}

@Composable
private fun Header(state: DiscoverState, person: String?, tabFocus: FocusRequester, onDialog: (String) -> Unit, modifier: Modifier = Modifier) {
	val active = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)
	val filters = state.filters

	Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = modifier.padding(bottom = 4.dp)) {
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
				Text(
					if (state.thinking && state.items.isNotEmpty()) "ultiarr is choosing new titles for you. They appear here by themselves."
					else "Picked for ${person ?: "you"}, going by what was finished, given up and marked as a favourite.",
					color = JellyfinTheme.colorScheme.listCaption,
				)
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

			if (state.items.isNotEmpty()) Text(
				text = countLine(state.items.size, state.total, state.hasMore),
				color = JellyfinTheme.colorScheme.listCaption,
				fontSize = 12.sp,
			)
		}
	}
}

@Composable
private fun PosterCard(item: DiscoverItem, forYou: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	val shape = RoundedCornerShape(8.dp)

	Column(
		modifier = modifier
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
internal fun Poster(url: String) {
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
internal fun Chip(text: String, background: Color, color: Color, modifier: Modifier = Modifier) {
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
internal fun OptionDialog(
	title: String,
	options: List<Option>,
	selected: Set<String>,
	onPick: (String) -> Unit,
	onClose: () -> Unit,
	doneLabel: String? = null,
	note: String? = null,
	width: Int = if (doneLabel != null) 470 else 340,
	/** Back, when that is not the same as the closing button. */
	onDismiss: () -> Unit = onClose,
) {
	val first = remember { FocusRequester() }
	val start = remember { options.indexOfFirst { it.value in selected }.coerceAtLeast(0) }
	val active = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)

	// Opened by holding OK, the key is still down: nothing is picked until it has been let go.
	var armed by remember { mutableStateOf(false) }
	DialogBase(
		visible = true,
		onDismissRequest = onDismiss,
		modifier = Modifier.onPreviewKeyEvent { event ->
			val key = event.nativeKeyEvent
			val held = !armed && (key.repeatCount > 0 || key.action == KeyEvent.ACTION_UP)
			if (!held || key.action == KeyEvent.ACTION_UP) armed = true
			held && key.keyCode != KeyEvent.KEYCODE_BACK
		},
	) {
		Panel(width = width) {
			Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
				Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
				if (note != null) Text(note, fontSize = 14.sp, lineHeight = 20.sp, color = DIM_TEXT)
				// The closing button sits beside the list, so it is one press to the right from any row.
				Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					LazyColumn(
						// The choice in use may be far down, and only what is on screen can get the focus.
						state = rememberLazyListState((start - 2).coerceAtLeast(0)),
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

/** Focus can only be given once the target is on screen, which may be a frame or two after it is asked for. False when it never came. */
internal suspend fun FocusRequester.focusSoon(): Boolean {
	repeat(30) {
		awaitFrame()
		// A target that is not there gives false, not an exception.
		if (runCatching { requestFocus() }.getOrDefault(false)) return true
	}
	return false
}

internal fun ratingText(rating: Double): String = String.format(Locale.US, if (rating >= 10) "%.0f" else "%.1f", rating)

internal fun compact(number: Double): String = when {
	number >= 1_000_000 -> String.format(Locale.US, "%.1fM", number / 1_000_000)
	number >= 1_000 -> String.format(Locale.US, "%.0fK", number / 1_000)
	else -> String.format(Locale.US, "%.0f", number)
}

private fun metaLine(item: DiscoverItem): String = listOfNotNull(
	item.year?.toString(),
	item.votes?.let { "${compact(it)} ${if (item.kind == "anime") "members" else "votes"}" },
).joinToString(" · ")
