package org.jellyfin.androidtv.ultiarr

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemMutationRepository
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.UpdateUserItemDataDto
import org.koin.compose.koinInject
import timber.log.Timber

/** What can be done with a title without opening it. Shown when OK is held on a card. */
@Composable
internal fun ItemMenu(item: BaseItemDto, onClose: () -> Unit, onChanged: () -> Unit, onItsPage: Boolean = false, onPlay: ((Int?) -> Unit)? = null) {
	val context = LocalContext.current
	// The menu is gone before the server answers, so this may not be tied to the menu itself.
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	val actions = rememberActions()
	val api = koinInject<ApiClient>()
	val mutations = koinInject<ItemMutationRepository>()
	val played = item.userData?.played == true
	val favorite = item.userData?.isFavorite == true
	val resumable = item.minutesLeft() != null && item.type != BaseItemKind.SERIES
	val playable = item.type in setOf(BaseItemKind.MOVIE, BaseItemKind.EPISODE, BaseItemKind.VIDEO)
	val group = item.type == BaseItemKind.SERIES || item.type == BaseItemKind.SEASON
	val markable = playable || group
	// Some of it is watched, so both ways make sense.
	val partly = group && !played && ((item.userData?.playedPercentage ?: 0.0) > 0 || (item.userData?.unplayedItemCount ?: 0) < (item.childCount ?: 0) && item.type == BaseItemKind.SEASON)
	var subtitles by remember { mutableStateOf(false) }

	if (subtitles) return SubtitleDialog(item, onClose, onChanged)

	OptionDialog(
		title = listOfNotNull(item.seriesName.takeIf { item.type == BaseItemKind.EPISODE }, item.name).joinToString("  ·  "),
		options = listOfNotNull(
			if (playable) Option("play", if (resumable) "Continue" else "Play") else null,
			if (playable && resumable) Option("restart", "Play from the start") else null,
			if (!onItsPage) Option("open", "Open") else null,
			if (markable && !played) Option("watched", "Mark as watched") else null,
			if (markable && (played || partly)) Option("unwatched", "Mark as unwatched") else null,
			if (playable && resumable) Option("clear", "Clear progress") else null,
			if (markable) Option("subtitles", "Subtitles…") else null,
			Option("favorite", if (favorite) "Remove from favourites" else "Add to favourites"),
		),
		selected = emptySet(),
		onPick = pick@{ pick ->
			if (pick == "subtitles") {
				subtitles = true
				return@pick
			}
			onClose()
			when (pick) {
				"play" -> if (onPlay != null) onPlay(null) else actions.play(item)
				"restart" -> if (onPlay != null) onPlay(0) else actions.play(item, 0)
				"open" -> actions.open(item)
				else -> scope.launch {
					runCatching {
						when (pick) {
							"watched" -> mutations.setPlayed(item.id, true)
							"unwatched" -> mutations.setPlayed(item.id, false)
							// Only where it was left is forgotten; something watched before stays watched.
							"clear" -> withContext(Dispatchers.IO) { api.itemsApi.updateItemUserData(itemId = item.id, data = UpdateUserItemDataDto(playbackPositionTicks = 0, playedPercentage = 0.0, played = played)).content }
							else -> mutations.setFavorite(item.id, !favorite)
						}
					}.onSuccess { onChanged() }.onFailure {
						Timber.w(it, "Could not change the item")
						Toast.makeText(context, "Jellyfin did not accept the change.", Toast.LENGTH_LONG).show()
					}
				}
			}
		},
		onClose = onClose,
	)
}

/** Deleting takes two presses, and the first one stands on No. */
@Composable
internal fun DeleteDialog(item: BaseItemDto, onClose: () -> Unit, onDeleted: () -> Unit) {
	val scope = rememberCoroutineScope()
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	var busy by remember { mutableStateOf(false) }
	OptionDialog(
		title = "Delete ${item.name} and its files for good?",
		options = listOf(Option("no", "No, keep it"), Option("yes", "Yes, delete it")),
		selected = emptySet(),
		onPick = { pick ->
			if (busy) Unit
			else if (pick == "no") onClose()
			else {
				busy = true
				scope.launch {
					runCatching { withContext(Dispatchers.IO) { api.libraryApi.deleteItem(item.id) } }
						.onSuccess { onClose(); onDeleted() }
						.onFailure {
							Timber.w(it, "Could not delete the item")
							busy = false
							onClose()
							Toast.makeText(context, "Jellyfin could not delete it.", Toast.LENGTH_LONG).show()
						}
				}
			}
		},
		// Once it is being deleted the page stays until that is done, as it has to close too.
		onClose = { if (!busy) onClose() },
	)
}
