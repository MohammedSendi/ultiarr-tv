package org.jellyfin.androidtv.ultiarr

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.jellyfin.sdk.model.api.BaseItemDto
import timber.log.Timber

/**
 * Plays a YouTube trailer full screen inside the app: OK pauses, left and right jump ten seconds, Back leaves.
 * Some videos may not be shown outside YouTube, and some TVs have no web component; those open the YouTube app.
 */
class TrailerActivity : Activity() {
	private var web: WebView? = null
	private var spinner: View? = null
	private var started = false
	private var finished = false
	private val main = Handler(Looper.getMainLooper())
	private val video: String get() = intent.getStringExtra(VIDEO).orEmpty()

	@SuppressLint("SetJavaScriptEnabled")
	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
		if (!VIDEO_ID.matches(video)) return finish()

		val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
		val view = try {
			WebView(this)
		} catch (e: Exception) {
			// Thrown when the TV has no web component, or it is being updated.
			Timber.w(e, "No web component for trailers")
			return openApp()
		}
		web = view
		view.apply {
			setBackgroundColor(Color.BLACK)
			// The remote is handled here, so the page itself never takes the focus.
			isFocusable = false
			settings.javaScriptEnabled = true
			settings.domStorageEnabled = true
			settings.mediaPlaybackRequiresUserGesture = false
			settings.allowFileAccess = false
			settings.allowContentAccess = false
			addJavascriptInterface(Bridge(), "ultiarr")
			webChromeClient = object : WebChromeClient() {
				// Without this, Android shows a grey play sign before the video starts.
				override fun getDefaultVideoPoster() = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
			}
			webViewClient = object : WebViewClient() {
				// Nothing on the page may lead away from the trailer.
				override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = request?.isForMainFrame == true
				override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
					openApp()
					return true
				}
			}
			loadDataWithBaseURL(ORIGIN, page(video), "text/html", "utf-8", null)
		}
		root.addView(view, FrameLayout.LayoutParams(-1, -1))
		val density = resources.displayMetrics.density
		spinner = ProgressBar(this).also { root.addView(it, FrameLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt(), Gravity.CENTER)) }
		root.addView(TextView(this).apply {
			text = intent.getStringExtra(TITLE)
			setTextColor(Color.WHITE)
			textSize = 18f
			setPadding((32 * density).toInt(), (24 * density).toInt(), 0, 0)
			animate().alpha(0f).setStartDelay(4000).setDuration(600).start()
		})
		setContentView(root)
		main.postDelayed({ if (!started) openApp() }, GIVE_UP_MS)
	}

	private fun js(code: String) = web?.evaluateJavascript(code, null)

	override fun dispatchKeyEvent(event: KeyEvent): Boolean {
		val down = event.action == KeyEvent.ACTION_DOWN
		when (event.keyCode) {
			KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE,
			KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (down && event.repeatCount == 0) js("toggle()")
			KeyEvent.KEYCODE_MEDIA_PLAY -> if (down) js("play()")
			KeyEvent.KEYCODE_MEDIA_PAUSE -> if (down) js("pause()")
			KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) js("skip(10)")
			KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) js("skip(-10)")
			KeyEvent.KEYCODE_MEDIA_STOP -> if (down) finish()
			else -> return super.dispatchKeyEvent(event)
		}
		return true
	}

	override fun onPause() {
		super.onPause()
		// Leaving with Home must not leave the sound running.
		if (!isFinishing) finish()
	}

	override fun onDestroy() {
		main.removeCallbacksAndMessages(null)
		web?.let {
			(it.parent as? FrameLayout)?.removeView(it)
			it.destroy()
		}
		web = null
		super.onDestroy()
	}

	/** The way out when the trailer cannot be shown here. */
	private fun openApp() {
		if (finished || isFinishing) return
		finished = true
		val opened = YOUTUBE_APPS.any { app ->
			val link = if (app == null) "vnd.youtube:$video" else "https://www.youtube.com/watch?v=$video"
			runCatching {
				startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
			}.isSuccess
		}
		if (!opened) Toast.makeText(this, "This trailer cannot be played on this TV.", Toast.LENGTH_LONG).show()
		finish()
	}

	private inner class Bridge {
		@JavascriptInterface
		fun playing() {
			main.post {
				started = true
				spinner?.visibility = View.GONE
			}
		}

		@JavascriptInterface
		fun ended() {
			main.post { finish() }
		}

		@JavascriptInterface
		fun failed(code: String) {
			main.post {
				Timber.w("Trailer refused by the player: %s", code)
				openApp()
			}
		}
	}

	companion object {
		private const val VIDEO = "video"
		private const val TITLE = "title"
		private const val GIVE_UP_MS = 25_000L
		/** YouTube wants to know which app shows the video. */
		private const val ORIGIN = "https://org.jellyfin.androidtv.ultiarr"
		private val VIDEO_ID = Regex("[\\w-]{6,20}")

		/** Apps that play a YouTube link on a TV, in order; null is whichever app claims YouTube's own kind of link. */
		private val YOUTUBE_APPS = listOf(
			"com.google.android.youtube.tv", "com.amazon.firetv.youtube", "org.smarttube.stable",
			"com.teamsmart.videomanager.tv", "com.google.android.youtube", null,
		)

		fun play(context: Context, video: String, title: String?) =
			context.startActivity(Intent(context, TrailerActivity::class.java).putExtra(VIDEO, video).putExtra(TITLE, title))

		/** The YouTube trailer Jellyfin knows for a title, if there is one. */
		@JvmStatic
		fun videoOf(item: BaseItemDto): String? = item.remoteTrailers.orEmpty().firstNotNullOfOrNull { trailer ->
			val uri = runCatching { Uri.parse(trailer.url ?: "") }.getOrNull() ?: return@firstNotNullOfOrNull null
			val host = uri.host.orEmpty()
			val id = when {
				host.endsWith("youtube.com") -> runCatching { uri.getQueryParameter("v") }.getOrNull() ?: uri.lastPathSegment
				host == "youtu.be" -> uri.lastPathSegment
				else -> null
			}
			id?.takeIf { VIDEO_ID.matches(it) && it != "watch" }
		}

		private fun page(video: String) = """
			<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
			<meta name="referrer" content="strict-origin-when-cross-origin">
			<style>html,body,#p{margin:0;width:100%;height:100%;background:#000;overflow:hidden;border:0}</style></head><body><div id="p"></div><script>
			var p;
			function onYouTubeIframeAPIReady(){p=new YT.Player('p',{width:'100%',height:'100%',videoId:'$video',
			playerVars:{autoplay:1,controls:0,rel:0,fs:0,disablekb:1,iv_load_policy:3,playsinline:1,modestbranding:1,origin:'$ORIGIN'},
			events:{onReady:function(e){e.target.playVideo()},
			onStateChange:function(e){if(e.data===1)ultiarr.playing();if(e.data===0)ultiarr.ended()},
			onError:function(e){ultiarr.failed(String(e.data))}}})}
			function ok(){return p&&p.getPlayerState}
			function toggle(){if(ok())p.getPlayerState()===1?p.pauseVideo():p.playVideo()}
			function play(){if(ok())p.playVideo()}
			function pause(){if(ok())p.pauseVideo()}
			function skip(s){if(ok())p.seekTo(Math.max(0,p.getCurrentTime()+s),true)}
			var s=document.createElement('script');s.src='https://www.youtube.com/iframe_api';s.onerror=function(){ultiarr.failed('offline')};document.body.appendChild(s);
			</script></body></html>
		""".trimIndent()
	}
}
