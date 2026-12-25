package org.jellyfin.androidtv.ultiarr

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import org.jellyfin.androidtv.ui.base.CircularProgressIndicator
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.ImageLoader
import coil3.compose.AsyncImage
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.preference.UserPreferences
import org.jellyfin.sdk.api.client.extensions.itemsApi
import java.util.UUID
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.ui.InteractionTrackerViewModel
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncher
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.PlaybackLauncher
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.androidtv.util.PlaybackHelper
import org.jellyfin.androidtv.util.apiclient.Response
import org.jellyfin.androidtv.util.apiclient.albumPrimaryImage
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.itemBackdropImages
import org.jellyfin.androidtv.util.apiclient.itemImages
import org.jellyfin.androidtv.util.apiclient.parentBackdropImages
import org.jellyfin.androidtv.util.apiclient.parentImages
import org.jellyfin.androidtv.util.apiclient.seriesPrimaryImage
import org.jellyfin.androidtv.util.apiclient.seriesThumbImage
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ImageType
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinActivityViewModel
import timber.log.Timber
import java.util.Locale

/*
 * What every screen of the app is made of: poster and wide cards, rows of them, the picture behind the page, and
 * what happens when a card is pressed.
 */

internal val PAGE_COLOR = Color(0xFF0E0E13)
internal val CARD_COLOR = Color(0xFF1E1E27)
internal val DIM_TEXT = Color(0xFFB4B4C0)
internal const val POSTER = 2f / 3f
internal const val WIDE = 16f / 9f

// ---------------------------------------------------------------- pictures

internal fun BaseItemDto.posterUrl(api: ApiClient, height: Int = 330): String? {
	val image = if (type == BaseItemKind.EPISODE || type == BaseItemKind.SEASON) seriesPrimaryImage ?: itemImages[ImageType.PRIMARY]
	else itemImages[ImageType.PRIMARY] ?: albumPrimaryImage ?: parentImages[ImageType.PRIMARY]
	return image?.getUrl(api, maxHeight = height)
}

/** A picture for a wide card: the still of an episode, otherwise artwork that is wide by itself. */
internal fun BaseItemDto.wideUrl(api: ApiClient, width: Int = 480): String? {
	val image = if (type == BaseItemKind.EPISODE) itemImages[ImageType.PRIMARY] ?: seriesThumbImage ?: parentBackdropImages.firstOrNull()
	else itemImages[ImageType.THUMB] ?: itemBackdropImages.firstOrNull() ?: parentImages[ImageType.THUMB] ?: itemImages[ImageType.PRIMARY]
	return image?.getUrl(api, maxWidth = width)
}

internal fun BaseItemDto.backdropUrl(api: ApiClient): String? =
	(itemBackdropImages + parentBackdropImages).firstOrNull()?.getUrl(api, maxWidth = 1280)

internal fun BaseItemDto.logoUrl(api: ApiClient): String? =
	(itemImages[ImageType.LOGO] ?: parentImages[ImageType.LOGO])?.getUrl(api, maxHeight = 200)

/** The picture behind a page: clear on the right, fading into the page on the left and at the bottom, where the text is. */
@Composable
internal fun Backdrop(url: String?, modifier: Modifier = Modifier, dim: Boolean = false) {
	// Behind rows of cards the picture steps back.
	val veil by animateFloatAsState(if (dim) 0.78f else 0f, tween(300), label = "veil")
	// Moving quickly along a row does not load a picture for every card passed.
	var shown by remember { mutableStateOf(url) }
	LaunchedEffect(url) {
		if (shown != url) delay(280)
		shown = url
	}
	Box(modifier.fillMaxSize().background(PAGE_COLOR)) {
		Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(0.72f).aspectRatio(WIDE)) {
			Crossfade(shown, animationSpec = tween(450), label = "backdrop") { current ->
				if (current != null) AsyncImage(
					model = current,
					contentDescription = null,
					imageLoader = koinInject<ImageLoader>(),
					contentScale = ContentScale.Crop,
					modifier = Modifier.fillMaxSize(),
				)
			}
			Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to PAGE_COLOR, 0.25f to PAGE_COLOR.copy(alpha = 0.72f), 0.7f to PAGE_COLOR.copy(alpha = 0.12f), 1f to PAGE_COLOR.copy(alpha = 0.12f))))
			Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to PAGE_COLOR.copy(alpha = 0.85f), 0.14f to PAGE_COLOR.copy(alpha = 0.6f), 0.32f to Color.Transparent, 0.5f to Color.Transparent, 1f to PAGE_COLOR)))
		}
		Box(Modifier.fillMaxSize().graphicsLayer { alpha = veil }.background(PAGE_COLOR))
	}
}

// ---------------------------------------------------------------- words

internal fun BaseItemDto.minutes(): Int? = runTimeTicks?.let { (it / 600_000_000).toInt() }?.takeIf { it > 0 }

internal fun timeOf(minutes: Int): String = if (minutes < 60) "$minutes min" else "${minutes / 60} h" + if (minutes % 60 > 0) " ${minutes % 60} min" else ""

internal fun BaseItemDto.progress(): Float? = userData?.playedPercentage?.takeIf { type != BaseItemKind.SERIES && type != BaseItemKind.SEASON }?.let { (it / 100).toFloat() }?.takeIf { it > 0f && it < 1f }

internal fun BaseItemDto.minutesLeft(): Int? {
	val total = runTimeTicks ?: return null
	val at = userData?.playbackPositionTicks?.takeIf { it > 0 } ?: return null
	return ((total - at) / 600_000_000).toInt().coerceAtLeast(1)
}

internal fun BaseItemDto.episodeCode(): String? {
	val episode = indexNumber ?: return null
	val last = indexNumberEnd?.takeIf { it != episode }?.let { "–$it" }.orEmpty()
	return if (parentIndexNumber == 0) "Special $episode$last" else "S${parentIndexNumber ?: 1} E$episode$last"
}

/** "2008–2013  ·  16+  ·  Drama, Crime" and the like. */
internal fun BaseItemDto.factsLine(): String {
	val year = productionYear
	val end = endDate?.year
	return listOfNotNull(
		if (type == BaseItemKind.EPISODE) premiereDate?.toLocalDate()?.let { longDate(it.toString()) }
		else year?.let { if (type == BaseItemKind.SERIES) if (end != null && end != it) "$it–$end" else if (status == "Continuing") "$it–now" else "$it" else "$it" },
		minutes()?.takeIf { type != BaseItemKind.SERIES }?.let { timeOf(it) },
		childCount?.takeIf { type == BaseItemKind.SERIES && it > 0 }?.let { "$it season${if (it == 1) "" else "s"}" },
		officialRating?.takeIf { it.isNotBlank() },
		genres?.take(3)?.joinToString(", ")?.takeIf { it.isNotBlank() },
	).joinToString("  ·  ")
}

@Composable
internal fun ScoreChip(item: BaseItemDto) {
	item.communityRating?.takeIf { it > 0 }?.let { Chip("★ ${String.format(Locale.US, "%.1f", it)}", RATING_COLOR, Color.Black) }
}

// ---------------------------------------------------------------- opening and playing

/** What a press on something from Jellyfin does. One place, so every screen behaves the same. */
internal class Actions(
	private val context: Context,
	private val navigation: NavigationRepository,
	private val launcher: ItemLauncher,
	private val playbackHelper: PlaybackHelper,
	private val playbackLauncher: PlaybackLauncher,
	private val tracker: InteractionTrackerViewModel,
	private val api: ApiClient,
	private val preferences: UserPreferences,
	private val scope: CoroutineScope,
) {
	fun open(item: BaseItemDto) = when (item.type) {
		BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.SEASON, BaseItemKind.EPISODE, BaseItemKind.PERSON ->
			navigation.navigate(Destinations.itemDetails(item.id))

		BaseItemKind.AUDIO -> playbackLauncher.launch(context, listOf(item))
		// Everything else (music, live TV, photos) keeps the page Jellyfin has for it.
		else -> launcher.launch(BaseItemDtoBaseRowItem(item), MutableObjectAdapter<Any>(), context)
	}

	/** Plays [first] and then the rest of [ids] in that order; null keeps the order Jellyfin has. */
	fun playFrom(first: BaseItemDto, ids: List<UUID>?, position: Int? = null) {
		if (ids == null || ids.size < 2 || !preferences[UserPreferences.mediaQueuingEnabled]) return play(first, position)
		scope.launch {
			runCatching {
				val wanted = ids.take(60)
				val found = withContext(Dispatchers.IO) { api.itemsApi.getItems(ids = wanted, fields = ItemRepository.itemFields).content.items }.associateBy { it.id }
				wanted.mapNotNull { found[it] }
			}.onSuccess { items ->
				if (items.firstOrNull()?.id != first.id) return@onSuccess play(first, position)
				tracker.notifyStartSession(first, items)
				playbackLauncher.launch(context, items, position ?: items.first().userData?.playbackPositionTicks?.let { (it / 10_000).toInt() } ?: 0)
			}.onFailure { play(first, position) }
		}
	}

	/** Plays from [position] in milliseconds; null continues where it was left. */
	fun play(item: BaseItemDto, position: Int? = null, shuffle: Boolean = false) {
		val from = position ?: item.userData?.playbackPositionTicks?.let { (it / 10_000).toInt() } ?: 0
		playbackHelper.getItemsToPlay(context, item, from == 0 && item.type == BaseItemKind.MOVIE, shuffle, object : Response<List<BaseItemDto>>() {
			override fun onResponse(response: List<BaseItemDto>) {
				if (response.isEmpty()) return onError(IllegalStateException("Nothing to play"))
				tracker.notifyStartSession(item, response)
				playbackLauncher.launch(context, response, from, false, 0, shuffle)
			}

			override fun onError(exception: Exception) {
				Timber.w(exception, "Could not play %s", item.name)
				Toast.makeText(context, R.string.msg_video_playback_error, Toast.LENGTH_LONG).show()
			}
		})
	}
}

@Composable
internal fun rememberActions(): Actions {
	val context = androidx.compose.ui.platform.LocalContext.current
	val navigation = koinInject<NavigationRepository>()
	val launcher = koinInject<ItemLauncher>()
	val helper = koinInject<PlaybackHelper>()
	val playback = koinInject<PlaybackLauncher>()
	val tracker = koinActivityViewModel<InteractionTrackerViewModel>()
	val api = koinInject<ApiClient>()
	val preferences = koinInject<UserPreferences>()
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	return remember(context) { Actions(context, navigation, launcher, helper, playback, tracker, api, preferences, scope) }
}

// ---------------------------------------------------------------- focus and scrolling

/** Gives the focus once the target is on screen; false when it never came. */
internal suspend fun FocusRequester.take(): Boolean {
	repeat(40) {
		if (runCatching { requestFocus() }.getOrDefault(false)) return true
		delay(25)
	}
	return false
}

/** Holds what has the focus [lead] below the top edge, so a list moves by whole rows with their titles in view. */
@OptIn(ExperimentalFoundationApi::class)
private class PinToTop(private val lead: Float) : BringIntoViewSpec {
	override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - lead
}

/** Leaves the page alone while the focus is in view. */
@OptIn(ExperimentalFoundationApi::class)
private class OnlyWhenNeeded(private val lead: Float, private val trail: Float) : BringIntoViewSpec {
	override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
		offset < lead -> offset - lead
		offset + size > containerSize - trail -> minOf(offset + size - (containerSize - trail), offset - lead)
		else -> 0f
	}
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PinnedScroll(lead: Dp, content: @Composable () -> Unit) {
	val px = with(androidx.compose.ui.platform.LocalDensity.current) { lead.toPx() }
	CompositionLocalProvider(LocalBringIntoViewSpec provides remember(px) { PinToTop(px) }, content = content)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GentleScroll(lead: Dp, trail: Dp, content: @Composable () -> Unit) {
	val density = androidx.compose.ui.platform.LocalDensity.current
	val spec = remember(density, lead, trail) { with(density) { OnlyWhenNeeded(lead.toPx(), trail.toPx()) } }
	CompositionLocalProvider(LocalBringIntoViewSpec provides spec, content = content)
}

// ---------------------------------------------------------------- cards

/** The picture part and the lines under it. Reacts to OK, holding OK or the menu key, and the play key. */
@Composable
internal fun Card(
	width: Dp?,
	ratio: Float,
	title: String,
	caption: String?,
	onClick: () -> Unit,
	modifier: Modifier = Modifier,
	onMenu: (() -> Unit)? = null,
	onPlay: (() -> Unit)? = null,
	onFocus: () -> Unit = {},
	extra: String? = null,
	image: @Composable BoxScope.() -> Unit,
) {
	val interaction = remember { MutableInteractionSource() }
	val focused by interaction.collectIsFocusedAsState()
	val shape = RoundedCornerShape(8.dp)

	Column(
		modifier = modifier
			.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
			.zIndex(if (focused) 1f else 0f)
			.scale(if (focused) 1.06f else 1f)
			.onFocusChanged { if (it.isFocused) onFocus() }
			.onPreviewKeyEvent { event ->
				val key = event.nativeKeyEvent
				if (key.action != KeyEvent.ACTION_UP) return@onPreviewKeyEvent false
				when (key.keyCode) {
					KeyEvent.KEYCODE_MENU -> onMenu?.let { it(); true } ?: false
					KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> onPlay?.let { it(); true } ?: false
					else -> false
				}
			}
			.combinedClickable(interactionSource = interaction, indication = null, onLongClick = onMenu, onClick = onClick),
	) {
		Box(
			modifier = Modifier
				.fillMaxWidth()
				.aspectRatio(ratio)
				.clip(shape)
				.background(CARD_COLOR)
				.border(3.dp, if (focused) Color.White else Color.Transparent, shape),
			content = image,
		)
		Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (focused) Color.White else Color(0xFFDADAE2), modifier = Modifier.padding(top = 6.dp))
		if (caption != null) Text(caption, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = DIM_TEXT)
		if (extra != null) Text(extra, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, lineHeight = 14.sp, color = DIM_TEXT, modifier = Modifier.padding(top = 2.dp))
	}
}

/** The name in the middle of a card, under the picture, so a card without one still says what it is. */
@Composable
internal fun BoxScope.CardName(text: String) = Text(
	text, color = DIM_TEXT, fontSize = 13.sp, maxLines = 4, overflow = TextOverflow.Ellipsis,
	textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.align(Alignment.Center).padding(10.dp),
)

@Composable
internal fun BoxScope.ProgressLine(progress: Float) = Box(
	Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth().height(4.dp).background(Color(0x66FFFFFF), RoundedCornerShape(50)),
) { Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(ACCENT_COLOR, RoundedCornerShape(50))) }

/** A tick when watched, or how many episodes are left. */
@Composable
internal fun BoxScope.WatchedMark(item: BaseItemDto) {
	val left = item.userData?.unplayedItemCount ?: 0
	if (item.progress() != null) return
	val text = if (item.userData?.played == true) "✓" else if (item.type == BaseItemKind.SERIES && left > 0) "$left" else return
	Chip(text, if (text == "✓") Color(0xCC000000) else ACCENT_COLOR, Color.White, Modifier.align(Alignment.TopEnd).padding(6.dp))
}

/** Something that is on Jellyfin, as a poster or, with [wide], as a picture from it. */
@Composable
internal fun LibraryCard(
	item: BaseItemDto,
	modifier: Modifier = Modifier,
	width: Dp? = 112.dp,
	wide: Boolean = false,
	mark: String? = null,
	onFocus: () -> Unit = {},
	onMenu: () -> Unit,
	onClick: (() -> Unit)? = null,
	actions: Actions = rememberActions(),
) {
	val api = koinInject<ApiClient>()
	val episode = item.type == BaseItemKind.EPISODE
	val square = item.type in SQUARE
	Card(
		width = width,
		ratio = if (wide) WIDE else if (square) 1f else POSTER,
		title = (if (episode) item.seriesName else null) ?: item.name.orEmpty(),
		caption = when {
			episode -> listOfNotNull(item.episodeCode(), item.name).joinToString("  ·  ")
			item.type == BaseItemKind.PERSON -> null
			item.type == BaseItemKind.BOX_SET -> item.childCount?.let { "$it titles" }
			else -> listOfNotNull(item.productionYear?.toString(), item.minutesLeft()?.takeIf { wide }?.let { "${timeOf(it)} left" }, item.albumArtist).joinToString("  ·  ")
		},
		onClick = onClick ?: { actions.open(item) },
		onMenu = onMenu,
		onPlay = { actions.play(item) },
		onFocus = onFocus,
		modifier = modifier,
	) {
		CardName((if (episode) item.seriesName else null) ?: item.name.orEmpty())
		(if (wide) item.wideUrl(api) else item.posterUrl(api))?.let { Poster(it) }
		WatchedMark(item)
		if (mark != null) Chip(mark, ACCENT_COLOR, Color.White, Modifier.align(Alignment.TopStart).padding(6.dp))
		item.progress()?.let { ProgressLine(it) }
	}
}

private val SQUARE = setOf(BaseItemKind.AUDIO, BaseItemKind.MUSIC_ALBUM, BaseItemKind.MUSIC_ARTIST, BaseItemKind.PLAYLIST, BaseItemKind.PHOTO, BaseItemKind.PHOTO_ALBUM, BaseItemKind.TV_CHANNEL, BaseItemKind.LIVE_TV_CHANNEL)

/** Something that is not in the library but can be had. */
@Composable
internal fun FoundCard(item: DiscoverItem, onClick: () -> Unit, modifier: Modifier = Modifier, width: Dp? = 112.dp, onFocus: () -> Unit = {}) = Card(
	width = width,
	ratio = POSTER,
	title = item.title,
	caption = if (!item.because.isNullOrBlank()) "Like ${item.because}" else listOfNotNull(item.year?.toString(), when (item.kind) { "movie" -> "Film"; "anime" -> "Anime"; else -> "Series" }).joinToString("  ·  "),
	onClick = onClick,
	onFocus = onFocus,
	modifier = modifier,
) {
	CardName(item.title)
	item.poster?.let { Poster(it) }
	if (item.rating != null) Chip(
		text = "${if (item.kind == "anime") "MAL" else "IMDb"} ${ratingText(item.rating)}",
		background = if (item.kind == "anime") MAL_COLOR else RATING_COLOR,
		color = if (item.kind == "anime") Color.White else Color.Black,
		modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
	)
	if (item.inLibrary != null) Chip("In library", OWNED_COLOR, Color.White, Modifier.align(Alignment.BottomStart).padding(6.dp))
}

/**
 * A titled row of cards. Coming back into it returns to the card it was left on; the first time it starts at the first
 * card (or [start]), not at whatever is nearest.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T> CardRow(
	title: String,
	items: List<T>,
	key: (T) -> String,
	state: LazyListState,
	modifier: Modifier = Modifier,
	focusKey: String? = null,
	focusRequester: FocusRequester? = null,
	start: Int = 0,
	spacing: Dp = 14.dp,
	rowScroll: BringIntoViewSpec = LocalRowScroll.current,
	card: @Composable (T, Modifier) -> Unit,
) {
	val fallback = remember { FocusRequester() }
	Column(modifier) {
		if (title.isNotEmpty()) RowTitle(title)
		CompositionLocalProvider(LocalBringIntoViewSpec provides rowScroll) {
			LazyRow(
				state = state,
				contentPadding = PaddingValues(horizontal = EDGE, vertical = 6.dp),
				horizontalArrangement = Arrangement.spacedBy(spacing),
				modifier = Modifier.fillMaxWidth().focusRestorer(fallback).focusGroup(),
			) {
				itemsIndexed(items, key = { _, item -> key(item) }) { index, item ->
					card(
						item,
						Modifier
							.then(if (index == start.coerceIn(0, items.lastIndex)) Modifier.focusRequester(fallback) else Modifier)
							.then(if (focusRequester != null && key(item) == focusKey) Modifier.focusRequester(focusRequester) else Modifier),
					)
				}
			}
		}
	}
}

@Composable
internal fun RowTitle(text: String) = Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(start = EDGE, end = EDGE, bottom = 2.dp))

/** Sideways the focus stays near the left, with the card before it still in view. */
@OptIn(ExperimentalFoundationApi::class)
private object RowScroll : BringIntoViewSpec {
	override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = offset - containerSize * 0.17f
}

@OptIn(ExperimentalFoundationApi::class)
internal val LocalRowScroll = androidx.compose.runtime.staticCompositionLocalOf<BringIntoViewSpec> { RowScroll }

/** Something is loading. The ring has no size of its own and would fill the screen. */
@Composable
internal fun Spinner() = CircularProgressIndicator(Modifier.size(40.dp))
