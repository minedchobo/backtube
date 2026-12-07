package org.schabi.newpipe.backtube

import android.content.Context
import android.net.ConnectivityManager
import androidx.preference.PreferenceManager

/**
 * 귤튜브: 누르기 전에 미리 받아 두기(화면에 보이는 영상 정보, 쇼츠 첫 영상)를 해도 되는지.
 * 와이파이면 늘, 모바일 데이터면 설정에서 '데이터에서도 미리 받기'를 켰을 때만 (무제한 요금제용).
 */
object BtPrefetch {
    const val KEY_MOBILE = "bt_prefetch_on_mobile"

    @JvmStatic
    fun allowed(c: Context): Boolean {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        if (!cm.isActiveNetworkMetered) return true
        return PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_MOBILE, false)
    }
}
