package scouterkit.ssh

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Added to Vox when it is built as a part of Shell (shell/prepare-vox.py).
//
// What goes on without a screen: podcasts being made, one after the other, and sound being played, each with pause,
// play and stop in the notification, on the lock screen, on headphones and in the car. The rest of the app gives
// orders (an intent with "do") and hears how it goes: the broadcast SAYS after every change, only to this app.
// Ends itself when nothing is made or played any more.
class NowService : Service() {
    companion object {
        const val SAYS = "home.shell.NOW"
        private const val PLAYER = 7310
        private const val MAKER = 7311
        private val main = Handler(Looper.getMainLooper())
        private var here: NowService? = null
        private var told: Podcasts.Job? = null // the one whose failure has been said

        // Something began, changed or ended, also when one of Vox's own screens did it.
        fun poke(c: Context?) {
            main.post {
                val s = here
                if (s != null) s.look()
                else if (c != null && (Podcasts.job?.finished == false || PodcastPlayer.playing) && !elsewhere())
                    runCatching { c.startForegroundService(Intent(c, NowService::class.java)) }
            }
        }

        // A drive with Learn has its own buttons and its own notification.
        private fun elsewhere() = Learn.session != null
    }

    private val waiting = ArrayDeque<File>()
    private var fetching = false
    private var order = "" // the job this answers, so that the one who gave it knows
    private var wrong = ""
    private var worked = 0L // time spent on this episode, pauses not counted
    private var ticked = 0L
    private var timed: Podcasts.Job? = null
    private var session: MediaSession? = null
    private var wake: PowerManager.WakeLock? = null
    private var pausedAt = 0L
    private var front = MAKER // the notification that keeps this service alive, and what it looks like
    private var shown: Notification? = null
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { PodcastPlayer.pause() }
    }
    private val tick = Runnable { look() }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        here = this
        val nm = getSystemService(NotificationManager::class.java)
        waiting += (prefs().getString("now_waiting", "") ?: "").split("\n").filter { it.isNotEmpty() }.map { File(Podcasts.dir(this), it) }.filter { it.exists() }
        nm.createNotificationChannel(NotificationChannel("playing", "Playing", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel("making", "Podcasts being made", NotificationManager.IMPORTANCE_LOW))
        registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    }

    override fun onDestroy() {
        here = null
        main.removeCallbacks(tick)
        runCatching { unregisterReceiver(unplugged) }
        session?.release()
        if (wake?.isHeld == true) wake?.release()
        super.onDestroy()
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        // Android wants a notification at once, whatever comes of the order: the one that is there, so that nothing flickers.
        shown?.let { startForeground(front, it) } ?: startForeground(MAKER, making("One moment", "", -1, false))
        wrong = ""
        obey(i?.getStringExtra("do") ?: "", i)
        look()
        return START_NOT_STICKY
    }

    private fun prefs() = getSharedPreferences("podcasts", Context.MODE_PRIVATE)

    private fun obey(what: String, i: Intent?) {
        val p = PodcastPlayer
        when (what) {
            "make" -> {
                i?.getStringExtra("job")?.let { take(File(it)) }
                if (wrong.isEmpty() && !KokoroModel.ready(this)) { if (i?.getBooleanExtra("voices", false) == true) fetch() else wrong = "voices" }
            }
            "voices" -> fetch()
            "play" -> {
                val f = i?.getStringExtra("path")?.let { File(it) }
                val j = Podcasts.job
                if (f == null) { if (p.file != null) p.play() else if (j != null) p.listen(this, j, j.title) }
                else if (p.file == f) p.play()
                else if (j != null && !j.finished && Podcasts.audioOf(j.script) == f) { if (!p.listen(this, j, j.title)) wrong = "A few seconds more: it has only just begun." }
                else if (!f.canRead()) wrong = "This cannot be played: ${f.name}"
                else p.toggle(this, f, i?.getStringExtra("title") ?: f.nameWithoutExtension)
            }
            "pause" -> p.pause()
            "stop" -> p.stop()
            "seek" -> p.seekTo(i!!.getIntExtra("ms", 0))
            "by" -> p.seekBy(i!!.getIntExtra("ms", 0))
            "make-pause" -> Podcasts.job?.paused = true
            "make-on" -> Podcasts.job?.paused = false
            "make-stop" -> { waiting.clear(); Podcasts.job?.stop?.set(true) }
        }
    }

    // A job is a file {title, script}, and for a lesson {subject, quiz, next} too: it goes where Podcasts and Learn keep theirs.
    private fun take(job: File) {
        order = job.name
        runCatching {
            val o = JSONObject(job.readText())
            job.delete()
            val title = o.getString("title")
            val f = Podcasts.add(this, o.getString("script"), title)
            o.optJSONArray("quiz")?.let { quiz ->
                val all = Learn.lessons(this)
                val asked = o.getString("subject")
                val subject = (Learn.subjects(this) + all.map { it.subject }).firstOrNull { it.equals(asked, true) } ?: asked
                Learn.save(f, subject, all.count { it.subject == subject } + 1, title, List(quiz.length()) { Learn.Question.of(quiz.getJSONObject(it)) }, o.optString("next"))
                Learn.addSubject(this, subject)
            }
            waiting += f
        }.onFailure { wrong = "The script could not be kept: ${it.message}" }
    }

    // The voices are large (360 MB), so they come only when the person said so.
    private fun fetch() {
        if (fetching || KokoroModel.progress >= 0) return
        fetching = true
        Thread({
            val e = KokoroModel.download(applicationContext)
            main.post { fetching = false; if (e != null) wrong = e; look() }
        }, "voices").start()
    }

    // Looks at everything once: starts the next episode, shows how it goes, or ends.
    private fun look() {
        main.removeCallbacks(tick)
        val p = PodcastPlayer
        if (Podcasts.job?.finished != false && KokoroModel.bench?.finished != false && KokoroModel.ready(this)) {
            while (waiting.isNotEmpty() && Podcasts.makeFile(this, waiting.removeFirst()) == null) { /* nothing in it to read */ }
        }
        prefs().edit().putString("now_waiting", waiting.joinToString("\n") { it.name }).apply()
        val j = Podcasts.job?.takeIf { !it.finished }
        val now = SystemClock.elapsedRealtime()
        if (j !== timed) { timed = j; worked = 0; ticked = now }
        if (j?.paused == false) worked += now - ticked
        ticked = now
        hold(fetching || j != null && !j.paused)

        val nm = getSystemService(NotificationManager::class.java)
        val plays = p.file != null && !elsewhere()
        if (plays && !p.playing) { if (pausedAt == 0L) pausedAt = now } else pausedAt = 0
        val player = if (plays) player() else null
        val maker = when {
            fetching -> making("Getting the voices", "Once, ${KokoroModel.bytes / 1_000_000} MB", (KokoroModel.progress.coerceAtLeast(0) * 100 / KokoroModel.bytes).toInt(), false)
            j != null -> making(j.title, if (j.paused) "Paused" else if (j.stage == "Encoding") "Nearly done" else "Being made" + left(j).let { if (it > 0) ", ${it / 60_000 + 1} min left" else "" },
                (j.done * 100L / j.total).toInt().coerceIn(0, 100), true, j.paused)
            else -> null
        }
        tell(j)
        val first = player ?: maker
        if (first == null) {
            session?.release()
            session = null
            shown = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            nm.cancel(PLAYER)
            nm.cancel(MAKER)
            stopSelf()
            return
        }
        front = if (player != null) PLAYER else MAKER
        shown = first
        startForeground(front, first)
        if (player != null && maker != null) nm.notify(MAKER, maker)
        else nm.cancel(if (player != null) MAKER else PLAYER)
        if (maker != null) main.postDelayed(tick, 3000)
        else if (pausedAt > 0) { // left alone for ten minutes: its place is kept, the rest goes
            if (now - pausedAt > 10 * 60_000) p.stop() else main.postDelayed(tick, 10 * 60_000L + 1000)
        }
    }

    private fun left(j: Podcasts.Job) = if (j.done > 80) worked * (j.total - minOf(j.done, j.total)) / j.done else -1L

    private fun hold(on: Boolean) {
        if (on && wake?.isHeld != true) wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "shell:podcast").apply { acquire(6 * 60 * 60_000L) }
        else if (!on && wake?.isHeld == true) wake?.release()
    }

    private fun tell(j: Podcasts.Job?) {
        val o = JSONObject().put("order", order)
        if (j != null) o.put("make", JSONObject().put("title", j.title).put("done", minOf(1.0, j.done.toDouble() / j.total)).put("left", left(j))
            .put("on", !j.paused).put("stage", j.stage).put("path", Podcasts.audioOf(j.script).path).put("made", j.madeMs())
            .put("waiting", JSONArray(waiting.map { it.nameWithoutExtension.replace('-', ' ') })))
        if (fetching) o.put("fetch", JSONObject().put("done", KokoroModel.progress.coerceAtLeast(0)).put("size", KokoroModel.bytes))
        val p = PodcastPlayer
        p.file?.let {
            o.put("play", JSONObject().put("title", p.title).put("path", it.path).put("pos", p.position).put("dur", p.duration)
                .put("at", System.currentTimeMillis()).put("on", p.playing && !p.waiting).put("wait", p.waiting).put("early", p.early))
        }
        val last = Podcasts.job
        if (last !== told && last?.error != null) {
            told = last
            if (last.error != "Stopped" && wrong.isEmpty()) wrong = last.error!!
        }
        o.put("wrong", wrong)
        sendBroadcast(Intent(SAYS).setPackage(packageName).putExtra("now", o.toString()))
    }

    // ---- the notifications

    private fun does(what: String, ms: Int = 0): PendingIntent = PendingIntent.getForegroundService(this, "$what$ms".hashCode(),
        Intent(this, NowService::class.java).putExtra("do", what).putExtra("ms", ms), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun opens(): PendingIntent = PendingIntent.getActivity(this, 7312, Intent(this, PodcastActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)

    private fun button(icon: Int, says: String, what: PendingIntent) =
        Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource("android", icon), says, what).build()

    private fun making(title: String, text: String, percent: Int, buttons: Boolean, paused: Boolean = false): Notification {
        val b = Notification.Builder(this, "making").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle(title).setContentText(text)
            .setContentIntent(opens()).setOngoing(true).setOnlyAlertOnce(true).setProgress(100, percent.coerceAtLeast(0), percent < 0)
        if (buttons) {
            b.addAction(if (paused) button(android.R.drawable.ic_media_play, "Go on", does("make-on")) else button(android.R.drawable.ic_media_pause, "Pause", does("make-pause")))
            b.addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "Stop", does("make-stop")))
        }
        return b.build()
    }

    private fun player(): Notification {
        val p = PodcastPlayer
        val s = session ?: MediaSession(this, "Shell").also { m ->
            session = m
            m.setCallback(object : MediaSession.Callback() {
                override fun onPlay() = p.play()
                override fun onPause() = p.pause()
                override fun onStop() = p.stop()
                override fun onSeekTo(pos: Long) = p.seekTo(pos.toInt())
                override fun onSkipToNext() = p.seekBy(30_000)
                override fun onSkipToPrevious() = p.seekBy(-15_000)
                override fun onFastForward() = p.seekBy(30_000)
                override fun onRewind() = p.seekBy(-15_000)
                override fun onCustomAction(what: String, extras: android.os.Bundle?) { if (what == "stop") p.stop() }
            })
        }
        s.isActive = !KokoroModel.carHolds // Car mode has the car's buttons
        s.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, p.title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Shell")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, p.duration.toLong()).build())
        s.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (p.waiting) PlaybackState.STATE_BUFFERING else if (p.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, p.position.toLong(), 1f)
            .addCustomAction("stop", "Stop", android.R.drawable.ic_menu_close_clear_cancel).build())
        val b = Notification.Builder(this, "playing").setSmallIcon(android.R.drawable.ic_media_play).setContentTitle(p.title).setContentText("Shell")
            .setContentIntent(opens()).setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setOngoing(p.playing).setDeleteIntent(does("stop"))
        b.addAction(button(android.R.drawable.ic_media_rew, "Back 15 seconds", does("by", -15_000)))
        b.addAction(if (p.playing) button(android.R.drawable.ic_media_pause, "Pause", does("pause")) else button(android.R.drawable.ic_media_play, "Play", does("play")))
        b.addAction(button(android.R.drawable.ic_media_ff, "On 30 seconds", does("by", 30_000)))
        b.addAction(button(android.R.drawable.ic_menu_close_clear_cancel, "Stop", does("stop")))
        return b.setStyle(Notification.MediaStyle().setMediaSession(s.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
    }
}
