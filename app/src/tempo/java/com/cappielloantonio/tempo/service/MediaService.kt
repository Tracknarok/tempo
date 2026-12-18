package com.cappielloantonio.tempo.service

import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.app.TaskStackBuilder
import android.content.Intent
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession.ControllerInfo
import com.cappielloantonio.tempo.dlna.DlnaMode
import com.cappielloantonio.tempo.dlna.DlnaPlayer
import com.cappielloantonio.tempo.repository.AutomotiveRepository
import com.cappielloantonio.tempo.ui.activity.MainActivity
import com.cappielloantonio.tempo.util.Constants
import com.cappielloantonio.tempo.util.DownloadUtil
import com.cappielloantonio.tempo.util.Preferences
import com.cappielloantonio.tempo.util.ReplayGainUtil
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

@UnstableApi
class MediaService : MediaLibraryService(), SessionAvailabilityListener, DlnaMode.Controller {
    private var dlnaPlayer: DlnaPlayer? = null
    private lateinit var automotiveRepository: AutomotiveRepository
    private lateinit var player: ExoPlayer
    private lateinit var castPlayer: CastPlayer
    private lateinit var mediaLibrarySession: MediaLibrarySession

    override fun onCreate() {
        super.onCreate()

        initializeRepository()
        initializePlayer()
        initializeCastPlayer()
        initializeMediaLibrarySession()
        initializePlayerListener()
        DlnaMode.attach(this)

        setPlayer(
                null,
                if (this::castPlayer.isInitialized && castPlayer.isCastSessionAvailable) castPlayer else player
        )
    }

    override fun onGetSession(controllerInfo: ControllerInfo): MediaLibrarySession {
        return mediaLibrarySession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaLibrarySession.player

        if (!player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        DlnaMode.detach(this)
        releasePlayer()
        super.onDestroy()
    }

    private fun initializeRepository() {
        automotiveRepository = AutomotiveRepository()
    }

    private fun initializePlayer() {
        player = ExoPlayer.Builder(this)
                .setRenderersFactory(getRenderersFactory())
                .setMediaSourceFactory(getMediaSourceFactory())
                .setAudioAttributes(AudioAttributes.DEFAULT, true)
                .setHandleAudioBecomingNoisy(true)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .setLoadControl(initializeLoadControl())
                .build()
    }

    private fun initializeCastPlayer() {
        if (GoogleApiAvailability.getInstance()
                        .isGooglePlayServicesAvailable(this) == ConnectionResult.SUCCESS
        ) {
            castPlayer = CastPlayer(CastContext.getSharedInstance(this))
            castPlayer.setSessionAvailabilityListener(this)
        }
    }

    private fun initializeMediaLibrarySession() {
        val sessionActivityPendingIntent =
                TaskStackBuilder.create(this).run {
                    addNextIntent(Intent(this@MediaService, MainActivity::class.java))
                    getPendingIntent(0, FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT)
                }

        mediaLibrarySession =
                MediaLibrarySession.Builder(this, player, createLibrarySessionCallback())
                        .setSessionActivity(sessionActivityPendingIntent)
                        .build()
    }

    private fun createLibrarySessionCallback(): MediaLibrarySession.Callback {
        return MediaLibrarySessionCallback(this, automotiveRepository)
    }

    private fun initializePlayerListener() {
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem == null) return

                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                    MediaManager.setLastPlayedTimestamp(mediaItem)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                ReplayGainUtil.setReplayGain(player, tracks)
                MediaManager.scrobble(player.currentMediaItem, false)

                if (player.currentMediaItemIndex + 1 == player.mediaItemCount)
                    MediaManager.continuousPlay(player.currentMediaItem)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) {
                    MediaManager.setPlayingPausedTimestamp(
                            player.currentMediaItem,
                            player.currentPosition
                    )
                } else {
                    MediaManager.scrobble(player.currentMediaItem, false)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                super.onPlaybackStateChanged(playbackState)

                if (!player.hasNextMediaItem() &&
                        playbackState == Player.STATE_ENDED &&
                        player.mediaMetadata.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC
                ) {
                    MediaManager.scrobble(player.currentMediaItem, true)
                    MediaManager.saveChronology(player.currentMediaItem)
                }
            }

            override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
            ) {
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)

                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    if (oldPosition.mediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC) {
                        MediaManager.scrobble(oldPosition.mediaItem, true)
                        MediaManager.saveChronology(oldPosition.mediaItem)
                    }

                    if (newPosition.mediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC) {
                        MediaManager.setLastPlayedTimestamp(newPosition.mediaItem)
                    }
                }
            }
        })
    }

    private fun initializeLoadControl(): DefaultLoadControl {
        return DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                        (DefaultLoadControl.DEFAULT_MIN_BUFFER_MS * Preferences.getBufferingStrategy()).toInt(),
                        (DefaultLoadControl.DEFAULT_MAX_BUFFER_MS * Preferences.getBufferingStrategy()).toInt(),
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                        DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .build()
    }

    private fun setPlayer(oldPlayer: Player?, newPlayer: Player) {
        if (oldPlayer === newPlayer) return
        oldPlayer?.stop()
        mediaLibrarySession.player = newPlayer
    }

    override fun lyricsPositionMs(mediaId: String, fallback: Long): Long =
        dlnaPlayer?.lyricsPositionMs(mediaId, fallback) ?: fallback

    override fun enable(port: Int, mp3: Boolean) {
        if (dlnaPlayer != null) return
        val old = mediaLibrarySession.player
        if (old !== player) {
            DlnaMode.update(false, false, "Disconnect Chromecast before enabling DLNA.", -1)
            return
        }
        if (!DlnaPlayer.supports(old.currentMediaItem)) {
            DlnaMode.update(false, false, "Choose a Navidrome track to start.", -1)
            return
        }
        val items = (0 until old.mediaItemCount).map { old.getMediaItemAt(it) }
        val index = old.currentMediaItemIndex
        val position = old.currentPosition
        val autoplay = old.playWhenReady
        val repeat = old.repeatMode
        val shuffle = old.shuffleModeEnabled
        try {
            val remote = DlnaPlayer(this, port, mp3)
            dlnaPlayer = remote
            old.pause()
            old.stop()
            remote.setMediaItems(items, index, position)
            remote.repeatMode = repeat
            remote.shuffleModeEnabled = shuffle
            remote.prepare()
            mediaLibrarySession.player = remote
            DlnaMode.update(true, false, "DLNA enabled · use Tempo playback controls.", -1)
            if (autoplay) remote.play()
        } catch (_: Exception) {
            mediaLibrarySession.player = player
            dlnaPlayer?.release()
            dlnaPlayer = null
            player.prepare()
            if (autoplay) player.play()
            DlnaMode.update(false, false, "DLNA unavailable: check the private address and disable Legacy authentication.", -1)
        }
    }

    private fun restoreLocal(remote: DlnaPlayer, items: List<MediaItem>, index: Int,
                             position: Long, repeat: Int, autoplay: Boolean, forced: Boolean) {
        if (dlnaPlayer !== remote) return
        try {
            // Always start paused. Resume only if the remote Stop was confirmed
            // and playback was active when the normal handoff began.
            player.pause()
            player.setMediaItems(items)
            if (items.isNotEmpty()) player.seekTo(index.coerceIn(0, items.lastIndex), position)
            player.repeatMode = repeat
            player.shuffleModeEnabled = remote.shuffleModeEnabled
            player.prepare()
            mediaLibrarySession.player = player
            dlnaPlayer = null
            remote.release()
            DlnaMode.update(false, false,
                    if (forced) "Local playback paused · remote stop not confirmed."
                    else "Local playback", -1)
            if (!forced && autoplay && items.isNotEmpty()) player.play()
        } catch (_: Exception) {
            player.pause()
            mediaLibrarySession.player = player
            dlnaPlayer = null
            remote.release()
            DlnaMode.update(false, false, "Local playback selected. Choose a track again.", -1)
        }
    }

    override fun disable() {
        val remote = dlnaPlayer ?: return
        val items = (0 until remote.mediaItemCount).map { remote.getMediaItemAt(it) }
        val index = remote.currentMediaItemIndex
        val position = remote.currentPosition
        val autoplay = remote.playWhenReady
        val repeat = remote.repeatMode
        remote.disconnect { success ->
            if (success) restoreLocal(remote, items, index, position, repeat, autoplay, false)
        }
    }

    override fun forceDisable() {
        val remote = dlnaPlayer ?: return
        val items = (0 until remote.mediaItemCount).map { remote.getMediaItemAt(it) }
        val index = remote.currentMediaItemIndex
        val position = remote.currentPosition
        val repeat = remote.repeatMode
        if (!remote.abandonImmediately()) return
        restoreLocal(remote, items, index, position, repeat, false, true)
    }

    override fun volume(delta: Int) { dlnaPlayer?.adjustVolume(delta) }

    private fun releasePlayer() {
        if (this::castPlayer.isInitialized) castPlayer.setSessionAvailabilityListener(null)
        if (this::castPlayer.isInitialized) castPlayer.release()
        mediaLibrarySession.release()
        dlnaPlayer?.release()
        dlnaPlayer = null
        player.release()
        automotiveRepository.deleteMetadata()
        clearListener()
    }

    private fun getRenderersFactory() = DownloadUtil.buildRenderersFactory(this, false)

    private fun getMediaSourceFactory() =
            DefaultMediaSourceFactory(this).setDataSourceFactory(DownloadUtil.getDataSourceFactory(this))

    override fun onCastSessionAvailable() {
        if (dlnaPlayer == null) setPlayer(player, castPlayer)
    }

    override fun onCastSessionUnavailable() {
        if (dlnaPlayer == null) setPlayer(castPlayer, player)
    }
}