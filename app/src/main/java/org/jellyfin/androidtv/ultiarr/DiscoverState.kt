package org.jellyfin.androidtv.ultiarr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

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

/** What the Discover screen is showing, and the loading behind it. */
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
	var note by mutableStateOf<String?>(null)
		private set

	private var page = 1
	private var job: Job? = null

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
		job?.cancel()
		items.clear()
		page = 1
		hasMore = false
		total = null
		error = null
		note = null
		thinking = false
		job = scope.launch {
			loading = true
			try {
				if (tab == DiscoverTab.ForYou) loadRecommendations() else loadPage()
			} catch (e: UltiarrException) {
				error = e.message
			} finally {
				loading = false
			}
		}
	}

	fun loadMore() {
		if (loading || !hasMore || tab == DiscoverTab.ForYou) return
		job = scope.launch {
			loading = true
			try {
				page += 1
				loadPage()
			} catch (e: UltiarrException) {
				page -= 1
				error = e.message
				hasMore = false
			} finally {
				loading = false
			}
		}
	}

	fun suggestOthers() {
		if (tab != DiscoverTab.ForYou) return
		job?.cancel()
		items.clear()
		error = null
		job = scope.launch {
			loading = true
			try {
				client.refreshRecommendations()
				delay(1500)
				loadRecommendations()
			} catch (e: UltiarrException) {
				error = e.message
			} finally {
				loading = false
			}
		}
	}

	fun markAdded(item: DiscoverItem, mediaId: Int) {
		val index = items.indexOfFirst { it.id == item.id && it.kind == item.kind }
		if (index >= 0) items[index] = items[index].copy(inLibrary = mediaId)
	}

	private suspend fun loadPage() {
		val f = filters
		val range = DiscoverOptions.years.getOrElse(f.year) { DiscoverOptions.years[0] }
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
				"page" to page.toString(),
			)
		)
		genres = reply.genres
		total = reply.total?.toLong()
		hasMore = reply.hasMore
		val seen = items.map { it.id }.toHashSet()
		items.addAll(reply.items.filter { seen.add(it.id) })
	}

	private suspend fun loadRecommendations() {
		while (true) {
			val reply = client.recommendations()
			note = reply.note
			thinking = reply.state == "working"
			if (reply.items.isNotEmpty() || reply.state != "working") {
				val order = listOf("movie", "show", "anime")
				items.clear()
				items.addAll(reply.items.sortedBy { order.indexOf(it.kind) })
				if (reply.state == "unavailable" && reply.items.isEmpty()) {
					error = reply.note ?: "Suggestions are not available. The AI model in ultiarr may not be set up."
				}
				if (reply.state != "working") return
			}
			delay(5000)
		}
	}
}
