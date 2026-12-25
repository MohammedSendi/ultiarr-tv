package org.jellyfin.androidtv.ultiarr

import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.findViewTreeCompositionContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.Fragment
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.PresenterSelector
import androidx.leanback.widget.Row
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.composable.item.ItemCard
import org.jellyfin.androidtv.ui.composable.item.ItemPreview
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.presentation.CardPresenter
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID

/** A page that can move one of its rows to a given card. */
interface RelatedHost {
	/** With [enter] the remote goes there too. */
	fun selectInRow(row: Row, position: Int, enter: Boolean)
}

/** Which set a card is in and where. */
class PartPlace(val group: String, val index: Int)

sealed interface SetPart {
	val place: PartPlace
}

/** A part of a set that is on Jellyfin. */
class HomePart(item: BaseItemDto, override val place: PartPlace) : BaseItemDtoBaseRowItem(item), SetPart

/** A part of a set that is not there: missing, or not out yet. */
class MissingPart(val title: RelatedTitle, override val place: PartPlace) : SetPart {
	val chip: String
		get() = when {
			title.state == "downloading" -> "Downloading"
			title.state == "listed" -> "On your list"
			title.upcoming -> title.released?.let { shortDate(it) } ?: "Coming"
			else -> "+  Get it"
		}
	val caption: String
		get() = when {
			title.upcoming -> title.released?.let { "Comes out ${shortDate(it)}" } ?: "Not out yet"
			else -> listOfNotNull(title.year?.toString(), if (title.kind == "show") "Series" else "Film").joinToString("  ·  ")
		}
}

/**
 * The sets a film or series belongs to (its own franchise, the universe around it, a story told across series and
 * films), one row each in the order to watch them. What is missing stands in its place and can be added from there.
 */
object RelatedRows {
	private const val KEEP_MS = 3 * 3600_000L

	/** The card that was opened from a page, so that Back returns to it: pages are built anew then. */
	private val places = HashMap<UUID, Pair<PartPlace, Long>>()

	fun returningTo(page: UUID): Boolean = places[page]?.let { System.currentTimeMillis() - it.second < KEEP_MS } == true

	@JvmStatic
	fun attach(fragment: Fragment, api: ApiClient, item: BaseItemDto, rows: MutableObjectAdapter<Row>) {
		if (item.type != BaseItemKind.MOVIE && item.type != BaseItemKind.SERIES) return
		fragment.lifecycleScope.launch {
			runCatching {
				val client = UltiarrClient.find(fragment.requireContext(), api.baseUrl) ?: return@launch
				val groups = client.related(item.id.toString()).groups
				val ids = groups.flatMap { g -> g.items.mapNotNull { it.id?.toUUIDOrNull() } }.distinct()
				if (ids.isEmpty()) return@launch
				val found = withContext(Dispatchers.IO) {
					ids.chunked(60).flatMap { api.itemsApi.getItems(ids = it, fields = ItemRepository.itemFields).content.items }
				}.associateBy { it.id }
				if (!fragment.isAdded) return@launch
				// Under the seasons and episodes of a series, straight under the details of a film.
				var at = minOf(rows.size(), ((0 until rows.size()).lastOrNull { rows.get(it) is SeasonsRow } ?: 0) + 1)
				val back = places.remove(item.id)?.takeIf { System.currentTimeMillis() - it.second < KEEP_MS }?.first
				for (group in groups) {
					val parts = group.items.mapIndexedNotNull { index, part ->
						val place = PartPlace(group.name, index)
						val id = part.id?.toUUIDOrNull()
						if (id != null) found[id]?.let { HomePart(it, place) } else MissingPart(part, place)
					}
					if (parts.size < 2) continue
					val adapter = MutableObjectAdapter<Any>(Presenters)
					parts.forEach { adapter.add(it) }
					val missing = parts.count { it is MissingPart }
					val row = ListRow(HeaderItem(listOfNotNull(group.name, "in watch order", if (missing > 0) "$missing not in your library" else null).joinToString("  ·  ")), adapter)
					rows.add(at++, row)
					// Stand on the title being looked at, so what comes before and after is in view.
					val returned = if (back?.group == group.name) parts.indexOfFirst { it.place.index == back.index } else -1
					val position = if (returned >= 0) returned else parts.indexOfFirst { (it as? HomePart)?.baseItem?.id == item.id }
					if ((position > 0 || returned >= 0) && fragment is RelatedHost) fragment.selectInRow(row, position, returned >= 0)
				}
			}.onFailure { Timber.w(it, "Could not load related titles") }
		}
	}

	/** True when the press was on one of these cards and has been dealt with. */
	@JvmStatic
	fun onClicked(item: Any?, page: BaseItemDto?, navigation: NavigationRepository): Boolean {
		if (item is SetPart && page != null) places[page.id] = item.place to System.currentTimeMillis()
		return open(item, page, navigation)
	}

	private fun open(item: Any?, page: BaseItemDto?, navigation: NavigationRepository): Boolean = when (item) {
		is HomePart -> {
			item.baseItem?.id?.takeIf { it != page?.id }?.let { navigation.navigate(Destinations.itemDetails(it)) }
			true
		}

		is MissingPart -> {
			navigation.navigate(TitleFragment.of(item.title))
			true
		}

		else -> false
	}

	private object Presenters : PresenterSelector() {
		private val home = CardPresenter()
		private val missing = MissingPartPresenter()
		override fun getPresenter(item: Any?): Presenter = if (item is MissingPart) missing else home
		override fun getPresenters(): Array<Presenter> = arrayOf(home, missing)
	}
}

/** A card the size of a Jellyfin poster, dimmed, with what can be done about it. */
private class MissingPartPresenter : Presenter() {
	private class Holder(val compose: ComposeView, val part: MutableStateFlow<MissingPart?>) : ViewHolder(compose)

	override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
		val part = MutableStateFlow<MissingPart?>(null)
		val view = ComposeView(parent.context).apply {
			setParentCompositionContext(parent.findViewTreeCompositionContext())
			setViewTreeLifecycleOwner(parent.findViewTreeLifecycleOwner())
			setViewTreeSavedStateRegistryOwner(parent.findViewTreeSavedStateRegistryOwner())
			isFocusable = true
			isFocusableInTouchMode = true
			setContent {
				val current by part.collectAsState()
				current?.let { MissingCard(it) }
			}
		}
		return Holder(view, part)
	}

	override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
		(viewHolder as Holder).part.value = item as? MissingPart
	}

	override fun onUnbindViewHolder(viewHolder: ViewHolder) {
		(viewHolder as Holder).part.value = null
	}
}

@Composable
private fun MissingCard(part: MissingPart) {
	ItemPreview(
		card = {
			ItemCard(
				modifier = Modifier.size(100.dp, 150.dp),
				image = {
					// Under the poster, so a card whose picture does not exist still says what it is.
					Text(part.title.title, color = Color.White, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(8.dp))
					if (part.title.poster != null) Poster(part.title.poster)
				},
				overlay = {
					Box(Modifier.fillMaxSize().background(Color(0x59000000)))
					Chip(
						text = part.chip,
						background = if (part.title.state != "none") ACCENT_COLOR else if (part.title.upcoming) RATING_COLOR else Color.White,
						color = if (part.title.state != "none") Color.White else Color.Black,
						modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp),
					)
				},
			)
		},
		title = { Text(part.title.title, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) },
		subtitle = { Text(part.caption, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) },
	)
}
