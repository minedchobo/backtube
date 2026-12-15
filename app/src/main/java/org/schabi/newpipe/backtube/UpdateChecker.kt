package org.schabi.newpipe.backtube

import android.app.Activity
import android.app.Dialog
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.schabi.newpipe.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 자동 업데이트: 앱을 켤 때 서버의 version.json 을 보고, 새 버전이면
 * "새 버전이 나왔습니다" 창 → [업데이트] 누르면 앱 안에서 받아 설치 화면을 연다.
 *
 * version.json 예: {"versionCode":2002,"versionName":"1.0.1","apk":"https://…/backtube.apk","notes":"…"}
 */
object UpdateChecker {
    private const val TAG = "UpdateChecker"
    const val VERSION_URL = "https://github.com/minedchobo/backtube/releases/latest/download/version.json"

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    /** 지금 떠 있는 업데이트 창과 그 정보 (설정 갔다 와도 이어서 쓰려고 기억). */
    private data class Pending(val code: Int, val name: String, val apk: String, val notes: String)
    private var pending: Pending? = null
    private var dialog: Dialog? = null
    private var dialogOwner: Activity? = null
    private var start: (() -> Unit)? = null
    private var waitingPermission = false
    /** '나중에'를 눌렀음 → 앱을 다시 열 때까지 안 띄움 */
    private var snoozed = false

    /**
     * 저절로 뜨는 업데이트 창은 사흘에 한 번까지 ('업데이트가 너무 잦다'는 의견 — 예전엔 앱을 열 때마다 떴음).
     * '나중에'를 누르면 사흘 동안 안 띄움. 설정의 '업데이트 확인'은 언제든 바로.
     */
    private const val QUIET_MS = 3L * 24 * 60 * 60 * 1000
    private fun quiet(a: Activity) = System.currentTimeMillis() < prefs(a).getLong("quiet_until", 0L)

    /** 앱에서 나감 (MainActivity.onStop) → 다음에 들어오면 다시 물어봄 */
    fun onAppHidden(a: Activity) {
        if (!a.isChangingConfigurations) snoozed = false
        BtAutoUpdate.foreground = false
        // 앱 안에서 바꾼 곡·재생 상태를 위젯에 바로 (앱을 보는 동안엔 위젯 진행 막대를 안 그림)
        runCatching { BtWidgets.refresh(a, now = true) }
    }
    private fun prefs(a: Activity) = a.getSharedPreferences("gyul_update", android.content.Context.MODE_PRIVATE)

    private fun apkFile(a: Activity, code: Int) =
        File(a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: a.filesDir, "backtube-$code.apk")

    /** 다 받은 파일이라고 적어 둠 (다음에 '업데이트하기'를 누르면 다시 받지 않고 바로 설치 화면) */
    private fun markDownloaded(a: Activity, code: Int, f: File) {
        prefs(a).edit().putInt("dl_code", code).putLong("dl_size", f.length()).apply()
    }

    /**
     * 이 버전을 이미 다 받아 뒀으면 그 파일. 뒤에서 조용히 받아 둔 것([BtAutoUpdate])도 씀
     * (Play 프로텍트 검사 창을 실수로 닫았거나 조용한 설치가 막혔을 때 처음부터 다시 받지 않게).
     */
    private fun downloaded(a: Activity, code: Int): File? {
        val f = apkFile(a, code)
        val sp = prefs(a)
        if (sp.getInt("dl_code", 0) == code && f.isFile && f.length() > 1_000_000 && f.length() == sp.getLong("dl_size", -1) &&
            BtAutoUpdate.isVersion(a, f, code)) return f
        val silent = BtAutoUpdate.ready(a, code) ?: return null
        return runCatching {
            silent.copyTo(f, overwrite = true)
            markDownloaded(a, code, f)
            f
        }.getOrNull()
    }

    /** 마지막으로 설치 화면을 저절로 띄운 때 (설치 창을 닫고 바로 돌아오면 또 띄우지 않게) */
    private var autoOpenedAt = 0L

    private fun openInstaller(a: Activity, file: File) {
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(a, a.packageName + ".provider", file)
            a.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Toast.makeText(a, "설치 화면을 열지 못했어요", Toast.LENGTH_LONG).show() }
    }

    /**
     * 화면으로 돌아올 때마다 (MainActivity.onResume):
     *  - 업데이트가 남아 있는데 창이 없으면 다시 띄우고 (설정 갔다 오면서 화면이 새로 만들어진 경우)
     *  - '이 출처 허용'을 켜고 돌아왔으면 누를 필요 없이 바로 받기 시작
     */
    fun onResume(a: Activity) {
        BtAutoUpdate.foreground = true
        // 새 버전으로 바뀐 뒤 처음 열었으면: '1.9.8(으)로 업데이트됐어요' (알림을 못 봤어도 알 수 있게)
        val seen = prefs(a).getInt("seen_code", 0)
        if (seen != BuildConfig.VERSION_CODE) {
            prefs(a).edit().putInt("seen_code", BuildConfig.VERSION_CODE).apply()
            // (이 기능 전 버전에서 올라온 경우엔 기록이 없음 → 처음 깐 때와 마지막으로 바뀐 때가 다르면 업데이트)
            val updated = seen in 1 until BuildConfig.VERSION_CODE || (seen == 0 && runCatching {
                a.packageManager.getPackageInfo(a.packageName, 0).let { it.lastUpdateTime - it.firstInstallTime > 60_000 }
            }.getOrDefault(false))
            if (updated) {
                Toast.makeText(a, "귤튜브가 ${BuildConfig.VERSION_NAME}(으)로 업데이트됐어요", Toast.LENGTH_LONG).show()
                BtAutoUpdate.announce(a)
            }
        }
        // 앱에 돌아옴 → 오프라인으로 남아 있으면 바로 다시 확인
        if (BtOffline.offline) BtOffline.probe(force = true)
        if (pending == null) {
            val sp = prefs(a)
            val code = sp.getInt("code", 0)
            if (code > BuildConfig.VERSION_CODE && (!quiet(a) || sp.getBoolean("waiting", false))) {
                pending = Pending(code, sp.getString("name", "") ?: "", sp.getString("apk", "") ?: "", sp.getString("notes", "") ?: "")
                waitingPermission = sp.getBoolean("waiting", false)
            }
        }
        val p = pending ?: return
        if ((snoozed || quiet(a)) && !waitingPermission && !downloading) return
        if (dialog?.isShowing != true || dialogOwner !== a) {
            showDialog(a, p.code, p.name, p.apk, p.notes)
        }
        if (waitingPermission && a.packageManager.canRequestPackageInstalls()) {
            waitingPermission = false
            prefs(a).edit().putBoolean("waiting", false).apply()
            start?.invoke()
            return
        }
        // 이미 다 받아 둔 새 버전 → 버튼을 다시 누를 필요 없이 바로 설치 화면
        // (방금 띄웠던 설치·검사 창을 닫고 곧장 돌아온 거면 창만 두고 한 번 눌러서)
        if (!downloading && a.packageManager.canRequestPackageInstalls()) {
            val f = downloaded(a, p.code) ?: return
            val now = System.currentTimeMillis()
            if (now - autoOpenedAt > 30_000) {
                autoOpenedAt = now
                openInstaller(a, f)
            }
        }
    }

    /** 서버의 가장 최신 버전 (못 읽으면 null) */
    private fun latest(): Pending? {
        val text = http.newCall(Request.Builder().url(VERSION_URL + "?t=" + System.currentTimeMillis()).header("Cache-Control", "no-cache").build()).execute().use {
            if (!it.isSuccessful) return null
            it.body.string()
        }
        val json = JSONObject(text)
        val code = json.getInt("versionCode")
        return Pending(code, json.optString("versionName", code.toString()), json.getString("apk"), json.optString("notes", ""))
    }

    /** 서버의 최신 버전 이름 (못 읽으면 null) */
    fun latestStatus(): String? = latest()?.let { status(it) }

    /** '최신 버전이에요' / '새 버전 1.9.9 있음' (버전 번호로 비교 — 이름으로 비교하면 1.9.7 이 '새 버전'으로 보였음) */
    private fun status(l: Pending) = if (l.code <= BuildConfig.VERSION_CODE) "최신 버전이에요" else "새 버전 ${l.name} 있음"


    /** 그 버전의 바뀐 점 (릴리스에 함께 올린 version.json) */
    fun notesOf(versionName: String): String? {
        val url = "https://github.com/minedchobo/backtube/releases/download/v$versionName/version.json"
        return http.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) null else JSONObject(it.body.string()).optString("notes").ifBlank { null }
        }
    }

    /**
     * 설정·정보 화면의 '업데이트 확인': 새 버전이면 업데이트 창, 아니면 '최신 버전이에요'.
     * [done] (화면 스레드): null = 확인 못 함, 아니면 서버 최신 버전 이름
     */
    fun checkNow(a: Activity, done: ((String?) -> Unit)? = null) {
        Toast.makeText(a, "새 버전이 있는지 확인하는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val l = runCatching { latest() }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                done?.invoke(l?.let { status(it) })
                when {
                    l == null -> Toast.makeText(a, "확인하지 못했어요. 인터넷 연결을 확인해 주세요.", Toast.LENGTH_SHORT).show()
                    l.code <= BuildConfig.VERSION_CODE ->
                        Toast.makeText(a, "최신 버전이에요 (${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                    else -> {
                        prefs(a).edit().putInt("code", l.code).putString("name", l.name)
                            .putString("apk", l.apk).putString("notes", l.notes).apply()
                        pending = l
                        snoozed = false
                        showDialog(a, l.code, l.name, l.apk, l.notes)
                    }
                }
            }
        }.start()
    }

    /** 지금 받는 중인 업데이트 (받는 중엔 창을 바꾸지 않음) */
    @Volatile private var downloading = false

    fun checkOnLaunch(activity: Activity) {
        Thread {
            try {
                val l = latest() ?: return@Thread
                val (code, name, apk, notes) = l
                if (code <= BuildConfig.VERSION_CODE) return@Thread
                activity.runOnUiThread {
                    prefs(activity).edit().putInt("code", code).putString("name", name)
                        .putString("apk", apk).putString("notes", notes).apply()
                    // 앱을 켜자마자 예전에 기억해 둔 버전(건너뛴 옛 업데이트)으로 창이 떠 있었으면 최신 버전으로 바꿈
                    // (예전엔 그 옛 버전을 깔고 → 다음에 또 업데이트… 하나씩 올라가야 했음)
                    val stale = dialog?.isShowing == true && pending != null && pending?.code != code && !downloading
                    // 뒤에서 몰래 받아 두거나 설치하지 않음 — 음악 듣는 중에 설치돼 툭 끊겼음.
                    // 사용자가 창에서 '업데이트하기'를 눌렀을 때만 받음
                    if (downloading) return@runOnUiThread
                    if (quiet(activity) && !stale) return@runOnUiThread
                    pending = l
                    if (!snoozed && !activity.isFinishing && (stale || dialog?.isShowing != true || dialogOwner !== activity)) {
                        showDialog(activity, code, name, apk, notes)
                    }
                }
            } catch (e: Exception) {
                // 서버에 못 닿으면 조용히 넘어간다
                Log.i(TAG, "update check skipped: ${e.message}")
            }
        }.start()
    }

    /**
     * "업데이트가 필요해요" 카드 (흰 카드 + 굵은 제목 + 검은 버튼 + 나중에).
     * 받는 동안에는 같은 버튼에 진행률을 보여 준다.
     */
    private fun showDialog(a: Activity, code: Int, name: String, apk: String, notes: String) {
        fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(28).toFloat()
            }
        }
        card.addView(TextView(a).apply {
            text = "새 버전이 나왔어요"
            setTextColor(0xFF111111.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        card.addView(TextView(a).apply {
            text = "$name 버전으로 업데이트할 수 있어요. 지금 안 해도 계속 쓸 수 있어요." +
                (if (notes.isNotBlank()) "\n\n$notes" else "") +
                "\n\n설치하는 동안 재생 중인 음악은 잠깐 멈춰요."
            setTextColor(0xFF555555.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        val button = TextView(a).apply {
            // 이미 받아 둔 버전이면 누르자마자 설치 화면
            text = if (downloaded(a, code) != null) "설치하기" else "업데이트하기"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(60)
            background = GradientDrawable().apply {
                setColor(0xFF1A1A1A.toInt())
                cornerRadius = dp(16).toFloat()
            }
        }
        card.addView(button, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(32) })
        // 나중에: 이번엔 닫고, 앱을 다시 열면 또 물어봄
        val later = TextView(a).apply {
            text = "나중에"
            setTextColor(0xFF777777.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            setPadding(0, dp(14), 0, dp(4))
        }
        card.addView(later, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        runCatching { dialog?.dismiss() }
        val dialog = Dialog(a)
        this.dialog = dialog
        dialogOwner = a
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(card)
        dialog.setCancelable(false)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val w = minOf(a.resources.displayMetrics.widthPixels - dp(40), dp(440))
            setLayout(w, WindowManager.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.6f)
        }
        var busy = false
        val go = {
            if (!busy) {
                busy = startUpdate(a, code, apk) { label, done ->
                    button.text = label
                    if (done) busy = false
                }
                if (busy) button.text = "받는 중…"
            }
        }
        start = go
        button.setOnClickListener { go() }
        later.setOnClickListener {
            if (busy) return@setOnClickListener // 받는 중엔 그대로
            snoozed = true
            prefs(a).edit().putLong("quiet_until", System.currentTimeMillis() + QUIET_MS).apply()
            waitingPermission = false
            prefs(a).edit().putBoolean("waiting", false).apply()
            runCatching { dialog.dismiss() }
        }
        dialog.show()
    }

    /** 반환값: 받기를 시작했으면 true. onState(버튼 글자, 끝났는지). */
    private fun startUpdate(a: Activity, code: Int, apk: String, onState: (String, Boolean) -> Unit): Boolean {
        // 처음 한 번: '이 출처의 앱 설치 허용'을 켜 달라고 안내
        if (!a.packageManager.canRequestPackageInstalls()) {
            // 허용하고 돌아오면 onResume 에서 바로 받기 시작한다
            waitingPermission = true
            prefs(a).edit().putBoolean("waiting", true).apply()
            Toast.makeText(a, "'이 출처 허용'을 켠 뒤 뒤로 가기를 누르면 바로 받아요.", Toast.LENGTH_LONG).show()
            a.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))
            )
            return false
        }

        // 이미 다 받아 뒀으면 다시 받지 않고 바로 설치 화면
        downloaded(a, code)?.let { f ->
            autoOpenedAt = System.currentTimeMillis()
            onState("설치하기", true)
            openInstaller(a, f)
            return false
        }
        val dir = a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: a.filesDir
        // 예전 업데이트 파일만 지운다 (영상 다운로드는 다른 곳에 있어 건드리지 않음)
        dir.listFiles { f -> f.name.startsWith("backtube-") && f.name.endsWith(".apk") }?.forEach { it.delete() }
        downloading = true
        // 여러 갈래로 나눠 동시에 받기 (깃허브는 한 줄로 받으면 느림). 안 되면 원래 방식(DownloadManager)으로
        Thread {
            // 누르는 순간 한 번 더 물어 가장 최신 버전을 받음 (창이 옛 버전으로 떠 있었어도 한 번에 최신으로)
            val newest = runCatching { latest() }.getOrNull()?.takeIf { it.code > code }
            if (newest != null) {
                pending = newest
                prefs(a).edit().putInt("code", newest.code).putString("name", newest.name)
                    .putString("apk", newest.apk).putString("notes", newest.notes).apply()
            }
            val useApk = newest?.apk ?: apk
            val file = File(dir, "backtube-${newest?.code ?: code}.apk")
            val ok = runCatching { fastDownload(useApk, file) { pct -> a.runOnUiThread { onState("받는 중… $pct%", false) } } }
                .onFailure { Log.w(TAG, "fast download failed", it) }.getOrDefault(false)
            a.runOnUiThread {
                downloading = false
                if (ok) {
                    markDownloaded(a, newest?.code ?: code, file)
                    autoOpenedAt = System.currentTimeMillis()
                    onState("설치하기", true)
                    openInstaller(a, file)
                } else {
                    file.delete()
                    slowDownload(a, useApk, file, newest?.code ?: code, onState)
                }
            }
        }.start()
        return true
    }

    // HTTP/1.1 고정: HTTP/2 면 갈래들이 연결 하나에 같이 실려서 나눠 받아도 빨라지지 않음
    private val dl = OkHttpClient.Builder()
        .protocols(listOf(okhttp3.Protocol.HTTP_1_1))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    /**
     * 여러 갈래 동시 받기. 성공하면 true.
     * 파일을 2MB 조각으로 나눠 6갈래가 차례로 가져감 — 한 갈래가 느려도 나머지가 남은 조각을 받아서
     * (예전처럼 4등분이면 가장 느린 한 줄을 끝까지 기다려야 했음) 끝까지 고르게 빠름.
     */
    internal fun fastDownload(url: String, out: File, onPct: (Int) -> Unit): Boolean {
        // 크기와 실제 주소(깃허브 → 저장소 서버로 넘어감) 알아내기
        val (total, real) = dl.newCall(Request.Builder().url(url).header("Range", "bytes=0-0").build()).execute().use { r ->
            if (r.code != 206) return false
            val t = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: return false
            t to r.request.url.toString()
        }
        if (total < 1_000_000) return false
        val chunk = 2L * 1024 * 1024
        val next = java.util.concurrent.atomic.AtomicLong(0)
        val got = java.util.concurrent.atomic.AtomicLong(0)
        java.io.RandomAccessFile(out, "rw").use { it.setLength(total) }
        val failed = java.util.concurrent.atomic.AtomicBoolean(false)
        val lastPct = java.util.concurrent.atomic.AtomicInteger(-1)
        val threads = (0 until 6).map { i ->
            Thread {
                java.io.RandomAccessFile(out, "rw").use { raf ->
                    val buf = ByteArray(64 * 1024)
                    while (!failed.get()) {
                        val from = next.getAndAdd(chunk)
                        if (from >= total) break
                        val to = minOf(total, from + chunk) - 1
                        var pos = from
                        var tries = 0
                        while (pos <= to && !failed.get()) {
                            try {
                                dl.newCall(Request.Builder().url(real).header("Range", "bytes=$pos-$to").build()).execute().use { r ->
                                    if (r.code != 206) throw java.io.IOException("HTTP ${r.code}")
                                    raf.seek(pos)
                                    val ins = r.body.byteStream()
                                    while (pos <= to) {
                                        val n = ins.read(buf, 0, minOf(buf.size.toLong(), to - pos + 1).toInt())
                                        if (n < 0) break
                                        raf.write(buf, 0, n)
                                        pos += n
                                        val pct = (got.addAndGet(n.toLong()) * 100 / total).toInt()
                                        if (lastPct.getAndSet(pct) != pct) onPct(pct)
                                    }
                                }
                            } catch (e: Exception) {
                                if (++tries >= 4) { failed.set(true); Log.w(TAG, "part $i", e) }
                            }
                        }
                    }
                }
            }.apply { start() }
        }
        threads.forEach { it.join() }
        return !failed.get() && got.get() == total && out.length() == total
    }

    /** 예전 방식: DownloadManager 한 줄 받기 */
    private fun slowDownload(a: Activity, apk: String, file: File, code: Int, onState: (String, Boolean) -> Unit) {
        val dm = a.getSystemService(DownloadManager::class.java)
        val id = dm.enqueue(
            DownloadManager.Request(Uri.parse(apk))
                .setTitle("귤튜브 업데이트")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationUri(Uri.fromFile(file))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        )

        Thread {
            while (true) {
                Thread.sleep(400)
                val c = dm.query(DownloadManager.Query().setFilterById(id)) ?: break
                c.use {
                    if (!it.moveToFirst()) {
                        a.runOnUiThread { onState("업데이트하기", true) }
                        return@Thread
                    }
                    val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            a.runOnUiThread {
                                if (file.isFile) markDownloaded(a, code, file)
                                autoOpenedAt = System.currentTimeMillis()
                                onState("설치하기", true)
                                val uri = dm.getUriForDownloadedFile(id)
                                a.startActivity(
                                    Intent(Intent.ACTION_VIEW)
                                        .setDataAndType(uri, "application/vnd.android.package-archive")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                            return@Thread
                        }
                        DownloadManager.STATUS_FAILED -> {
                            a.runOnUiThread {
                                onState("다시 시도", true)
                                Toast.makeText(a, "업데이트를 받지 못했어요. 인터넷 연결을 확인해 주세요.", Toast.LENGTH_LONG).show()
                            }
                            return@Thread
                        }
                        else -> if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            a.runOnUiThread { onState("받는 중… $pct%", false) }
                        }
                    }
                }
            }
        }.start()
    }
}
