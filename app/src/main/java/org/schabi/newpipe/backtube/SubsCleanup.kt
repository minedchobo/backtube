package org.schabi.newpipe.backtube

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.schabi.newpipe.ytaccount.AccountSubs
import org.schabi.newpipe.ytaccount.YtAccount
import org.schabi.newpipe.ytaccount.YtApi

/**
 * 귤튜브: 여러 계정의 구독이 한데 섞인 구독 목록 정리.
 * (옛 버전은 계정을 바꿔 로그인할 때마다 그 계정 구독을 더하기만 해서 1000개 넘게 쌓였음)
 * 지금 계정이 유튜브에서 구독하지 않은 채널을 찾아 빼기 → 빼도 그 계정으로 다시 로그인하면 돌아옴. 바로 되돌리기도 됨.
 */
object SubsCleanup {
    private val main = Handler(Looper.getMainLooper())

    /** auto = 구독 탭에서 저절로 (계정마다 한 번, 20개 넘게 섞였을 때만). false = 계정 화면에서 직접 */
    fun check(a: Activity, auto: Boolean) {
        val app = a.applicationContext
        if (!YtAccount.isLoggedIn(app)) return
        if (auto && (AccountSubs.askedCleanup(app) || YtAccount.noChannel(app))) return
        if (!auto && YtAccount.noChannel(app)) {
            askNoChannel(a)
            return
        }
        if (!auto) Toast.makeText(a, "유튜브 구독과 비교하는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { AccountSubs.foreign(app, YtApi(YtAccount.tokenBlocking(app) ?: error("login"))) }
            main.post {
                if (a.isFinishing || a.isDestroyed) return@post
                val f = r.getOrNull()
                if (f == null) {
                    if (!auto) Toast.makeText(a, "유튜브 구독 목록을 받지 못했어요. 잠시 뒤 다시 해 주세요.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (auto) AccountSubs.markAsked(app)
                // 유튜브 구독을 하나도 못 받았으면(빈 계정·일시 오류) 저절로는 묻지 않음 — 다 빼자고 하게 됨
                if (f.urls.isEmpty() || (auto && (f.urls.size < 20 || f.accountCount == 0))) {
                    if (!auto) Toast.makeText(a, "이 계정 구독만 있어요. 정리할 게 없어요.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                AlertDialog.Builder(a)
                    .setTitle("다른 계정의 구독이 섞여 있어요")
                    .setMessage(
                        "구독 채널 ${f.total}개 중 ${f.urls.size}개는 지금 계정(${f.accountTitle})에서 구독하지 않은 채널이에요. " +
                            "(이 계정은 유튜브에서 ${f.accountCount}개를 구독하고 있어요) " +
                            "다른 계정으로 로그인했을 때 같이 들어온 것 같아요.\n\n" +
                            "이 계정 구독만 남길까요? 뺀 채널은 그 계정으로 다시 로그인하면 돌아와요."
                    )
                    .setPositiveButton("이 계정 구독만 남기기") { _, _ -> remove(a, f.urls) }
                    .setNegativeButton("그대로 두기", null)
                    .show()
            }
        }.start()
    }

    /** 채널 없는 계정은 유튜브에 구독이 없어 어느 것이 이 계정 것인지 알 수 없음 → 비우기만 */
    private fun askNoChannel(a: Activity) {
        val app = a.applicationContext
        Thread {
            val all = runCatching {
                org.schabi.newpipe.local.subscription.SubscriptionManager(app).subscriptionTable().getAll().blockingFirst()
                    .mapNotNull { it.url }
            }.getOrDefault(emptyList())
            main.post {
                if (a.isFinishing || a.isDestroyed) return@post
                if (all.isEmpty()) {
                    Toast.makeText(a, "구독한 채널이 없어요.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                AlertDialog.Builder(a)
                    .setTitle("구독 목록 정리")
                    .setMessage(
                        "이 계정은 유튜브 채널이 없어서 구독이 이 기기에만 있어요. 그래서 어느 채널이 이 계정 것인지 알 수 없어요.\n\n" +
                            "구독 ${all.size}개를 모두 비우고 새로 시작할까요? (바로 되돌릴 수 있어요)"
                    )
                    .setPositiveButton("모두 비우기") { _, _ -> remove(a, all) }
                    .setNegativeButton("그대로 두기", null)
                    .show()
            }
        }.start()
    }

    private fun remove(a: Activity, urls: List<String>) {
        val app = a.applicationContext
        Toast.makeText(a, "정리하는 중…", Toast.LENGTH_SHORT).show()
        Thread {
            val n = runCatching { AccountSubs.remove(app, urls) }.getOrDefault(-1)
            main.post {
                if (a.isFinishing || a.isDestroyed) {
                    Toast.makeText(app, "구독 ${n}개를 뺐어요", Toast.LENGTH_SHORT).show()
                    return@post
                }
                if (n < 0) {
                    Toast.makeText(a, "정리하지 못했어요", Toast.LENGTH_SHORT).show()
                    return@post
                }
                AlertDialog.Builder(a)
                    .setMessage("구독 ${n}개를 뺐어요.")
                    .setPositiveButton("확인", null)
                    .setNegativeButton("되돌리기") { _, _ ->
                        Thread {
                            val back = runCatching { AccountSubs.undoRemove(app) }.getOrDefault(0)
                            main.post { Toast.makeText(app, "구독 ${back}개를 되돌렸어요", Toast.LENGTH_SHORT).show() }
                        }.start()
                    }
                    .show()
            }
        }.start()
    }
}
