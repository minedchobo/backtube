package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.AlarmClock
import android.provider.MediaStore
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File

/**
 * 귤튜브: 곡을 알람음(벨소리·알림음)으로 쓰기.
 * 삼성 시계 앱의 '스포티파이' 알람은 두 회사 사이 제휴라 다른 앱이 끼어들 수 없음 → 대신 곡 소리를 폰의
 * 알람음 목록(Alarms/귤튜브)에 넣어 시계 앱 → 알람 → 알람음에서 고를 수 있게 함. 인터넷 없이도 울림.
 */
object BtAlarmSound {
    @Volatile private var busy = false

    fun save(a: Activity, url: String, title: String) {
        if (Build.VERSION.SDK_INT < 29) {
            Toast.makeText(a, "안드로이드 10 이상에서만 돼요", Toast.LENGTH_SHORT).show(); return
        }
        if (busy) { Toast.makeText(a, "알람음을 만드는 중이에요", Toast.LENGTH_SHORT).show(); return }
        busy = true
        Toast.makeText(a, "알람음으로 만드는 중… (몇 초 걸려요)", Toast.LENGTH_SHORT).show()
        val app = a.applicationContext
        val name = BtLyrics.displayTitle(title).ifBlank { title }.replace(Regex("""[\/:*?"<>|]"""), " ").trim().take(80)
        Thread({
            val ok = runCatching {
                val info = StreamInfo.getInfo(NewPipe.getService(0), url)
                val auds = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                val orig = auds.filter { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL }.ifEmpty { auds }
                // 시계 앱이 확실히 읽는 m4a
                val s = orig.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate } ?: error("no m4a")
                val tmp = File(app.cacheDir, "bt-alarm.m4a")
                if (!BtOffline.downloadTo(s.content, tmp)) error("download")
                val r = app.contentResolver
                val col = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                val dirPath = Environment.DIRECTORY_ALARMS + "/귤튜브/"
                // 같은 곡을 또 넣으면 예전 것을 지우고 새로
                runCatching {
                    r.delete(col, "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND ${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                        arrayOf(dirPath, "$name.m4a"))
                }
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$name.m4a")
                    put(MediaStore.MediaColumns.TITLE, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "audio/mp4")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, dirPath)
                    put(MediaStore.Audio.Media.IS_ALARM, 1)
                    put(MediaStore.Audio.Media.IS_RINGTONE, 1)
                    put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
                    put(MediaStore.Audio.Media.IS_MUSIC, 0)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = r.insert(col, v) ?: error("insert")
                try {
                    r.openOutputStream(uri)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
                    r.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    runCatching { r.delete(uri, null, null) }
                    throw e
                } finally {
                    tmp.delete()
                }
                true
            }.onFailure { android.util.Log.w("BtAlarmSound", "save", it) }.getOrDefault(false)
            busy = false
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                if (!ok) { Toast.makeText(app, "알람음을 만들지 못했어요. 인터넷을 확인해 주세요", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                AlertDialog.Builder(a)
                    .setTitle("알람음에 넣었어요")
                    .setMessage("시계 앱 → 알람 → 알람음에서 '$name' 을(를) 고르세요.\n(벨소리·알림음 목록에도 있어요)")
                    .setPositiveButton("시계 열기") { _, _ ->
                        runCatching { a.startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            .onFailure { Toast.makeText(app, "시계 앱을 열지 못했어요", Toast.LENGTH_SHORT).show() }
                    }
                    .setNegativeButton("닫기", null)
                    .show()
            }
        }, "bt-alarm").start()
    }
}
