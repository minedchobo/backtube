package org.schabi.newpipe.backtube

import android.os.Process
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * 귤튜브: 뒤에서 받는 일(목록·추천·쇼츠 모으기)용 스레드 묶음.
 * 보통 스레드는 화면과 같은 우선순위라, 여러 개가 한꺼번에 돌면 빠른 CPU 를 차지해 화면이 느린 CPU 로 밀려
 * 버벅였음 → 우선순위를 낮춰 화면이 먼저 돌게 함.
 *  - [LOW]: 화면에 바로 보일 것 (홈 추천 등) — 빠른 CPU 는 쓰되 화면에 양보
 *  - [BACKGROUND]: 급하지 않은 것 (쇼츠·믹스 모으기 등) — 느린 CPU 로
 */
object BtThreads {
    const val LOW = Process.THREAD_PRIORITY_BACKGROUND - 5
    const val BACKGROUND = Process.THREAD_PRIORITY_BACKGROUND

    @JvmStatic
    fun pool(n: Int, name: String, priority: Int = LOW): ExecutorService {
        val count = AtomicInteger()
        val factory = ThreadFactory { r ->
            Thread({
                runCatching { Process.setThreadPriority(priority) }
                r.run()
            }, "bt-$name-${count.incrementAndGet()}").apply { isDaemon = true }
        }
        return Executors.newFixedThreadPool(n, factory)
    }
}
