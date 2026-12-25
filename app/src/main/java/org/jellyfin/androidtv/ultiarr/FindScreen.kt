package org.jellyfin.androidtv.ultiarr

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.fragment.compose.content
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.data.service.BackgroundService
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.search.SearchFragment
import org.jellyfin.androidtv.ui.search.composable.SearchTextInput
import org.jellyfin.androidtv.ui.search.composable.SearchVoiceInput
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.androidtv.util.speech.rememberSpeechRecognizerAvailability
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.personsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import timber.log.Timber

private class FoundRow(val key: String, val title: String, val home: List<BaseItemDto> = emptyList(), val found: List<DiscoverItem> = emptyList(), val wide: Boolean = false)

/** One search over everything: the library first, then what could be added to it. */
internal class FindState(private val scope: CoroutineScope, private val api: ApiClient, private val findClient: suspend () -> UltiarrClient?) {
	var query by mutableStateOf("")
		private set
	private var home by mutableStateOf<List<FoundRow>>(emptyList())
	private var away by mutableStateOf<List<FoundRow>>(emptyList())
	private var ideas by mutableStateOf<List<FoundRow>>(emptyList())
	var searchingHome by mutableStateOf(false)
		private set
	var searchingAway by mutableStateOf(false)
		private set
	var trouble by mutableStateOf<String?>(null)
		private set
	var focus by mutableStateOf<Pair<String, String>?>(null)
	val list = LazyListState()
	private val rowStates = HashMap<String, LazyListState>()
	private var job: Job? = null
	private var asked by mutableStateOf("")

	internal fun rowState(key: String) = rowStates.getOrPut(key) { LazyListState() }
	private val rows get() = if (asked.isEmpty()) ideas else home + away

	/** Rows as the screen draws them. */
	internal fun shown(): List<Any> = rows
	val empty get() = rows.isEmpty()
	val done get() = asked.isNotEmpty() && !searchingHome && !searchingAway

	fun start() {
		if (ideas.isEmpty()) scope.launch {
			val picks = runCatching { findClient()?.recommendations()?.items?.filter { it.inLibrary == null }?.take(30) }.getOrNull().orEmpty()
			if (picks.isNotEmpty()) ideas = listOf(FoundRow("ideas", "You might like", found = picks))
		}
	}

	fun type(text: String, now: Boolean = false) {
		query = text
		val wanted = text.trim()
		if (wanted == asked) return
		job?.cancel()
		job = scope.launch {
			// The first letters match half of everything, so a short pause in the typing is waited for.
			if (!now) delay(500)
			asked = wanted
			focus = null
			rowStates.clear()
			trouble = null
			home = emptyList()
			away = emptyList()
			if (wanted.isEmpty()) {
				searchingHome = false
				searchingAway = false
				return@launch
			}
			searchingHome = true
			searchingAway = true
			list.scrollToItem(0)
			launch { home = searchHome(wanted); searchingHome = false }
			launch { away = searchAway(wanted); searchingAway = false }
		}
	}

	private suspend fun searchHome(text: String): List<FoundRow> = withContext(Dispatchers.IO) {
		coroutineScope {
			val groups = listOf(
				Triple("titles", "In your library", setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.BOX_SET)),
				Triple("episodes", "Episodes", setOf(BaseItemKind.EPISODE)),
				Triple("music", "Music", setOf(BaseItemKind.MUSIC_ARTIST, BaseItemKind.MUSIC_ALBUM, BaseItemKind.AUDIO, BaseItemKind.PLAYLIST)),
				Triple("other", "Videos, channels and photos", setOf(BaseItemKind.VIDEO, BaseItemKind.LIVE_TV_CHANNEL, BaseItemKind.LIVE_TV_PROGRAM, BaseItemKind.PHOTO, BaseItemKind.PHOTO_ALBUM)),
			).map { (key, title, kinds) ->
				async {
					runCatching {
						api.itemsApi.getItems(searchTerm = text, includeItemTypes = kinds, recursive = true, limit = 40, fields = ItemRepository.browseFields, imageTypeLimit = 1, enableTotalRecordCount = false).content.items
					}.map { FoundRow(key, title, home = it, wide = key == "episodes") }
				}
			}
			val people = async {
				runCatching { api.personsApi.getPersons(searchTerm = text, limit = 20).content.items }.map { FoundRow("people", "People", home = it) }
			}
			val results = (groups.take(1) + people + groups.drop(1)).awaitAll()
			if (results.all { it.isFailure }) {
				Timber.w(results.first().exceptionOrNull(), "Could not search the library")
				trouble = "Jellyfin could not be reached."
			}
			results.mapNotNull { it.getOrNull() }.filter { it.home.isNotEmpty() }
		}
	}

	private suspend fun searchAway(text: String): List<FoundRow> = coroutineScope {
		val client = findClient()
		if (client == null) {
			trouble = "ultiarr did not answer, so only your library was searched."
			return@coroutineScope emptyList()
		}
		val results = listOf("movie" to "Films you can add", "show" to "Series you can add", "anime" to "Anime you can add").map { (kind, title) ->
			async {
				runCatching {
					FoundRow(kind, title, found = client.discover(mapOf("kind" to kind, "q" to text, "sort" to "popular", "hide" to "1")).items.take(40))
				}
			}
		}.awaitAll()
		if (results.all { it.isFailure }) trouble = results.first().exceptionOrNull()?.message
		// A series that is also anime would stand in two rows.
		val series = results[1].getOrNull()?.found.orEmpty().map { it.title.lowercase() to it.year }.toSet()
		results.mapNotNull { it.getOrNull() }
			.map { row -> if (row.key == "anime") FoundRow(row.key, row.title, found = row.found.filter { (it.title.lowercase() to it.year) !in series }) else row }
			.filter { it.found.isNotEmpty() }
	}
}

class FindFragment : Fragment() {
	private val api by inject<ApiClient>()
	private val backgroundService by inject<BackgroundService>()
	private val state by lazy { FindState(lifecycleScope, api) { UltiarrClient.find(requireContext(), api.baseUrl) } }

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		state.start()
		arguments?.getString(SearchFragment.EXTRA_QUERY)?.takeIf { it.isNotBlank() }?.let { state.type(it, now = true) }
	}

	override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) = content {
		ProvideTextStyle(JellyfinTheme.typography.default.copy(color = Color.White)) { FindScreen(state) }
	}

	override fun onResume() {
		super.onResume()
		backgroundService.clearBackgrounds()
	}
}

@Composable
private fun FindScreen(state: FindState) {
	val api = koinInject<ApiClient>()
	val navigation = koinInject<NavigationRepository>()
	val scope = rememberCoroutineScope()
	val field = remember { FocusRequester() }
	val results = remember { FocusRequester() }
	val voice = rememberSpeechRecognizerAvailability()
	var menu by remember { mutableStateOf<BaseItemDto?>(null) }
	var typing by remember { mutableStateOf(false) }
	@Suppress("UNCHECKED_CAST")
	val rows = state.shown() as List<FoundRow>
	val focus = state.focus
	val focused = focus?.let { (row, _) -> rows.firstOrNull { it.key == row } }

	LaunchedEffect(Unit) {
		// Coming back from a title goes to its card; the keyboard only opens on the first visit.
		if (state.focus != null) results.take() else if (state.query.isEmpty()) field.take()
	}
	// The keyboard was closed before the results were there: the remote goes to them once they are.
	var waiting by remember { mutableStateOf(state.query.isNotEmpty() && state.focus == null) }
	val first = rows.firstOrNull()?.let { it.key to (it.home.firstOrNull()?.id?.toString() ?: it.found.first().let { f -> "${f.kind}-${f.id}" }) }
	LaunchedEffect(waiting, first, state.searchingHome) {
		if (waiting && first != null && !state.searchingHome) {
			state.focus = first
			if (results.take()) waiting = false
		}
	}
	BackHandler(enabled = !typing && focus != null && state.query.isNotEmpty()) {
		scope.launch {
			state.list.scrollToItem(0)
			state.focus = null
			field.take()
		}
	}

	Box(Modifier.fillMaxSize()) {
		Backdrop(focus?.let { (_, card) ->
			focused?.home?.firstOrNull { it.id.toString() == card }?.backdropUrl(api) ?: backdropOf(focused?.found?.firstOrNull { "${it.kind}-${it.id}" == card }?.imdb)
		})
		Column(Modifier.fillMaxSize()) {
			MainToolbar(MainToolbarActiveButton.Search)
			Row(
				horizontalArrangement = Arrangement.spacedBy(12.dp),
				verticalAlignment = Alignment.CenterVertically,
				modifier = Modifier.padding(start = EDGE, end = EDGE, top = 6.dp, bottom = 14.dp).focusGroup(),
			) {
				if (voice) SearchVoiceInput(
					onQueryChange = { state.type(it) },
					onQuerySubmit = { state.type(state.query, now = true); waiting = true },
				)
				SearchTextInput(
					query = state.query,
					onQueryChange = { state.type(it) },
					// Focus has to leave the field when the keyboard is done, or some TVs keep the keyboard up.
					onQuerySubmit = {
						state.type(state.query, now = true)
						waiting = true
						if (first != null) { state.focus = first; runCatching { results.requestFocus() } }
					},
					modifier = Modifier.weight(1f).focusRequester(field).onFocusChanged { typing = it.isFocused },
				)
			}
			if (state.empty) Box(Modifier.fillMaxWidth().padding(top = 60.dp), contentAlignment = Alignment.Center) {
				if (state.searchingHome || state.searchingAway) Spinner()
				else Text(
					state.trouble ?: if (state.done) "Nothing was found for \"${state.query}\"." else "Search your library and everything you could add to it.",
					fontSize = 15.sp, color = DIM_TEXT,
				)
			}
			PinnedScroll(lead = 34.dp) {
				LazyColumn(
					state = state.list,
					verticalArrangement = Arrangement.spacedBy(12.dp),
					contentPadding = PaddingValues(top = 4.dp, bottom = 200.dp),
					modifier = Modifier.fillMaxSize(),
				) {
					items(rows, key = { it.key }) { row ->
						val here = focus?.takeIf { it.first == row.key }?.second
						if (row.home.isNotEmpty()) CardRow(row.title, row.home, { it.id.toString() }, state.rowState(row.key), focusKey = here, focusRequester = results) { item, modifier ->
							LibraryCard(item, modifier, wide = row.wide, width = if (row.wide) 200.dp else 112.dp, onFocus = { state.focus = row.key to item.id.toString() }, onMenu = { menu = item })
						} else CardRow(row.title, row.found, { "${it.kind}-${it.id}" }, state.rowState(row.key), focusKey = here, focusRequester = results) { item, modifier ->
							FoundCard(item, { navigation.navigate(TitleFragment.of(item)) }, modifier, onFocus = { state.focus = row.key to "${item.kind}-${item.id}" })
						}
					}
					if (!state.empty) item(key = "note") {
						val note = if (state.searchingAway) "Looking for more you could add…" else state.trouble
						if (note != null) Text(note, fontSize = 13.sp, color = DIM_TEXT, modifier = Modifier.padding(start = EDGE))
					}
				}
			}
		}
	}
	menu?.let { item -> ItemMenu(item, onClose = { menu = null }, onChanged = {}) }
}
