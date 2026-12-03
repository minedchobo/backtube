package org.schabi.newpipe.backtube

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.widget.ProgressBar
import android.widget.Toast
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.schabi.newpipe.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 백튜브 자동 업데이트: 앱을 켤 때 서버의 version.json 을 보고, 새 버전이면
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

    fun checkOnLaunch(activity: Activity) {
        Thread {
            try {
                val text = http.newCall(Request.Builder().url(VERSION_URL).build()).execute().use {
                    if (!it.isSuccessful) return@Thread
                    it.body.string()
                }
                val json = JSONObject(text)
                val code = json.getInt("versionCode")
                if (code <= BuildConfig.VERSION_CODE) return@Thread
                val name = json.optString("versionName", code.toString())
                val apk = json.getString("apk")
                val notes = json.optString("notes", "")
                activity.runOnUiThread {
                    if (!activity.isFinishing) showDialog(activity, code, name, apk, notes)
                }
            } catch (e: Exception) {
                // 서버에 못 닿으면 조용히 넘어간다
                Log.i(TAG, "update check skipped: ${e.message}")
            }
        }.start()
    }

    private fun showDialog(a: Activity, code: Int, name: String, apk: String, notes: String) {
        val msg = buildString {
            append("백튜브 새 버전($name)이 나왔습니다.\n지금 업데이트할까요?")
            if (notes.isNotBlank()) append("\n\n").append(notes)
        }
        AlertDialog.Builder(a)
            .setTitle("새 버전이 나왔습니다")
            .setMessage(msg)
            .setPositiveButton("업데이트") { _, _ -> startUpdate(a, code, apk) }
            .setNegativeButton("나중에", null)
            .show()
    }

    private fun startUpdate(a: Activity, code: Int, apk: String) {
        // 처음 한 번: '이 출처의 앱 설치 허용'을 켜 달라고 안내
        if (!a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "'이 출처 허용'을 켠 뒤 뒤로 가서 다시 '업데이트'를 눌러 주세요.", Toast.LENGTH_LONG).show()
            a.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))
            )
            return
        }

        val dir = a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: a.filesDir
        val file = File(dir, "backtube-$code.apk")
        file.delete()
        val dm = a.getSystemService(DownloadManager::class.java)
        val id = dm.enqueue(
            DownloadManager.Request(Uri.parse(apk))
                .setTitle("백튜브 업데이트")
                .setMimeType("application/vnd.android.package-archive")
                .setDestinationUri(Uri.fromFile(file))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
        )

        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val p = (24 * a.resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle("새 버전 받는 중…")
            .setView(bar)
            .setCancelable(false)
            .setNegativeButton("취소") { _, _ -> dm.remove(id) }
            .show()

        Thread {
            while (true) {
                Thread.sleep(500)
                val c = dm.query(DownloadManager.Query().setFilterById(id)) ?: break
                c.use {
                    if (!it.moveToFirst()) return@Thread
                    val status = it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                    val done = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                    val total = it.getLong(it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                    when (status) {
                        DownloadManager.STATUS_SUCCESSFUL -> {
                            a.runOnUiThread {
                                dialog.dismiss()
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
                                dialog.dismiss()
                                Toast.makeText(a, "업데이트를 받지 못했어요. 인터넷 연결을 확인해 주세요.", Toast.LENGTH_LONG).show()
                            }
                            return@Thread
                        }
                        else -> if (total > 0) a.runOnUiThread { bar.progress = (done * 100 / total).toInt() }
                    }
                }
            }
        }.start()
    }
}
