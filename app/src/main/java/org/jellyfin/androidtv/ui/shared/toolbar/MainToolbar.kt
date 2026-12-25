package org.jellyfin.androidtv.ui.shared.toolbar

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jellyfin.androidtv.R
import org.jellyfin.androidtv.auth.repository.SessionRepository
import org.jellyfin.androidtv.auth.repository.UserRepository
import org.jellyfin.androidtv.data.repository.UserViewsRepository
import org.jellyfin.androidtv.ui.NowPlayingComposable
import org.jellyfin.androidtv.ui.base.Icon
import org.jellyfin.androidtv.ui.base.ProfilePicture
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.button.ButtonColors
import org.jellyfin.androidtv.ui.base.button.ButtonDefaults
import org.jellyfin.androidtv.ui.base.button.IconButton
import org.jellyfin.androidtv.ui.base.button.IconButtonDefaults
import org.jellyfin.androidtv.ui.itemhandling.ItemLauncherHelper
import org.jellyfin.androidtv.ui.navigation.ActivityDestinations
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.playback.MediaManager
import org.jellyfin.androidtv.ui.settings.compat.SettingsViewModel
import org.jellyfin.androidtv.util.apiclient.getUrl
import org.jellyfin.androidtv.util.apiclient.primaryImage
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinActivityViewModel
import timber.log.Timber
import java.util.UUID

enum class MainToolbarActiveButton {
	User,
	Home,
	Search,
	Discover,
	Calendar,
	Library,

	None,
}

/** The person's libraries, kept between pages so the bar does not fill in anew on each of them. */
private object Libraries {
	val of = MutableStateFlow<Pair<UUID, List<BaseItemDto>>?>(null)
}

/**
 * ultiarr: the bar on top of every main page. Libraries have a place of their own in it, so nothing is more than a
 * press or two away. The open page is filled in, the button under the remote is white.
 */
@Composable
fun MainToolbar(
	activeButton: MainToolbarActiveButton = MainToolbarActiveButton.None,
	library: UUID? = null,
) {
	val userRepository = koinInject<UserRepository>()
	val api = koinInject<ApiClient>()
	val views = koinInject<UserViewsRepository>()
	val navigation = koinInject<NavigationRepository>()
	val mediaManager = koinInject<MediaManager>()
	val sessionRepository = koinInject<SessionRepository>()
	val settings = koinActivityViewModel<SettingsViewModel>()
	val activity = LocalActivity.current
	val scope = rememberCoroutineScope()
	val current = remember { FocusRequester() }

	// Prevent user image to disappear when signing out by skipping null values
	val user by remember { userRepository.currentUser.filterNotNull() }.collectAsState(null)
	val userImage = remember(user) { user?.primaryImage?.getUrl(api) }
	val known by Libraries.of.collectAsState()
	val libraries = known?.takeIf { it.first == user?.id }?.second.orEmpty()

	LaunchedEffect(user?.id) {
		val id = user?.id ?: return@LaunchedEffect
		runCatching { views.views.first().toList() }
			.onSuccess { Libraries.of.value = id to it }
			.onFailure { Timber.w(it, "Could not load the libraries") }
	}

	Row(
		horizontalArrangement = Arrangement.spacedBy(12.dp),
		verticalAlignment = Alignment.CenterVertically,
		modifier = Modifier
			.fillMaxWidth()
			.height(68.dp)
			.padding(start = 40.dp, end = 48.dp, top = 14.dp)
			.focusRestorer(current)
			.focusGroup(),
	) {
		Row(
			horizontalArrangement = Arrangement.spacedBy(4.dp),
			verticalAlignment = Alignment.CenterVertically,
			modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
		) {
			val searching = activeButton == MainToolbarActiveButton.Search
			IconButton(
				onClick = { if (!searching) navigation.navigate(Destinations.search()) },
				colors = tabColors(searching),
				modifier = if (searching) Modifier.focusRequester(current) else Modifier,
			) {
				Icon(ImageVector.vectorResource(R.drawable.ic_search), contentDescription = stringResource(R.string.lbl_search))
			}

			@Composable
			fun Tab(label: String, active: Boolean, fallback: Boolean = false, open: () -> Unit) = Button(
				onClick = { if (!active) open() },
				colors = tabColors(active),
				contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
				modifier = if (active || fallback) Modifier.focusRequester(current) else Modifier,
			) { Text(label, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1) }

			Tab(stringResource(R.string.lbl_home), activeButton == MainToolbarActiveButton.Home, fallback = activeButton == MainToolbarActiveButton.None || activeButton == MainToolbarActiveButton.User) {
				navigation.reset(Destinations.home, clearHistory = true)
			}
			for (view in libraries) Tab(view.name.orEmpty(), activeButton == MainToolbarActiveButton.Library && library == view.id) {
				scope.launch { navigation.navigate(ItemLauncherHelper.getUserViewDestination(view)) }
			}
			Tab("Discover", activeButton == MainToolbarActiveButton.Discover) { navigation.navigate(Destinations.discover) }
			Tab("Calendar", activeButton == MainToolbarActiveButton.Calendar) { navigation.navigate(Destinations.calendar) }
		}

		NowPlayingComposable(onFocusableChange = {})

		IconButton(onClick = { settings.show() }, colors = tabColors(false)) {
			Icon(ImageVector.vectorResource(R.drawable.ic_settings), contentDescription = stringResource(R.string.lbl_settings))
		}

		val painter = rememberAsyncImagePainter(userImage)
		val picture by painter.state.collectAsState()
		IconButton(
			onClick = {
				if (activeButton != MainToolbarActiveButton.User) {
					mediaManager.clearAudioQueue()
					sessionRepository.destroyCurrentSession()

					// Open login activity
					activity?.startActivity(ActivityDestinations.startup(activity))
					activity?.finishAfterTransition()
				}
			},
			colors = tabColors(activeButton == MainToolbarActiveButton.User),
			contentPadding = if (picture is AsyncImagePainter.State.Success) PaddingValues(3.dp) else IconButtonDefaults.ContentPadding,
		) {
			ProfilePicture(
				url = userImage,
				contentDescription = stringResource(R.string.lbl_switch_user),
				modifier = Modifier.aspectRatio(1f).clip(IconButtonDefaults.Shape),
			)
		}

		ToolbarClock()
	}
}

@Composable
private fun tabColors(active: Boolean): ButtonColors = ButtonDefaults.colors(
	containerColor = if (active) Color(0x33FFFFFF) else Color.Transparent,
	contentColor = if (active) Color.White else Color(0xFFC4C4CE),
	focusedContainerColor = Color.White,
	focusedContentColor = Color.Black,
)
