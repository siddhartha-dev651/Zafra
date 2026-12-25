@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package com.family.zafra

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File

data class Progress(val title: String, val percent: Int? = null)

object Jobs {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val state = MutableStateFlow<Progress?>(null)
    var current: Job? = null
}

fun MixViewModel.longJob(message: String, block: suspend () -> Unit): Job {
    Jobs.current?.takeIf { it.isActive }?.let { done.value = "Another task is already running"; return it }
    val app = getApplication<Application>()
    done.value = ""
    edit { it.copy(status = message) }
    Jobs.state.value = Progress(message)
    val job = Jobs.scope.launch(start = CoroutineStart.LAZY) {
        var result = "Completed"
        var detail = "Saved to Movies/Zafra"
        try {
            block()
            edit { it.copy(status = "") }
            if (done.value.isNotEmpty()) detail = done.value
        } catch (e: CancellationException) {
            result = "Cancelled"
            detail = message
            edit { it.copy(status = "") }
            throw e
        } catch (e: Throwable) {
            result = "Failed"
            detail = e.message ?: "Unknown error"
            edit { it.copy(status = "Failed: $detail") }
        } finally {
            Jobs.state.value = null
            channel(app)
            app.getSystemService(NotificationManager::class.java).notify(2, NotificationCompat.Builder(app, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle(result)
                .setContentText(detail)
                .setAutoCancel(true)
                .build())
        }
    }
    Jobs.current = job
    ContextCompat.startForegroundService(app, Intent(app, ExportService::class.java))
    job.start()
    return job
}

suspend fun transform(ctx: Context, out: File, encoder: Codec.EncoderFactory? = null, start: Transformer.() -> Unit): File =
    withContext(Dispatchers.Main) {
        val builder = Transformer.Builder(ctx).setAudioMimeType(MimeTypes.AUDIO_AAC)
        if (encoder != null) builder.setEncoderFactory(encoder).setVideoMimeType(MimeTypes.VIDEO_H264)
        val finished = CompletableDeferred<Unit>()
        val t = builder.addListener(object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) { finished.complete(Unit) }
            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                finished.completeExceptionally(exportException)
            }
        }).build()
        val holder = ProgressHolder()
        try {
            t.start()
            while (!finished.isCompleted) {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE)
                    Jobs.state.update { it?.copy(percent = holder.progress) }
                withTimeoutOrNull(500) { finished.join() }
            }
            finished.await()
            out
        } catch (e: Throwable) {
            t.cancel()
            out.delete()
            throw e
        }
    }

private const val CHANNEL = "export"
private const val CANCEL = "com.family.zafra.CANCEL"
private fun channel(context: Context) = context.getSystemService(NotificationManager::class.java)
    .createNotificationChannel(NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW))

class ExportService : Service() {
    private val scope = MainScope()
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastStart = 0

    override fun onBind(intent: Intent?) = null
    override fun onCreate() { super.onCreate(); channel(this) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        if (intent?.action == CANCEL) Jobs.current?.cancel()
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            else -> 0
        }
        ServiceCompat.startForeground(this, 1, notification(Jobs.state.value), type)
        if (wakeLock == null) wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zafra:export").apply { acquire(3 * 60 * 60 * 1000L) }
        watcher?.cancel()
        watcher = scope.launch {
            Jobs.state.collect {
                if (it == null) {
                    ServiceCompat.stopForeground(this@ExportService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStart)
                } else getSystemService(NotificationManager::class.java).notify(1, notification(it))
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(p: Progress?): Notification = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_upload)
        .setContentTitle(p?.title ?: "Zafra")
        .setProgress(100, p?.percent ?: 0, p?.percent == null)
        .setOngoing(true).setOnlyAlertOnce(true)
        .addAction(0, "Cancel", PendingIntent.getService(this, 0,
            Intent(this, ExportService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE))
        .build()

    override fun onTimeout(startId: Int, fgsType: Int) { Jobs.current?.cancel(); stopSelf() }
    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }
}