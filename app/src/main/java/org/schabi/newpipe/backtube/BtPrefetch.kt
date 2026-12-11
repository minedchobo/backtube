package org.schabi.newpipe.backtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.preference.PreferenceManager

/**
 * 귤튜브: 누르기 전에 미리 받아 두기(화면에 보이는 영상 정보, 쇼츠 첫 영상, 다음 곡·믹스)를 해도 되는지.
 * 와이파이·모바일 데이터 모두 기본으로 미리 받음. 설정 '데이터 아끼기'를 켜면 모바일 데이터에서는 안 받음.
 */
object BtPrefetch {
    const val KEY_DATA_SAVER = "bt_data_saver"

    private fun res(s: String?) = s?.let { Regex("[0-9]+").find(it)?.value?.toIntOrNull() }

    /** '데이터 아끼기'를 켜면 모바일 데이터 화질을 480p 까지로 */
    @JvmStatic
    fun capForSaver(c: Context, limit: String?): String? {
        if (!PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_DATA_SAVER, false)) return limit
        val r = res(limit)
        return if (r == null || r > 480) "480p" else limit
    }

    /** 한 번만: 예전 기본값 '모바일 데이터 화질 제한 없음'(늘 최고 화질 → 데이터를 몇 배 씀)을 720p 로 */
    @JvmStatic
    fun migrate(c: Context) {
        val p = PreferenceManager.getDefaultSharedPreferences(c)
        if (p.getBoolean("bt_mobile_limit_v2", false)) return
        val key = "limit_mobile_data_usage"
        val v = p.getString(key, null)
        val e = p.edit().putBoolean("bt_mobile_limit_v2", true)
        if (v == null || v == "limit_data_usage_none") e.putString(key, "720p")
        e.apply()
    }

    @JvmStatic
    fun allowed(c: Context): Boolean {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        if (!cm.isActiveNetworkMetered) return true
        return !PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_DATA_SAVER, false)
    }
}
