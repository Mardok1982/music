package com.personale.musica

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlin.random.Random

/**
 * Servizio in primo piano: la musica continua a schermo spento e Android mostra
 * automaticamente la notifica (e i controlli sulla schermata di blocco) con
 * titolo, artista, copertina, indietro / play-pausa / avanti + il nostro tasto Stop.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var session: MediaSession? = null
    private var player: ExoPlayer? = null

    private val stopCommand = SessionCommand(ACTION_STOP, Bundle.EMPTY)

    /** Brani di fila che non si riescono a leggere: evita un giro infinito di errori. */
    private var consecutiveErrors = 0

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true // si mette in pausa se arriva una chiamata
            )
            .setHandleAudioBecomingNoisy(true) // pausa se stacchi le cuffie
            .setWakeMode(C.WAKE_MODE_LOCAL)    // CPU sveglia in standby
            .build()
        this.player = player
        player.addListener(PlayerFixes(player))

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopButton = CommandButton.Builder()
            .setDisplayName("Stop")
            .setIconResId(R.drawable.ic_stop)
            .setSessionCommand(stopCommand)
            .build()

        session = MediaSession.Builder(this, player)
            .setSessionActivity(openApp)
            .setCallback(Callback())
            .setCustomLayout(listOf(stopButton))
            .build()

        // Android 12+ a volte vieta di avviare il servizio in primo piano da background
        // (es. la musica riparte dopo una chiamata o dal tasto delle cuffie Bluetooth).
        // Prima questo faceva chiudere l'app: ora l'errore viene gestito senza crash.
        setListener(object : Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                Log.w(TAG, "Avvio in primo piano non consentito da Android in questo momento")
            }
        })
    }

    /**
     * - Casuale infinito: in modalità casuale la coda non finisce mai; a ogni giro
     *   l'ordine viene rimescolato, così non si ripete sempre la stessa sequenza.
     * - Se un file è rovinato o non leggibile, salta al successivo invece di fermarsi.
     */
    private inner class PlayerFixes(private val p: ExoPlayer) : Player.Listener {
        private var lastIndex = C.INDEX_UNSET

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            if (shuffleModeEnabled && p.repeatMode == Player.REPEAT_MODE_OFF) {
                p.repeatMode = Player.REPEAT_MODE_ALL
            }
            lastIndex = p.currentMediaItemIndex
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            // in casuale non si può spegnere la ripetizione: tra "tutti" e "uno" sì
            if (p.shuffleModeEnabled && repeatMode == Player.REPEAT_MODE_OFF) {
                p.repeatMode = Player.REPEAT_MODE_ALL
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val now = p.currentMediaItemIndex
            val tl = p.currentTimeline
            if (p.shuffleModeEnabled && !tl.isEmpty && lastIndex != C.INDEX_UNSET &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED &&
                reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT &&
                lastIndex == tl.getLastWindowIndex(true) &&
                now == tl.getFirstWindowIndex(true)
            ) {
                reshuffleStartingFrom(now)
            }
            lastIndex = now
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                lastIndex = p.currentMediaItemIndex
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) consecutiveErrors = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "Brano non leggibile, passo al successivo", error)
            consecutiveErrors++
            if (consecutiveErrors >= p.mediaItemCount.coerceAtMost(10)) return
            if (p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                p.prepare()
                p.play()
            }
        }

        /** Nuovo ordine casuale con il brano attuale come primo. */
        private fun reshuffleStartingFrom(current: Int) {
            val count = p.mediaItemCount
            if (count < 3) return
            val rest = (0 until count).filter { it != current }.shuffled()
            val order = intArrayOf(current) + rest.toIntArray()
            p.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(order, Random.nextLong()))
        }
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult {
            val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                .buildUpon().add(stopCommand).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(commands)
                .build()
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == ACTION_STOP) {
                session.player.run {
                    pause()
                    seekTo(0)
                    stop() // stato IDLE -> la notifica sparisce
                }
            }
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    // Se chiudi l'app dalle recenti mentre è in pausa, il servizio si spegne.
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player ?: return stopSelf()
        if (!player.playWhenReady || player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        player = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.personale.musica.STOP"
        private const val TAG = "Musica"
    }
}
