package org.schabi.newpipe.backtube

import android.content.Context

/** 이미 본 쇼츠 (최근 2000개). 다시 쇼츠 탭에 와도 새 쇼츠부터 보이게. */
object SeenShorts {
    private const val PREFS = "shorts_seen"
    private const val KEY = "ids"
    private const val MAX = 2000
    private var cache: LinkedHashSet<String>? = null

    private val ID = Regex("(?:v=|/shorts/|youtu\\.be/)([\\w-]{11})")
    fun id(url: String?): String = url?.let { ID.find(it)?.groupValues?.get(1) } ?: (url ?: "")

    @Synchronized
    private fun all(c: Context): LinkedHashSet<String> {
        cache?.let { return it }
        val raw = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
        val set = LinkedHashSet(raw.split('\n').filter { it.isNotBlank() })
        cache = set
        return set
    }

    @Synchronized
    fun load(c: Context): Set<String> = HashSet(all(c))

    @Synchronized
    fun mark(c: Context, url: String?) {
        val i = id(url)
        if (i.isEmpty()) return
        val set = all(c)
        set.remove(i)
        set.add(i)
        while (set.size > MAX) set.remove(set.first())
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, set.joinToString("\n")).apply()
    }
}
