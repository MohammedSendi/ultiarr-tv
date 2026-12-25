package org.jellyfin.androidtv.ultiarr

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale
import java.util.UUID

enum class DiscoverTab(val label: String, val kind: String?) {
	ForYou("For you", null),
	Movies("Movies", "movie"),
	Tv("TV", "show"),
	Anime("Anime", "anime"),
}

data class Option(val value: String, val label: String)

data class YearRange(val label: String, val from: Int? = null, val to: Int? = null)

data class Filters(
	val sort: String,
	val genres: Set<String> = emptySet(),
	val year: Int = 0,
	val rating: String = "",
	val hideOwned: Boolean = true,
	val query: String = "",
)

object DiscoverOptions {
	private val thisYear = Calendar.getInstance().get(Calendar.YEAR)

	fun sorts(tab: DiscoverTab): List<Option> = if (tab == DiscoverTab.Anime) listOf(
		Option("popular", "Most popular"),
		Option("rating", "Top rated"),
		Option("new", "Newest"),
		Option("old", "Oldest"),
	) else listOf(
		Option("trending", "Popular right now"),
		Option("popular", "Most popular of all time"),
		Option("rating", "Top rated"),
		Option("new", "Newest"),
		Option("old", "Oldest"),
	)

	val years = listOf(
		YearRange("Any year"),
		YearRange("$thisYear", thisYear, thisYear),
		YearRange("${thisYear - 1} to $thisYear", thisYear - 1, thisYear),
		YearRange("Last 5 years", thisYear - 4, null),
		YearRange("2020s", 2020, 2029),
		YearRange("2010s", 2010, 2019),
		YearRange("2000s", 2000, 2009),
		YearRange("1990s", 1990, 1999),
		YearRange("1980s", 1980, 1989),
		YearRange("Before 1980", null, 1979),
	)

	val ratings = listOf(
		Option("", "Any rating"),
		Option("6", "6 and up"),
		Option("7", "7 and up"),
		Option("7.5", "7.5 and up"),
		Option("8", "8 and up"),
		Option("8.5", "8.5 and up"),
	)

	fun defaults(tab: DiscoverTab) = Filters(sort = if (tab == DiscoverTab.Anime) "popular" else "trending")
}

/** What the Discover screen is showing, and the loading behind it. It outlives the view, so coming back finds the list as it was. */
class DiscoverState(private val scope: CoroutineScope, val client: UltiarrClient) {
	var tab by mutableStateOf(DiscoverTab.ForYou)
		private set
	private val filtersByTab = mutableMapOf<DiscoverTab, Filters>()
	var filters by mutableStateOf(DiscoverOptions.defaults(DiscoverTab.ForYou))
		private set

	val items = mutableStateListOf<DiscoverItem>()
	var genres by mutableStateOf<List<String>>(emptyList())
		private set
	var total by mutableStateOf<Long?>(null)
		private set
	var hasMore by mutableStateOf(false)
		private set
	var loading by mutableStateOf(false)
		private set
	var error by mutableStateOf<String?>(null)
		private set
	/** For you only: the server is still working out the suggestions. */
	var thinking by mutableStateOf(false)
		private set

	val grid = LazyGridState()
	/** The poster the remote is on, or was on when the page was left; null while it is on the buttons. */
	var focus by mutableStateOf<String?>(null)
	/** Goes up when the poster the remote was on is gone, so the focus has to be placed again. */
	var handOver by mutableStateOf(0)
		private set

	private var page = 0
	private var job: Job? = null
	private var user: UUID? = null
	private var started = false

	/** The page is on screen for [who]. Loads what is not there yet, and everything again for another person. */
	fun start(who: UUID?) {
		if (started && who == user && !(tab == DiscoverTab.ForYou && thinking && job?.isActive != true)) return
		started = true
		user = who
		reload()
	}

	fun open(next: DiscoverTab) {
		if (next == tab && (items.isNotEmpty() || loading)) return
		filtersByTab[tab] = filters
		tab = next
		filters = filtersByTab[next] ?: DiscoverOptions.defaults(next)
		reload()
	}

	fun change(next: Filters) {
		if (next == filters) return
		filters = next
		reload()
	}

	fun reload() {
		clear()
		load { if (tab == DiscoverTab.ForYou) loadRecommendations() else loadPage() }
	}

	fun loadMore() {
		if (loading || !hasMore || error != null || tab == DiscoverTab.ForYou) return
		load { loadPage() }
	}

	/** After an error: goes on where it stopped. */
	fun retry() {
		if (loading) return
		if (items.isEmpty() || tab == DiscoverTab.ForYou) return reload()
		error = null
		loadMore()
	}

	fun suggestOthers() {
		if (tab != DiscoverTab.ForYou) return
		clear()
		load {
			client.refreshRecommendations(user)
			delay(1500)
			loadRecommendations()
		}
	}

	fun markAdded(item: DiscoverItem, mediaId: Int) {
		val index = items.indexOfFirst { it.key == item.key }
		if (index >= 0) items[index] = items[index].copy(inLibrary = mediaId)
	}

	private fun clear() {
		job?.cancel()
		items.clear()
		page = 0
		hasMore = false
		total = null
		error = null
		thinking = false
		focus = null
	}

	/** Runs [what] in place of whatever was being loaded. What was replaced can no longer touch the state. */
	private fun load(what: suspend () -> Unit) {
		job?.cancel()
		loading = true
		// Started only once [job] is set, as the scope may run it straight away.
		job = scope.launch(start = CoroutineStart.LAZY) {
			val mine = coroutineContext[Job]
			try {
				what()
			} catch (e: UltiarrException) {
				if (job === mine) {
					error = e.message
					thinking = false
				}
			} finally {
				if (job === mine) loading = false
			}
		}
		job?.start()
	}

	private suspend fun loadPage() {
		val f = filters
		val range = DiscoverOptions.years.getOrElse(f.year) { DiscoverOptions.years[0] }
		// With filters on, a page can hold nothing new although there is more behind it.
		repeat(BARREN_PAGES) {
			val reply = client.discover(
				mapOf(
					"kind" to tab.kind.orEmpty(),
					"sort" to f.sort,
					"q" to f.query,
					"genres" to f.genres.joinToString(","),
					"yearFrom" to (range.from?.toString() ?: ""),
					"yearTo" to (range.to?.toString() ?: ""),
					"minRating" to f.rating,
					"hide" to if (f.hideOwned) "1" else "",
					"page" to (page + 1).toString(),
				)
			)
			page += 1
			genres = reply.genres
			total = reply.total?.toLong()
			hasMore = reply.hasMore
			val seen = items.mapTo(HashSet()) { it.key }
			val fresh = reply.items.filter { seen.add(it.key) }
			items.addAll(fresh)
			if (fresh.isNotEmpty() || !hasMore) return
		}
		hasMore = false
	}

	private suspend fun loadRecommendations() = followRecommendations({ client.recommendations(user) }) { reply ->
		thinking = reply.state == "working"
		// From here on the footer says what is going on; the ring is for the first answer only.
		loading = false
		val order = listOf("movie", "show", "anime")
		val next = reply.items.sortedBy { order.indexOf(it.kind) }
		if (next != items.toList()) {
			items.clear()
			items.addAll(next)
			if (focus != null && next.none { it.key == focus }) {
				focus = null
				handOver += 1
			}
		}
		if (reply.state == "unavailable" && next.isEmpty()) {
			error = reply.note ?: "Suggestions are not available. The AI model in ultiarr may not be set up."
		}
	}

	private companion object {
		/** So many pages in a row without anything new, and the list is taken to be at its end. */
		const val BARREN_PAGES = 8
	}
}

/** Under the filters: how much of the list is there. */
internal fun countLine(shown: Int, total: Long?, hasMore: Boolean): String = when {
	!hasMore -> if (shown == 1) "1 title" else "%,d titles".format(Locale.US, shown)
	total != null && total > shown -> "Showing %,d of %,d. More load as you go down.".format(Locale.US, shown, total)
	else -> "Showing %,d so far. More load as you go down.".format(Locale.US, shown)
}
