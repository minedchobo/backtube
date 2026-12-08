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

    @JvmStatic
    fun allowed(c: Context): Boolean {
        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        if (!cm.isActiveNetworkMetered) return true
        return !PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_DATA_SAVER, false)
    }
}
