package org.jellyfin.androidtv.ultiarr

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.jellyfin.androidtv.constant.Extras
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.data.service.BackgroundService
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.genresApi
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.ItemFilter
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.util.Locale

private const val COLUMNS = 7
private const val PAGE = 84

private enum class Order(val label: String, val by: ItemSortBy, val direction: SortOrder) {
	Name("By name", ItemSortBy.SORT_NAME, SortOrder.ASCENDING),
	Added("Newly added", ItemSortBy.DATE_CREATED, SortOrder.DESCENDING),
	Released("Newest first", ItemSortBy.PREMIERE_DATE, SortOrder.DESCENDING),
	Oldest("Oldest first", ItemSortBy.PREMIERE_DATE, SortOrder.ASCENDING),
	Rating("Best rated", ItemSortBy.COMMUNITY_RATING, SortOrder.DESCENDING),
	Random("Surprise me", ItemSortBy.RANDOM, SortOrder.ASCENDING),
}

private data class Show(
	val order: Order,
	val genres: Set<String> = emptySet(),
	val letter: String = "",
	val unwatched: Boolean = false,
	val favorites: Boolean = false,
)

/** A library or a collection, and the part of it that has been loaded. */
internal class LibraryState(private val context: Context, private val scope: CoroutineScope, private val api: ApiClient, val folder: BaseItemDto) {
	val set = folder.type == BaseItemKind.BOX_SET
	val grid = LazyGridState()
	val items = mutableStateListOf<BaseItemDto>()
	var total by mutableStateOf(0)
		private set
	var loading by mutableStateOf(false)
		private set
	var error by mutableStateOf(false)
		private set
	var genres by mutableStateOf<List<String>>(emptyList())
		private set
	private var showing by mutableStateOf(Show(savedOrder()))
	var focus by mutableStateOf<String?>(null)
	private var job: Job? = null

	private val prefs get() = context.getSharedPreferences("ultiarr", Context.MODE_PRIVATE)
	// A collection reads best in the order its parts came out.
	private fun savedOrder() = if (folder.type == BaseItemKind.BOX_SET) Order.Oldest
	else prefs.getString("order-${folder.id}", null)?.let { name -> Order.entries.firstOrNull { it.name == name } } ?: Order.Name

	val order get() = showing.order.name
	val orders get() = Order.entries.map { Option(it.name, it.label) }
	val orderLabel get() = showing.order.label
	val picked get() = showing.genres
	val letter get() = showing.letter
	val unwatched get() = showing.unwatched
	val favorites get() = showing.favorites
	val narrowed get() = showing.copy(order = Order.Name) != Show(Order.Name)

	fun sort(name: String) {
		val next = Order.entries.first { it.name == name }
		if (!set && next != Order.Random) prefs.edit { putString("order-${folder.id}", next.name) }
		// Asking for another surprise is a new order each time.
		change(showing.copy(order = next), again = next == Order.Random)
	}

	fun pick(genres: Set<String>) = change(showing.copy(genres = genres))
	fun startWith(letter: String) = change(showing.copy(letter = letter))
	fun toggleUnwatched() = change(showing.copy(unwatched = !showing.unwatched))
	fun toggleFavorites() = change(showing.copy(favorites = !showing.favorites))
	fun clear() = change(Show(showing.order))

	private fun change(next: Show, again: Boolean = false) {
		if (next == showing && !again) return
		showing = next
		reload()
	}

	fun reload() {
		job?.cancel()
		items.clear()
		total = 0
		focus = null
		job = scope.launch {
			grid.scrollToItem(0)
			fetch()
		}
	}

	fun loadMore() {
		if (loading || error || items.size >= total) return
		job = scope.launch { fetch() }
	}

	/** After an error: goes on where it stopped. */
	fun retry() {
		if (loading) return
		if (items.isEmpty()) return reload()
		error = false
		loadMore()
	}

	/** After coming back: what was watched has changed, the list itself stays where it is. */
	fun refresh() {
		if (items.isEmpty()) return if (!loading) reload() else Unit
		if (loading) return
		scope.launch {
			runCatching {
				val ids = grid.layoutInfo.visibleItemsInfo.mapNotNull { info -> items.firstOrNull { it.id.toString() == info.key } }.map { it.id }.ifEmpty { items.take(PAGE / 2).map { it.id } }
				val fresh = withContext(Dispatchers.IO) { api.itemsApi.getItems(ids = ids, fields = ItemRepository.browseFields).content.items }.associateBy { it.id }
				for (i in items.indices) fresh[items[i].id]?.let { items[i] = it }
			}.onFailure { Timber.w(it, "Could not refresh the library") }
		}
	}

	private suspend fun fetch() {
		val mine = currentCoroutineContext()[Job]
		loading = true
		error = false
		try {
			val show = showing
			val kinds = when {
				set -> null
				folder.collectionType == CollectionType.MOVIES -> setOf(BaseItemKind.MOVIE)
				folder.collectionType == CollectionType.TVSHOWS -> setOf(BaseItemKind.SERIES)
				folder.collectionType == CollectionType.BOXSETS -> setOf(BaseItemKind.BOX_SET)
				else -> null
			}
			val reply = withContext(Dispatchers.IO) {
				api.itemsApi.getItems(
					parentId = folder.id,
					includeItemTypes = kinds,
					recursive = kinds != null,
					sortBy = setOf(show.order.by, ItemSortBy.SORT_NAME),
					sortOrder = setOf(show.order.direction, SortOrder.ASCENDING),
					genres = show.genres.takeIf { it.isNotEmpty() },
					nameStartsWith = show.letter.takeIf { it.isNotEmpty() && it != "#" },
					nameLessThan = "A".takeIf { show.letter == "#" },
					filters = listOfNotNull(ItemFilter.IS_UNPLAYED.takeIf { show.unwatched }, ItemFilter.IS_FAVORITE.takeIf { show.favorites }).takeIf { it.isNotEmpty() },
					fields = ItemRepository.browseFields,
					imageTypeLimit = 1,
					startIndex = items.size,
					// A random order is different each time it is asked for, so it is one page only.
					limit = PAGE,
				).content
			}
			val known = items.map { it.id }.toHashSet()
			items.addAll(reply.items.filter { known.add(it.id) })
			total = if (show.order == Order.Random || reply.items.isEmpty()) items.size else reply.totalRecordCount
			if (genres.isEmpty() && !set) runCatching {
				genres = withContext(Dispatchers.IO) { api.genresApi.getGenres(parentId = folder.id, includeItemTypes = kinds, sortBy = setOf(ItemSortBy.SORT_NAME)).content.items }.mapNotNull { it.name }.distinct()
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			Timber.w(e, "Could not load the library")
			error = true
		} finally {
			// Not when another list is being loaded by now.
			if (job === mine || job?.isActive != true) loading = false
		}
	}
}

class LibraryFragment : Fragment() {
	private val api by inject<ApiClient>()
	private val backgroundService by inject<BackgroundService>()
	private val folder by lazy { Json.decodeFromString<BaseItemDto>(requireArguments().getString(Extras.Folder)!!) }
	private val state by lazy { LibraryState(requireContext().applicationContext, lifecycleScope, api, folder) }

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) { LibraryScreen(state) }
	}

	override fun onResume() {
		super.onResume()
		backgroundService.clearBackgrounds()
		state.refresh()
	}
}

@Composable
private fun LibraryScreen(state: LibraryState) {
	val api = org.koin.compose.koinInject<ApiClient>()
	val scope = rememberCoroutineScope()
	val cards = remember { FocusRequester() }
	val header = remember { FocusRequester() }
	var dialog by remember { mutableStateOf<String?>(null) }
	var menu by remember { mutableStateOf<BaseItemDto?>(null) }
	val items = state.items

	// The remote starts on the first poster; filters are one press up.
	LaunchedEffect(items.isNotEmpty(), state.order) {
		if (items.isEmpty()) return@LaunchedEffect
		if (state.focus == null) state.focus = items.first().id.toString()
		if (dialog == null) cards.take()
	}
	LaunchedEffect(state.loading, items.isEmpty()) { if (!state.loading && items.isEmpty()) header.take() }
	LaunchedEffect(state) {
		snapshotFlow { state.grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
			if (last >= state.grid.layoutInfo.totalItemsCount - COLUMNS * 4) state.loadMore()
		}
	}
	val scrolled by remember { derivedStateOf { state.grid.firstVisibleItemIndex > 0 } }
	BackHandler(enabled = scrolled) {
		scope.launch {
			state.grid.scrollToItem(0)
			header.take()
		}
	}

	Box(Modifier.fillMaxSize()) {
		Backdrop(if (state.set) state.folder.backdropUrl(api) else null)
		Column(Modifier.fillMaxSize()) {
			MainToolbar(MainToolbarActiveButton.Library, library = state.folder.id)
			GentleScroll(lead = 64.dp, trail = 24.dp) {
				LazyVerticalGrid(
					columns = GridCells.Fixed(COLUMNS),
					state = state.grid,
					contentPadding = PaddingValues(start = EDGE, end = EDGE, top = 8.dp, bottom = 48.dp),
					horizontalArrangement = Arrangement.spacedBy(14.dp),
					verticalArrangement = Arrangement.spacedBy(16.dp),
					modifier = Modifier.fillMaxSize(),
				) {
					item(key = "header", span = { GridItemSpan(maxLineSpan) }) { LibraryHeader(state, header) { dialog = it } }
					items(items.size, key = { items[it].id.toString() }) { index ->
						val item = items[index]
						val key = item.id.toString()
						LibraryCard(
							item, width = null, onFocus = { state.focus = key }, onMenu = { menu = item },
							modifier = if (key == state.focus) Modifier.focusRequester(cards) else Modifier,
						)
					}
					item(key = "footer", span = { GridItemSpan(maxLineSpan) }) {
						Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
							when {
								state.loading -> Spinner()
								state.error -> Trouble("Jellyfin could not be reached.") {
								state.retry()
								scope.launch { if (state.focus == null || !cards.take()) header.take() }
							}
								items.isEmpty() -> Text(if (state.narrowed) "Nothing here matches." else "Nothing here yet.", color = DIM_TEXT)
							}
						}
					}
				}
			}
		}
	}

	val close = { dialog = null; scope.launch { header.take() }; Unit }
	when (dialog) {
		"sort" -> OptionDialog("Order", state.orders, setOf(state.order), onPick = { dialog = null; state.sort(it) }, onClose = close)
		"letter" -> OptionDialog(
			"Titles that start with",
			listOf(Option("", "Any letter")) + ('A'..'Z').map { Option("$it", "$it") } + Option("#", "0–9"),
			setOf(state.letter), onPick = { dialog = null; state.startWith(it) }, onClose = close,
		)

		"genres" -> {
			var picked by remember { mutableStateOf(state.picked) }
			OptionDialog(
				"Genres",
				listOf(Option("", "Any genre")) + state.genres.map { Option(it, it) },
				picked.ifEmpty { setOf("") },
				onPick = { picked = if (it.isEmpty()) emptySet() else if (it in picked) picked - it else picked + it },
				onClose = { close(); state.pick(picked) },
				doneLabel = "Done",
			)
		}
	}
	menu?.let { item -> ItemMenu(item, onClose = { menu = null }, onChanged = { state.refresh() }) }
}

@Composable
private fun LibraryHeader(state: LibraryState, first: FocusRequester, open: (String) -> Unit) {
	val on = ButtonDefaults.colors(containerColor = ACCENT_COLOR, contentColor = Color.White)
	val off = ButtonDefaults.colors()
	Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(bottom = 2.dp)) {
		Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) {
			Text(state.folder.name.orEmpty(), fontSize = 26.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
			if (state.total > 0) Text("%,d titles".format(Locale.US, state.total), fontSize = 13.sp, color = DIM_TEXT, modifier = Modifier.padding(bottom = 4.dp))
		}
		if (state.set) state.folder.overview?.takeIf { it.isNotBlank() }?.let {
			Text(it, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.6f))
		}
		Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.focusGroup()) {
			Button(onClick = { open("sort") }, modifier = Modifier.focusRequester(first)) { Text(state.orderLabel) }
			if (state.genres.isNotEmpty()) Button(onClick = { open("genres") }, colors = if (state.picked.isNotEmpty()) on else off) {
				Text(when (state.picked.size) { 0 -> "Genres"; 1 -> state.picked.first(); else -> "${state.picked.size} genres" })
			}
			if (!state.set) Button(onClick = { open("letter") }, colors = if (state.letter.isNotEmpty()) on else off) {
				Text(if (state.letter.isEmpty()) "A–Z" else if (state.letter == "#") "0–9" else "Starts with ${state.letter}")
			}
			Button(onClick = { state.toggleUnwatched() }, colors = if (state.unwatched) on else off) { Text("Not watched") }
			Button(onClick = { state.toggleFavorites() }, colors = if (state.favorites) on else off) { Text("Favourites") }
			if (state.narrowed) Button(onClick = { state.clear() }) { Text("Show all") }
		}
	}
}
