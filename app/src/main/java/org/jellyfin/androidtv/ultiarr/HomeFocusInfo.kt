package org.jellyfin.androidtv.ultiarr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.browsing.composable.inforow.BaseItemInfoRow
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind

/** The card the remote is on, on the home screen. Set by the rows, read by [HomeFocusInfo]. */
object HomeFocus {
	val item = MutableStateFlow<BaseItemDto?>(null)
}

/**
 * Says what the highlighted card is: name, year, rating, length and the start of the plot. The official home screen
 * shows only a name under each card. The height is fixed so the rows below do not move as the remote does.
 */
@Composable
fun HomeFocusInfo() {
	val item by HomeFocus.item.collectAsState()

	Column(
		verticalArrangement = Arrangement.spacedBy(5.dp),
		modifier = Modifier
			.fillMaxWidth(0.72f)
			.height(104.dp)
			.padding(start = 56.dp, top = 2.dp),
	) {
		val shown = item ?: return@Column
		val media = shown.type in setOf(
			BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE, BaseItemKind.SEASON,
			BaseItemKind.VIDEO, BaseItemKind.MUSIC_VIDEO, BaseItemKind.PROGRAM, BaseItemKind.RECORDING,
		)
		val title = when (shown.type) {
			BaseItemKind.EPISODE -> listOfNotNull(shown.seriesName, shown.name).joinToString(" · ")
			else -> shown.name.orEmpty()
		}
		Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
		if (media) {
			BaseItemInfoRow(item = shown, mediaSource = null, includeRuntime = true)
			shown.overview?.takeIf { it.isNotBlank() }?.let {
				Text(it, color = Color(0xFFC8C8D0), fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
			}
		}
	}
}
