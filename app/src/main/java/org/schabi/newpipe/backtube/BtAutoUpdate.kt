package org.schabi.newpipe.backtube

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.schabi.newpipe.BuildConfig
import org.schabi.newpipe.R
import java.io.File

/**
 * 귤튜브 조용한 자동 업데이트 (유튜브 앱처럼 손대지 않아도 새 버전으로).
 *  - 앱을 켤 때 새 버전이 있으면 와이파이에서 뒤에서 받아 둠 (창 안 띄움)
 *  - 앱을 나갔고 아무것도 재생 중이 아닐 때 묻지 않고 설치 (안드로이드 12 이상)
 *  - 설치되면 "새 버전으로 바뀌었어요" 알림
 * 휴대폰이 '묻지 않고 설치'를 안 받아 주면(처음 한 번 등) 예전처럼 업데이트 창/알림으로.
 */
object BtAutoUpdate {
    private const val TAG = "BtAutoUpdate"
    private const val ACTION_DONE = "com.mabu.backtube.UPDATE_DONE"
    private const val NOTIF = 0x6275

    private fun prefs(c: Context) = c.getSharedPreferences("gyul_update", Context.MODE_PRIVATE)
    private fun dir(c: Context) = File(c.filesDir, "update").apply { mkdirs() }

    /** 이 폰에서 조용히 받아 설치하는 길을 쓸 수 있나 */
    fun canSilent(c: Context): Boolean = Build.VERSION.SDK_INT >= 31 &&
        c.packageManager.canRequestPackageInstalls() &&
        !prefs(c).getBoolean("silent_refused_${BuildConfig.VERSION_CODE}", false)

    private fun unmetered(c: Context) = runCatching {
        c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false
    }.getOrDefault(false)

    fun ready(c: Context, code: Int): File? = File(dir(c), "backtube-$code.apk").takeIf { it.isFile && it.length() > 1_000_000 && isVersion(c, it, code) }

    /** 받은 APK 파일 속 버전 번호 (못 읽으면 -1) */
    fun apkCode(c: Context, f: File): Long = runCatching {
        c.packageManager.getPackageArchiveInfo(f.path, 0)?.let { androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(it) }
    }.getOrNull() ?: -1L

    /**
     * 받아 둔 파일이 정말 그 버전인지. 이름만 보고 쓰면, 잘못 올라간 파일(2.1.4 이름에 2.1.3 내용)을 받아 둔 폰이
     * 고친 파일이 올라와도 옛 파일만 계속 설치해 '업데이트 → 또 업데이트' 를 끝없이 반복했음. 다르면 지움.
     */
    fun isVersion(c: Context, f: File, code: Int): Boolean {
        if (apkCode(c, f) == code.toLong()) return true
        runCatching { f.delete() }
        return false
    }

    /** 새 버전 발견 → 뒤에서 받아 둠. 받기 시작했으면(또는 이미 있으면) true → 업데이트 창은 안 띄움 */
    fun prepare(c: Context, code: Int, apk: String, download: (String, File) -> Boolean): Boolean {
        val app = c.applicationContext
        if (!canSilent(app)) return false
        if (ready(app, code) != null) { installIfIdle(app); return true }
        if (!unmetered(app)) return false
        if (!downloading.compareAndSet(false, true)) return true // 이미 받는 중 (두 번 겹치면 파일을 서로 지움)
        Thread {
            dir(app).listFiles()?.forEach { it.delete() }
            val tmp = File(dir(app), "backtube-$code.apk.part")
            val ok = runCatching { download(apk, tmp) }.getOrDefault(false) && tmp.renameTo(File(dir(app), "backtube-$code.apk"))
            if (!ok) tmp.delete()
            Log.i(TAG, "downloaded $code: $ok")
            downloading.set(false)
            if (ok) android.os.Handler(android.os.Looper.getMainLooper()).post { installIfIdle(app) }
        }.start()
        return true
    }

    private val downloading = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile var foreground = false

    /** 앱을 나갔고 재생 중이 아니면 바로 설치 (앱이 다시 켜지는 동안 음악이 끊기지 않게) */
    fun installIfIdle(c: Context) {
        val app = c.applicationContext
        if (foreground) return
        val p = org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull ?: BtWidgets.live?.get()
        if (p != null && !p.isStopped && p.isPlaying) return
        val code = prefs(app).getInt("code", 0)
        if (code <= BuildConfig.VERSION_CODE) return
        val f = ready(app, code) ?: return
        if (!canSilent(app)) return
        runCatching { install(app, f) }.onFailure { Log.w(TAG, "install failed", it) }
    }

    private fun install(c: Context, f: File) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(c.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            s.openWrite("base.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val i = Intent(c, BtUpdateReceiver::class.java).setAction(ACTION_DONE)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(c, id, i, flags).intentSender)
        }
        Log.i(TAG, "session $id committed")
    }

    internal fun onResult(c: Context, i: Intent) {
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i(TAG, "status $status ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // 조용한 설치가 막힘(Play 프로텍트 검사 등) → 다음에 앱을 열면 받아 둔 파일로 바로 설치 화면 (UpdateChecker)
            prefs(c).edit().putBoolean("silent_refused_${BuildConfig.VERSION_CODE}", true).apply()
            return
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // 이 폰은 처음엔 물어봄 → 알림으로 한 번 눌러 설치 (다음부터는 조용히)
            prefs(c).edit().putBoolean("silent_refused_${BuildConfig.VERSION_CODE}", true).apply()
            @Suppress("DEPRECATION")
            val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            notify(c, "귤튜브 새 버전이 준비됐어요", "눌러서 설치해 주세요 (한 번만 누르면 다음부터는 알아서 바뀌어요)",
                PendingIntent.getActivity(c, 7, confirm, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
    }

    /** 새 버전으로 바뀐 뒤 처음 (MY_PACKAGE_REPLACED) */
    internal fun onReplaced(c: Context) {
        dir(c).listFiles()?.forEach { it.delete() }
        announce(c)
    }

    /**
     * '귤튜브가 1.9.8(으)로 업데이트됐어요' 알림 — 어떻게 깔았든(자동·업데이트 창·직접) 새 버전마다 한 번.
     * 바뀐 점은 받아 둔 것, 없으면 그 버전의 version.json 을 받아서.
     */
    @JvmStatic
    fun announce(c: Context) {
        val app = c.applicationContext
        val sp = app.getSharedPreferences("gyul_updated", Context.MODE_PRIVATE)
        if (sp.getInt("announced", 0) >= BuildConfig.VERSION_CODE) return
        sp.edit().putInt("announced", BuildConfig.VERSION_CODE).apply()
        Thread {
            val notes = localNotes(app) ?: runCatching { UpdateChecker.notesOf(BuildConfig.VERSION_NAME) }.getOrNull()
            val open = app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                PendingIntent.getActivity(app, 8, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }
            notify(app, "귤튜브가 ${BuildConfig.VERSION_NAME}(으)로 업데이트됐어요", notes?.ifBlank { null } ?: "눌러서 새 버전을 써 보세요", open)
        }.start()
    }

    private fun localNotes(c: Context): String? {
        for (name in listOf("gyul_update")) {
            val p = c.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (p.getInt("code", 0) == BuildConfig.VERSION_CODE) p.getString("notes", null)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun notify(c: Context, title: String, text: String, tap: PendingIntent?) {
        val n = NotificationCompat.Builder(c, c.getString(R.string.app_update_notification_channel_id))
            .setSmallIcon(R.drawable.ic_gyul_notification)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(tap)
            .build()
        @Suppress("MissingPermission")
        runCatching { NotificationManagerCompat.from(c).notify(NOTIF, n) }
    }
}

class BtUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Intent.ACTION_MY_PACKAGE_REPLACED -> BtAutoUpdate.onReplaced(c)
            else -> BtAutoUpdate.onResult(c, i)
        }
    }
}
