package org.schabi.newpipe.backtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.preference.PreferenceManager

/**
 * 귤튜브: 음질 고르기 (스포티파이 '오디오 스트리밍 품질'처럼 와이파이 · 모바일 데이터 따로).
 * 기본 = 와이파이·모바일 데이터 모두 가장 좋은 소리 (2.1.13 부터. 예전엔 데이터에서 영상 화질 제한(720p) 때문에
 * 소리까지 가장 낮은 것으로 골라졌음). '데이터 아끼기'를 켜면 모바일 데이터에서만 낮은 소리.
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
        val v = PreferenceManager.getDefaultSharedPreferences(c).getString(if (metered) KEY_MOBILE else KEY_WIFI, "very_high")
        return when (v) {
            "low" -> 56
            "normal" -> 100
            "high" -> 135
            else -> -1 // auto · very_high
        }
    }

    /** 소리를 '데이터 적게 쓰는 쪽'으로 고를지: 모바일 데이터 + '데이터 아끼기' 켬 + 음질을 직접 '매우 높음'으로 두지 않았을 때만 */
    @JvmStatic
    fun limitAudio(c: Context): Boolean {
        val metered = runCatching {
            c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false
        }.getOrDefault(false)
        if (!metered) return false
        val p = PreferenceManager.getDefaultSharedPreferences(c)
        if (!p.getBoolean(BtPrefetch.KEY_DATA_SAVER, false)) return false
        return p.getString(KEY_MOBILE, "very_high") != "very_high"
    }

    /** 한 번만: 기본값 '자동'으로 남아 있던 음질을 '매우 높음'으로 (사용자가 낮게 고른 건 그대로) */
    @JvmStatic
    fun migrate(c: Context) {
        val p = PreferenceManager.getDefaultSharedPreferences(c)
        if (p.getBoolean("bt_audio_q_v2", false)) return
        val e = p.edit().putBoolean("bt_audio_q_v2", true)
        for (k in listOf(KEY_WIFI, KEY_MOBILE)) {
            val v = p.getString(k, null)
            if (v == null || v == "auto") e.putString(k, "very_high")
        }
        e.apply()
    }
}
