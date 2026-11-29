package app.streamshield

import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.util.Pair
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.net.URI

@androidx.annotation.OptIn(UnstableApi::class)
class UrlPlayerActivity : AppCompatActivity() {
    private lateinit var root: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var form: View
    private lateinit var inputLayout: TextInputLayout
    private lateinit var input: TextInputEditText
    private lateinit var videoFrame: AspectRatioFrameLayout
    private lateinit var playerView: PlayerView
    private var player: ExoPlayer? = null
    private var videoUri: Uri? = null
    private var resumePosition = C.TIME_UNSET
    private val fullscreenBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = setFullscreen(false)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_url_player)
        root = findViewById(R.id.url_player_root)
        toolbar = findViewById(R.id.url_player_toolbar)
        form = findViewById(R.id.url_player_form)
        inputLayout = findViewById(R.id.video_url_input_layout)
        input = findViewById(R.id.video_url_input)
        videoFrame = findViewById(R.id.video_url_frame)
        videoFrame.setAspectRatio(16f / 9f)
        playerView = findViewById(R.id.video_url_player)
        videoUri = state?.getString("videoUrl")?.let(Uri::parse)
        resumePosition = state?.getLong("position", C.TIME_UNSET) ?: C.TIME_UNSET

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsetsCompat.CONSUMED
        }
        onBackPressedDispatcher.addCallback(this, fullscreenBack)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        findViewById<View>(R.id.play_video_url).setOnClickListener { playEnteredUrl() }
        input.doAfterTextChanged { inputLayout.error = null }
        input.setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_GO) return@setOnEditorActionListener false
            playEnteredUrl()
            true
        }
        playerView.setFullscreenButtonClickListener(::setFullscreen)
        playerView.setErrorMessageProvider { error -> Pair(error.errorCode, getString(R.string.video_url_failed)) }
    }

    private fun playEnteredUrl() {
        val url = input.text.toString().trim()
        val parsed = runCatching { URI(url) }.getOrNull()
        if (parsed == null || !parsed.scheme.equals("https", true) || parsed.host == null || parsed.userInfo != null) {
            inputLayout.error = getString(R.string.video_url_invalid)
            return
        }
        WindowCompat.getInsetsController(window, root).hide(WindowInsetsCompat.Type.ime())
        input.clearFocus()
        YouTubeUrls.normalize(url)?.let { youtubeUrl ->
            startActivity(Intent(this, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = Uri.parse(youtubeUrl)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
            return
        }
        videoUri = Uri.parse(url).normalizeScheme()
        resumePosition = C.TIME_UNSET
        prepareVideo(playWhenReady = true)
    }

    private fun prepareVideo(playWhenReady: Boolean) {
        val uri = videoUri ?: return
        val mediaItem = MediaItem.Builder().setUri(uri).apply {
            if (uri.lastPathSegment?.endsWith(".m3u8", ignoreCase = true) == true) {
                setMimeType(MimeTypes.APPLICATION_M3U8)
            }
        }.build()
        val activePlayer = player ?: ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { createdPlayer ->
                player = createdPlayer
                playerView.player = createdPlayer
                createdPlayer.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playerView.keepScreenOn = isPlaying
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (fullscreenBack.isEnabled) setFullscreen(false)
                    }
                })
            }
        videoFrame.isVisible = true
        activePlayer.setMediaItem(mediaItem, resumePosition)
        activePlayer.playWhenReady = playWhenReady
        activePlayer.prepare()
    }

    private fun setFullscreen(fullscreen: Boolean) {
        fullscreenBack.isEnabled = fullscreen
        toolbar.isVisible = !fullscreen
        form.isVisible = !fullscreen
        videoFrame.setAspectRatio(if (fullscreen) 0f else 16f / 9f)
        playerView.setFullscreenButtonState(fullscreen)
        val insets = WindowCompat.getInsetsController(window, root)
        if (fullscreen) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    override fun onStart() {
        super.onStart()
        prepareVideo(playWhenReady = false)
    }

    override fun onPause() {
        player?.pause()
        super.onPause()
    }

    private fun positionToRestore(): Long = player?.let {
        if (it.isCurrentMediaItemLive) C.TIME_UNSET else it.currentPosition
    } ?: resumePosition

    override fun onStop() {
        resumePosition = positionToRestore()
        playerView.player = null
        playerView.keepScreenOn = false
        player?.release()
        player = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("videoUrl", videoUri?.toString())
        outState.putLong("position", positionToRestore())
        super.onSaveInstanceState(outState)
    }
}
