package org.jellyfin.androidtv.ultiarr

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.scale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.constant.HomeSectionType
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.data.repository.NotificationsRepository
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.androidtv.preference.UserSettingPreferences
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbar
import org.jellyfin.androidtv.ui.shared.toolbar.MainToolbarActiveButton
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.liveTvApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.CollectionType
import org.jellyfin.sdk.model.api.MediaType
import org.koin.compose.koinInject
import timber.log.Timber

/** A card on the home screen: something on Jellyfin, something to add, or something that comes out soon. */
internal sealed interface HomeEntry {
	val key: String

	class Library(val item: BaseItemDto) : HomeEntry {
		override val key = item.id.toString()
	}

	class Found(val item: DiscoverItem) : HomeEntry {
		override val key = "${item.kind}-${item.id}"
	}

	class Coming(val entry: CalendarEntry) : HomeEntry {
		override val key = "${entry.mediaId}-${entry.season}-${entry.episode}"
	}
}

internal class HomeRow(val key: String, val title: String, val entries: List<HomeEntry>, val wide: Boolean = false)

/** What the home screen shows. It outlives the view, so coming back from a page finds everything as it was. */
internal class HomeState(
	private val scope: CoroutineScope,
	private val api: ApiClient,
	private val views: UserViewsRepository,
	private val sections: UserSettingPreferences,
	private val preferences: UserPreferences,
	private val user: () -> UUID?,
	private val findClient: suspend () -> UltiarrClient?,
) {
	var rows by mutableStateOf<List<HomeRow>>(emptyList())
		private set
	var loaded by mutableStateOf(false)
		private set
	var failed by mutableStateOf(false)
		private set
	/** The card the remote is on, or was on when the page was left. */
	var focus by mutableStateOf<Pair<String, String>?>(null)
	val list = LazyListState()
	/** Counts up when the focus has to be placed again, as the card that had it is gone. */
	var handOver by mutableStateOf(0)
		private set
	private val rowStates = HashMap<String, LazyListState>()
	private var fromServer: List<HomeRow> = emptyList()
	private var coming = HomeRow("coming", "Coming up on your list", emptyList())
	private var picks = HomeRow("picks", "You might like", emptyList())
	private var picksFor: UUID? = null
	private var job: Job? = null
	private var comingAt = 0L
	private var picksAt = 0L

	fun rowState(key: String) = rowStates.getOrPut(key) { LazyListState() }

	val focused: HomeEntry?
		get() = focus?.let { (row, card) -> rows.firstOrNull { it.key == row }?.entries?.firstOrNull { it.key == card } }

	suspend fun toTop() {
		list.scrollToItem(0)
		val row = rows.firstOrNull() ?: return
		rowState(row.key).scrollToItem(0)
		focus = row.key to row.entries.first().key
		handOver += 1
	}

	fun load() {
		job?.cancel()
		val who = user()
		if (who != picksFor) {
			picksFor = who
			picks = HomeRow(picks.key, picks.title, emptyList())
			picksAt = 0
		}
		job = scope.launch {
			try {
				fromServer = jellyfin()
				failed = false
			} catch (e: Exception) {
				if (e is kotlinx.coroutines.CancellationException) throw e
				Timber.w(e, "Could not load the home screen")
				failed = fromServer.isEmpty()
			}
			show()
			loaded = true
			// Suggestions and dates hardly change, so they are not asked for on every return to this page.
			val old = System.currentTimeMillis() - 15 * 60_000L
			if (comingAt > old && picksAt > old) return@launch
			val client = findClient() ?: return@launch
			if (comingAt <= old) launch { loadComing(client) }
			if (picksAt <= old) launch { loadPicks(client, who) }
		}
	}

	private fun show() {
		val before = rows
		rows = fromServer + listOf(coming, picks).filter { it.entries.isNotEmpty() }
		val (row, card) = focus ?: (null to null)
		val same = rows.firstOrNull { it.key == row }
		if (same?.entries?.any { it.key == card } != true) {
			// What had the focus is gone (watched to the end, for one): the card that took its place gets it.
			val at = before.firstOrNull { it.key == row }?.entries?.indexOfFirst { it.key == card } ?: 0
			val next = same ?: rows.firstOrNull()
			focus = next?.let { it.key to it.entries[at.coerceIn(0, it.entries.lastIndex)].key }
			if (before.isNotEmpty()) handOver += 1
		}
	}

	private suspend fun jellyfin(): List<HomeRow> = withContext(Dispatchers.IO) {
		// In an ordinary scope the first row that fails would cancel all the others.
		supervisorScope {
			// The same section can be chosen twice in the settings; one row is enough.
			val wanted = sections.activeHomesections.distinct()
			val libraries = async { views.views.first().toList() }
			val jobs = wanted.mapNotNull { section ->
				when (section) {
					// Next up goes on where Continue watching stops: both answer "what was I watching".
					HomeSectionType.RESUME -> async { listOf(watching(HomeSectionType.NEXT_UP in wanted)) }
					HomeSectionType.NEXT_UP -> if (HomeSectionType.RESUME in wanted) null else async { listOf(HomeRow("next", "Next up", library(nextUp()), wide = true)) }
					HomeSectionType.RESUME_AUDIO -> async { listOf(HomeRow("audio", "Continue listening", library(resume(MediaType.AUDIO)))) }
					HomeSectionType.LATEST_MEDIA -> async { latest(libraries.await()) }
					HomeSectionType.ACTIVE_RECORDINGS -> async { if (hasTv(libraries.await())) listOf(HomeRow("recordings", "Recordings", library(api.liveTvApi.getRecordings(fields = ItemRepository.browseFields, limit = 40).content.items), wide = true)) else emptyList() }
					HomeSectionType.LIVE_TV -> async { if (hasTv(libraries.await())) listOf(HomeRow("onnow", "On now", library(api.liveTvApi.getRecommendedPrograms(isAiring = true, limit = 20, fields = ItemRepository.browseFields).content.items), wide = true)) else emptyList() }
					// Libraries are in the bar on top.
					else -> null
				}
			}
			// One row that cannot be loaded does not take the others with it, unless none can.
			val results = jobs.map { runCatching { it.await() } }
			if (results.isNotEmpty() && results.all { it.isFailure }) results.first().getOrThrow()
			results.flatMap { it.getOrDefault(emptyList()) }.filter { it.entries.isNotEmpty() }
		}
	}

	private fun hasTv(libraries: List<BaseItemDto>) = libraries.any { it.collectionType == CollectionType.LIVETV }
	private fun library(items: List<BaseItemDto>) = items.distinctBy { it.id }.map { HomeEntry.Library(it) }

	private suspend fun resume(type: MediaType) = api.itemsApi.getResumeItems(
		limit = 30, fields = ItemRepository.browseFields, enableTotalRecordCount = false, mediaTypes = setOf(type), excludeItemTypes = setOf(BaseItemKind.AUDIO_BOOK),
	).content.items

	private suspend fun nextUp(): List<BaseItemDto> {
		val days = preferences[UserPreferences.homeNextUpMaxDays]
		return api.tvShowsApi.getNextUp(
			limit = 30, enableResumable = false, fields = ItemRepository.browseFields,
			nextUpDateCutoff = if (days > 0) LocalDateTime.now().minusDays(days.toLong()) else null,
		).content.items
	}

	private suspend fun watching(withNext: Boolean): HomeRow = coroutineScope {
		val next = async { if (withNext) runCatching { nextUp() }.getOrDefault(emptyList()) else emptyList() }
		val started = resume(MediaType.VIDEO)
		val series = started.mapNotNull { it.seriesId }.toSet()
		HomeRow("watching", "Continue watching", library(started + next.await().filter { it.seriesId !in series }), wide = true)
	}

	private suspend fun latest(libraries: List<BaseItemDto>): List<HomeRow> = coroutineScope {
		libraries.filter { it.collectionType !in setOf(CollectionType.LIVETV, CollectionType.BOXSETS, CollectionType.PLAYLISTS, CollectionType.PHOTOS) }.map { view ->
			async {
				val items = runCatching {
					api.userLibraryApi.getLatestMedia(parentId = view.id, fields = ItemRepository.browseFields, limit = 24, groupItems = true).content
				}.getOrDefault(emptyList())
				HomeRow("new-${view.id}", "New in ${view.name}", library(items))
			}
		}.awaitAll()
	}

	private suspend fun loadComing(client: UltiarrClient) {
		try {
			val today = LocalDate.now()
			val dates = client.calendar(30)
				.filter { e -> e.imdb != null && e.tracked && parseDate(e.date)?.isBefore(today) == false && e.state != "available" }
				.sortedBy { it.date }.distinctBy { it.mediaId }.take(20)
			coming = HomeRow(coming.key, coming.title, dates.map { HomeEntry.Coming(it) })
			comingAt = System.currentTimeMillis()
			show()
		} catch (e: UltiarrException) {
			Timber.w(e, "Could not load what is coming")
		}
	}

	/** The first time for a person the server needs minutes to choose, so the row may come in later. */
	private suspend fun loadPicks(client: UltiarrClient, who: UUID?) {
		try {
			followRecommendations({ client.recommendations(who) }) { reply ->
				picks = HomeRow(picks.key, picks.title, reply.items.filter { it.inLibrary == null }.take(30).map { HomeEntry.Found(it) })
				if (reply.state != "working") picksAt = System.currentTimeMillis()
				show()
			}
		} catch (e: UltiarrException) {
			Timber.w(e, "Could not load the suggestions")
		}
	}
}

@Composable
internal fun HomeScreen(state: HomeState) {
	val api = koinInject<ApiClient>()
	val navigation = koinInject<NavigationRepository>()
	val notifications by koinInject<NotificationsRepository>().notifications.collectAsState()
	val scope = rememberCoroutineScope()
	val focus = remember { FocusRequester() }
	var menu by remember { mutableStateOf<BaseItemDto?>(null) }
	val rows = state.rows
	val focused = state.focused

	// The remote starts on the first card, and after coming back on the card that was opened.
	LaunchedEffect(rows.isNotEmpty(), state.handOver) { if (rows.isNotEmpty()) focus.take() }

	val lower by remember { derivedStateOf { state.list.firstVisibleItemIndex > 0 } }
	BackHandler(enabled = lower) {
		scope.launch {
			state.toTop()
		}
	}

	Box(Modifier.fillMaxSize()) {
		Backdrop(
			when (focused) {
				is HomeEntry.Library -> focused.item.backdropUrl(api)
				is HomeEntry.Found -> backdropOf(focused.item.imdb)
				is HomeEntry.Coming -> backdropOf(focused.entry.imdb)
				null -> null
			},
		)
		Column(Modifier.fillMaxSize()) {
			MainToolbar(MainToolbarActiveButton.Home)
			when {
				rows.isEmpty() && !state.loaded -> Centered { Spinner() }
				rows.isEmpty() -> EmptyHome(state.failed) { if (state.failed) state.load() else navigation.navigate(Destinations.discover) }
				else -> {
					Hero(focused, notice = notifications.firstOrNull()?.message)
					PinnedScroll(lead = 34.dp) {
						LazyColumn(
							state = state.list,
							verticalArrangement = Arrangement.spacedBy(10.dp),
							// Room below the last row, so it can come up to the top like the others.
							contentPadding = PaddingValues(top = 4.dp, bottom = 200.dp),
							modifier = Modifier.fillMaxSize(),
						) {
							items(rows, key = { it.key }) { row ->
								CardRow(
									title = row.title,
									items = row.entries,
									key = { it.key },
									state = state.rowState(row.key),
									focusKey = state.focus?.takeIf { it.first == row.key }?.second,
									focusRequester = focus,
								) { entry, modifier ->
									val onFocus = { state.focus = row.key to entry.key }
									when (entry) {
										is HomeEntry.Library -> LibraryCard(
											entry.item, modifier, wide = row.wide, width = if (row.wide) 200.dp else 112.dp, onFocus = onFocus,
											mark = if (row.key == "watching" && entry.item.progress() == null) "Next up" else null,
											onMenu = { menu = entry.item },
										)

										is HomeEntry.Found -> FoundCard(entry.item, { navigation.navigate(TitleFragment.of(entry.item)) }, modifier, onFocus = onFocus)
										is HomeEntry.Coming -> ComingCard(entry.entry, { navigation.navigate(TitleFragment.of(entry.entry)) }, modifier, onFocus)
									}
								}
							}
						}
					}
				}
			}
		}
	}

	menu?.let { item -> ItemMenu(item, onClose = { menu = null }, onChanged = { state.load() }) }
}

internal fun backdropOf(imdb: String?): String? = imdb?.takeIf { it.startsWith("tt") }?.let { "https://images.metahub.space/background/medium/$it/img" }

/** What the highlighted card is. The height is fixed, so the rows stay where they are while the remote moves. */
@Composable
private fun Hero(entry: HomeEntry?, notice: String?) {
	Column(
		verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.Bottom),
		modifier = Modifier.fillMaxWidth().height(186.dp).padding(start = EDGE, end = EDGE, bottom = 12.dp),
	) {
		if (notice != null) Text(notice, fontSize = 12.sp, color = RATING_COLOR, maxLines = 1, overflow = TextOverflow.Ellipsis)
		when (entry) {
			is HomeEntry.Library -> {
				val item = entry.item
				val episode = item.type == BaseItemKind.EPISODE
				TitleOrLogo(item, (if (episode) item.seriesName else null) ?: item.name.orEmpty())
				if (episode) Text(
					listOfNotNull(item.episodeCode(), item.name, item.minutesLeft()?.let { "${timeOf(it)} left" }).joinToString("  ·  "),
					fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
				)
				Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
					ScoreChip(item)
					Text(item.factsLine(), fontSize = 13.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
				}
				Plot(item.overview)
			}

			is HomeEntry.Found -> {
				HeroTitle(entry.item.title)
				Text(listOfNotNull(entry.item.year?.toString(), entry.item.genres.take(3).joinToString(", ").takeIf { it.isNotBlank() }, "Not in your library yet").joinToString("  ·  "), fontSize = 13.sp, color = Color.White)
				Plot(entry.item.overview ?: entry.item.why)
			}

			is HomeEntry.Coming -> {
				HeroTitle(entry.entry.title)
				Text(
					listOfNotNull(longDate(entry.entry.date), if (entry.entry.season > 0) "Season ${entry.entry.season}, episode ${entry.entry.episode}" else null, entry.entry.episodeTitle).joinToString("  ·  "),
					fontSize = 14.sp, fontWeight = FontWeight.Bold, color = RATING_COLOR, maxLines = 1, overflow = TextOverflow.Ellipsis,
				)
				Plot("ultiarr downloads it once it is out.")
			}

			null -> Unit
		}
	}
}

@Composable
internal fun HeroTitle(text: String) = Text(text, fontSize = 30.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.62f))

@Composable
private fun Plot(text: String?) {
	if (!text.isNullOrBlank()) Text(text, fontSize = 13.sp, lineHeight = 17.sp, color = Color(0xFFD2D2DA), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(0.55f))
}

/** The title as its own artwork when Jellyfin has it, otherwise in words. */
@Composable
internal fun TitleOrLogo(item: BaseItemDto, name: String, height: androidx.compose.ui.unit.Dp = 64.dp) {
	val logo = item.logoUrl(koinInject<ApiClient>())
	var broken by remember(logo) { mutableStateOf(false) }
	var dark by remember(logo) { mutableStateOf(false) }
	if (logo == null || broken) HeroTitle(name)
	else AsyncImage(
		// The pixels are read below, which a hardware bitmap does not allow.
		model = ImageRequest.Builder(LocalContext.current).data(logo).allowHardware(false).build(),
		contentDescription = name,
		imageLoader = koinInject<ImageLoader>(),
		contentScale = ContentScale.Fit,
		alignment = Alignment.BottomStart,
		onError = { broken = true },
		onSuccess = { dark = runCatching { isDark(it.result.image.toBitmap()) }.getOrDefault(false) },
		colorFilter = if (dark) ColorFilter.tint(Color.White) else null,
		modifier = Modifier.height(height).widthIn(max = 300.dp),
	)
}

@Composable
internal fun ComingCard(entry: CalendarEntry, onClick: () -> Unit, modifier: Modifier, onFocus: () -> Unit) = Card(
	width = 112.dp,
	ratio = POSTER,
	title = entry.title,
	caption = if (entry.season > 0) "S${entry.season} E${entry.episode}" else "Film",
	onClick = onClick,
	onFocus = onFocus,
	modifier = modifier,
) {
	CardName(entry.title)
	entry.poster?.let { Poster(it) }
	Chip(if (parseDate(entry.date) == LocalDate.now()) "Today" else shortDate(entry.date), Color.White, Color.Black, Modifier.align(Alignment.TopStart).padding(6.dp))
}

@Composable
private fun EmptyHome(failed: Boolean, onClick: () -> Unit) {
	val button = remember { FocusRequester() }
	LaunchedEffect(failed) { button.take() }
	Centered {
		Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.heightIn(max = 300.dp)) {
			Text(if (failed) "Jellyfin could not be reached." else "There is nothing in your library yet.", fontSize = 18.sp, color = Color.White)
			Button(onClick = onClick, modifier = Modifier.focusRequester(button)) { Text(if (failed) "Try again" else "Find something to watch") }
		}
	}
}

/** Whether a logo is too dark to be read on these pages, going by the parts of it that are not see-through. */
private fun isDark(logo: Bitmap): Boolean {
	val small = logo.scale(48, 24)
	val pixels = IntArray(48 * 24).also { small.getPixels(it, 0, 48, 0, 0, 48, 24) }
	val solid = pixels.filter { it ushr 24 > 128 }
	return solid.isNotEmpty() && solid.sumOf { ColorUtils.calculateLuminance(it) } / solid.size < 0.03
}
