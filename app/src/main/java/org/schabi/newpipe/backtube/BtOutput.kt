package org.schabi.newpipe.backtube

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * 귤튜브: 지금 소리가 나가는 곳 (블루투스 이어폰·스피커, 유선 이어폰). 스포티파이처럼 아래 작은 플레이어에 표시.
 * 폰 스피커면 null.
 */
object BtOutput {
    class Device(val name: String, val bluetooth: Boolean)

    @Volatile private var cur: Device? = null
    private var started = false

    fun current(c: Context): Device? {
        if (!started) start(c)
        return cur
    }

    private fun start(c: Context) {
        started = true
        val am = c.applicationContext.getSystemService(AudioManager::class.java) ?: return
        fun scan() {
            val outs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }.getOrDefault(emptyList())
            val bt = outs.firstOrNull { it.type in BT }
            val wired = outs.firstOrNull { it.type in WIRED }
            cur = when {
                bt != null -> Device(bt.productName?.toString()?.trim()?.ifEmpty { null } ?: "블루투스", true)
                wired != null -> Device(if (wired.type == AudioDeviceInfo.TYPE_USB_HEADSET) "USB 이어폰" else "유선 이어폰", false)
                else -> null
            }
        }
        scan()
        runCatching {
            am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = scan()
                override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = scan()
            }, Handler(Looper.getMainLooper()))
        }
    }

    private val BT = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */, 30 /* BLE_BROADCAST */
    )
    private val WIRED = setOf(
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET
    )
}
