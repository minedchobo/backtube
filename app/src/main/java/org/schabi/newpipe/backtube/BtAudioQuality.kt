package org.schabi.newpipe.backtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.preference.PreferenceManager

/**
 * 귤튜브: 음질 고르기 (스포티파이 '오디오 스트리밍 품질'처럼 와이파이 · 모바일 데이터 따로).
 * 자동 = 와이파이는 가장 좋은 소리, 데이터는 '데이터 아끼기' 설정대로.
 * 낮음 ≈ 50k · 보통 ≈ 70~96k · 높음 ≈ 128k · 매우 높음 = 가장 좋은 소리(opus 160k 등)
 */
object BtAudioQuality {
    const val KEY_WIFI = "bt_audio_q_wifi"
    const val KEY_MOBILE = "bt_audio_q_mobile"

    /** 고를 최대 비트레이트(kbps). -1 = 정하지 않음(가장 좋은 것 / 원래 방식) */
    @JvmStatic
    fun targetKbps(c: Context): Int {
        val metered = runCatching {
            c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false
        }.getOrDefault(false)
        val v = PreferenceManager.getDefaultSharedPreferences(c).getString(if (metered) KEY_MOBILE else KEY_WIFI, "auto")
        return when (v) {
            "low" -> 56
            "normal" -> 100
            "high" -> 135
            else -> -1 // auto · very_high
        }
    }
}
