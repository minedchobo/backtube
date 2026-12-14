package org.schabi.newpipe.backtube

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.ytaccount.YtApi
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 귤튜브 '믹스' (한 곡에서 시작하는 끝없는 비슷한 노래 모음).
 *  1) 유튜브 뮤직이 무료로 열리는 곳(일본 등) → 유튜브 뮤직 공식 믹스 그대로
 *     안 열리면 → 유튜브(일반)가 무료로 주는 '믹스' 재생목록(RD…) 그대로
 *  2) 막힌 곳(한국) → 유튜브 믹스를 흉내 내서 만듦:
 *     - 유튜브 뮤직 '관련 항목'의 노래·영상
 *     - 그 곡의 유튜브 '관련 영상' (노래 길이 1분 30초~10분만)
 *     - 같은 가수의 다른 노래
 *     - 한 다리 건너 (위 곡들의 관련 영상) → 너무 한 가수로만 쏠리지 않게
 *     같은 곡의 다른 버전(라이브·가사 영상 등)은 하나만 남기고, 섞어서 최대 50곡.
 */
object BtMix {
    const val KEY_AUTO_MIX = "bt_auto_mix"
    /** 설정 '자동 믹스' (기본 켜짐): 검색한 곡을 누르면 어울리는 곡을 뒤에 자동으로 */
    fun autoOn(c: Context) = androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getBoolean(KEY_AUTO_MIX, true)

    private val pool = BtThreads.pool(6, "mix")

    /**
     * 믹스 재생: 시작 곡부터 바로 음악 화면으로 틀고(기다림·알림 없이),
     * 나머지 곡은 뒤에서 만들어지는 대로 재생목록 뒤에 붙임.
     */
    @JvmStatic
    @JvmOverloads
    fun start(a: Context, seedId: String, title: String, artist: String?, thumb: String?, startMs: Long = 0, openScreen: Boolean = true, background: Boolean = false) {
        val app = a.applicationContext
        val key = "mix:$seedId"
        MusicResume.play(a, key, "${BtLyrics.displayTitle(BtTitles.shown("https://www.youtube.com/watch?v=$seedId", title) ?: title).take(24)} 믹스", thumb,
            listOf(YtApi.Video(seedId, title, artist, thumb)), start = 0, shuffle = false, startMs = startMs, openScreen = openScreen, background = background)
        Thread {
            val list = runCatching { build(app, seedId, title, artist, thumb) }.getOrDefault(emptyList())
            Handler(Looper.getMainLooper()).post {
                // 노래가 아닌 영상(강의·토크 등)은 믹스가 안 만들어짐 → 그 영상만 이어서 (이어 듣기엔 남기지 않음)
                if (list.size < 2) MusicResume.forgetIfOnly(app, key)
                else {
                    // 여기부터가 '자동으로 붙인 곡' — 그 사이 내가 넣은 곡은 이 앞(내 곡들 맨 뒤)으로 들어감
                    (org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.playQueue
                        as? org.schabi.newpipe.player.playqueue.MusicPlayQueue)?.takeIf { it.key == key }?.let { q ->
                        // 플레이어가 스스로 붙인 '다음 추천 곡'(autoQueued)도 자동 곡 쪽으로
                        q.autoFrom = (q.index + 1 until q.size()).firstOrNull { i -> q.getItem(i)?.isAutoQueued == true } ?: q.size()
                    }
                    MusicResume.appendToPlaying(app, key, list.drop(1))
                }
            }
        }.start()
    }

    /**
     * 아티스트 화면에서 곡을 누르면: 누른 곡부터 그 아티스트 노래를 섞어서 (아티스트 믹스).
     *  - 화면에 보이는 인기곡·노래·동영상을 섞어 바로 틀고
     *  - 뒤에서 앨범·싱글 곡을 받아 붙임 — 아티스트 노래 4곡마다 비슷한 다른 가수 곡 1곡
     *  - 다 끝나 가면 보통 믹스처럼 끝없이 이어짐 (extendIfNeeded)
     */
    fun startArtist(a: Context, key: String, artist: String, thumb: String?, from: YtApi.Video,
                    pageSongs: List<YtApi.Video>, albums: List<YtMusic.Item>, openScreen: Boolean) {
        val app = a.applicationContext
        val first = sameSongOnce(from, pageSongs.filter { it.id != from.id }.distinctBy { it.id }).shuffled()
        MusicResume.play(a, key, "$artist 믹스", thumb ?: from.thumbnail, listOf(from) + first,
            start = 0, shuffle = false, openScreen = openScreen)
        Thread {
            val have = listOf(from) + first
            // 앨범·싱글 곡 (동시에, 최대 12장)
            val albumSongs = albums.take(12).map { al -> pool.submit<List<YtApi.Video>> {
                runCatching {
                    val p = YtMusic.page(app, al.browseId!!)
                    p.tracks.ifEmpty { al.playlistId?.let { YtMusic.youtubePlaylist(app, it).second }.orEmpty() }
                        .mapNotNull { t -> t.videoId?.let { YtApi.Video(it, t.title, artist, t.thumb ?: al.thumb) } }
                }.getOrDefault(emptyList())
            } }.flatMap { f -> runCatching { f.get(25, TimeUnit.SECONDS) }.getOrDefault(emptyList()) }
            val haveIds = have.map { it.id }.toHashSet()
            // 같은 곡 다른 버전(화면의 뮤직비디오 = 앨범의 음원)은 하나만 — 일본어 제목/영어 제목이 달라도
            // (花に亡霊 = Ghost In A Flower) 번역해 둔 제목까지 견줌
            val seen = have.flatMap { songKeys(it) }.toMutableList()
            val more = albumSongs.filter { haveIds.add(it.id) }.filter { v ->
                val ks = songKeys(v)
                val dup = ks.any { k -> seen.any { it == k || (it.length >= 3 && k.length >= 3 && (it.contains(k) || k.contains(it))) } }
                if (!dup) seen += ks
                !dup
            }.shuffled()
            // 가끔 섞을 비슷한 곡 (다른 가수만)
            val me = norm(artist)
            val others = runCatching { build(app, from.id, from.title, artist, from.thumbnail) }.getOrDefault(emptyList())
                .drop(1).filter { v -> haveIds.add(v.id) && artistKeys(v).none { k -> k == me || (me.length >= 3 && (k.contains(me) || me.contains(k))) } }
            val out = ArrayList<YtApi.Video>()
            val o = ArrayDeque(others)
            more.forEachIndexed { i, v ->
                out += v
                if (i % 4 == 3) o.removeFirstOrNull()?.let { out += it }
            }
            // 아티스트 곡이 다 떨어지면 비슷한 곡으로 조금 더 (그 뒤는 extendIfNeeded 가 끝없이)
            out += o.take(10)
            Handler(Looper.getMainLooper()).post {
                (org.schabi.newpipe.player.helper.PlayerHolder.getInstance().playerOrNull?.playQueue
                    as? org.schabi.newpipe.player.playqueue.MusicPlayQueue)?.takeIf { it.key == key }?.let { q ->
                    // 뒤는 모두 '자동으로 붙인 곡' — 내가 넣는 곡은 지금 곡 바로 뒤로
                    if (q.autoFrom < 0) q.autoFrom = q.index + 1
                }
                if (out.isNotEmpty()) MusicResume.appendToPlaying(app, key, out)
            }
        }.start()
    }

    private val extending = HashSet<String>()

    /** 자동 믹스가 거의 끝나 가면(남은 곡 4곡 이하) 마지막 곡으로 믹스를 더 만들어 뒤에 붙임 — 끝없이 */
    @JvmStatic
    fun extendIfNeeded(c: Context, q: org.schabi.newpipe.player.playqueue.MusicPlayQueue) {
        if (q.autoFrom < 0 || q.size() - q.index > 5 || !autoOn(c)) return
        val last = q.getItem(q.size() - 1) ?: return
        val seed = YtApi.videoIdFromUrl(last.url) ?: return
        val key = q.key
        synchronized(extending) { if (!extending.add("$key:$seed")) return }
        val app = c.applicationContext
        Thread {
            val list = runCatching { build(app, seed, last.title, last.uploader, null) }.getOrDefault(emptyList())
            Handler(Looper.getMainLooper()).post { if (list.size > 1) MusicResume.appendToPlaying(app, key, list.drop(1)) }
        }.start()
    }

    /** 조금 전에 만든 믹스 (20분) — 믹스 화면을 다시 열거나 ▶ 로 틀 때 기다림 없이 */
    private val made = object : LinkedHashMap<String, Pair<Long, List<YtApi.Video>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<YtApi.Video>>>?) = size > 12
    }

    /** 만드는 중인 믹스 — 미리 만들기와 화면 열기가 겹치면 같은 걸 기다림 */
    private val making = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.Future<List<YtApi.Video>>>()
    private val prePool = BtThreads.pool(1, "mixpre", BtThreads.BACKGROUND)

    /** 음악 탭에 보이는 믹스 카드: 누르기 전에 뒤에서 미리 만들어 둠 (와이파이 또는 데이터 미리 받기 허용일 때) */
    fun prebuild(c: Context, seeds: List<YtApi.Video>) {
        val app = c.applicationContext
        if (!BtPrefetch.allowed(app)) return
        seeds.take(3).forEach { v ->
            if (cached(v.id) == null && !making.containsKey(v.id)) {
                // 나만의 믹스 곡은 오프라인용으로도 받아 둠 (와이파이에서)
                prePool.submit { runCatching { BtOffline.mix(app, build(app, v.id, v.title, v.channel, v.thumbnail)) } }
            }
        }
    }

    private fun cached(seedId: String) = synchronized(made) {
        made[seedId]?.takeIf { System.currentTimeMillis() - it.first < 20 * 60_000L }?.second
    }

    /** 백그라운드에서. 첫 곡 = 시작 곡. 쇼츠는 넣지 않음 (시작 곡은 그대로) */
    fun build(c: Context, seedId: String, title: String, artist: String?, thumb: String?): List<YtApi.Video> {
        cached(seedId)?.let { return it }
        val task = java.util.concurrent.FutureTask { buildNow(c, seedId, title, artist, thumb) }
        val running = making.putIfAbsent(seedId, task)
        if (running != null) return running.get(60, TimeUnit.SECONDS)
        try { task.run(); return task.get() } finally { making.remove(seedId) }
    }

    private fun buildNow(c: Context, seedId: String, title: String, artist: String?, thumb: String?): List<YtApi.Video> {
        // 구독한 아티스트 노래는 더 자주 (앞쪽으로 + 그 가수의 다른 노래를 사이사이)
        val l = buildRaw(c, seedId, title, artist, thumb).let { m -> runCatching { spread(cap(m)) }.getOrDefault(m) }
            .let { m -> runCatching { BtArtists.boost(c, m) }.getOrDefault(m) }
        val s = runCatching { BtShorts.shortIds(c, l.drop(1).map { it.id }) }.getOrDefault(emptySet())
        // 믹스는 노래 한 곡씩만: 'PlayList 🎧 …' 같은 모음 영상 빼기
        val out = l.filterIndexed { i, v -> i == 0 || (v.id !in s && !isCompilation(v)) }
        if (out.size >= 2) synchronized(made) { made[seedId] = System.currentTimeMillis() to out }
        // 믹스 첫 몇 곡은 곡 정보를 미리 받아 둠 (▶ 를 누르면 바로)
        out.take(3).forEach { BtMusicPrefetch.video(c, it.id) }
        return out
    }

    private val artistNoise = Regex("""(?i) *- *topic$|vevo$|official|\s+(and|&|x|with)\s+.*$|,.*$|\(.*\)|공식|채널|channel""")

    /** 가수 비교용 이름 ('YOASOBI and Echoes' = 'YOASOBI', 'Kim Siwon - Topic' = 'kimsiwon') */
    private fun artistKey(v: YtApi.Video): String =
        norm(BtTitles.channelName("https://www.youtube.com/watch?v=" + v.id, v.channel))

    private fun norm(s: String?) = (s ?: "").replace(artistNoise, "").lowercase().filter { it.isLetterOrDigit() }

    /** 원래 채널 이름과 내 언어 이름 둘 다 ('YOASOBI - Topic' = '요아소비' = 'YOASOBI and Echoes') */
    private fun artistKeys(v: YtApi.Video): Set<String> = setOf(norm(v.channel), artistKey(v)) - ""

    /**
     * 같은 가수 노래가 줄줄이 붙지 않게 (유튜브 믹스는 YOASOBI 를 열 곡 넘게 연달아 주기도 함).
     * 순서는 거의 그대로 두고, 바로 앞 곡과 가수가 같으면 가까운 뒤쪽(8곡 안)의 다른 가수 곡을 먼저.
     */
    /** 한 가수가 절반 넘게 차지하는 믹스 (유튜브 믹스가 YOASOBI 뮤직비디오만 줄 때) */
    private fun dominated(l: List<YtApi.Video>): Boolean {
        if (l.size < 10) return false
        val top = l.groupingBy { artistKey(it) }.eachCount().filterKeys { it.isNotEmpty() }.values.maxOrNull() ?: 0
        return top > l.size / 2
    }

    /** 한 가수는 믹스의 40%까지만 (넘는 곡은 뒤쪽부터 뺌) */
    internal fun cap(l: List<YtApi.Video>): List<YtApi.Video> {
        if (l.size < 10) return l
        val max = maxOf(4, l.size * 2 / 5)
        val cnt = HashMap<String, Int>()
        return l.filterIndexed { i, v ->
            val k = artistKey(v)
            val n = (cnt[k] ?: 0) + 1
            cnt[k] = n
            i == 0 || k.isEmpty() || n <= max
        }
    }

    internal fun spread(l: List<YtApi.Video>): List<YtApi.Video> {
        if (l.size < 4) return l
        val rest = ArrayList(l.drop(1))
        val out = ArrayList<YtApi.Video>(l.size)
        out += l[0]
        var last = artistKeys(l[0])
        while (rest.isNotEmpty()) {
            var pick = 0
            if (last.isNotEmpty()) {
                val i = (0 until minOf(12, rest.size)).firstOrNull { artistKeys(rest[it]).none { k -> k in last } }
                if (i != null) pick = i
            }
            val v = rest.removeAt(pick)
            out += v
            last = artistKeys(v)
        }
        return out
    }

    private fun buildRaw(c: Context, seedId: String, title: String, artist: String?, thumb: String?): List<YtApi.Video> {
        val seed = YtApi.Video(seedId, title, artist, thumb)
        // 1) 공식 믹스 · 1-2) 유튜브 믹스를 동시에 받음 (차례로 받느라 기다리던 것)
        val fYtMix = pool.submit<List<YtApi.Video>> { runCatching { youtubeMix(seedId) }.getOrDefault(emptyList()) }
        val official = runCatching { YtMusic.automix(c, seedId) }.getOrDefault(emptyList())
            .mapNotNull { it.videoId?.let { id -> YtApi.Video(id, it.title, it.subtitle.substringBefore(" • ").ifBlank { null }, it.thumb) } }
        if (official.size >= 10 && !dominated(official)) {
            return listOf(seed) + sameSongOnce(seed, official.filter { it.id != seedId }).take(49)
        }
        // 1-2) 유튜브 뮤직이 안 되는 곳(프리미엄 아님): 유튜브가 무료로 주는 '믹스' 재생목록(RD…) 그대로
        val ytMix = runCatching { fYtMix.get(25, TimeUnit.SECONDS) }.getOrDefault(emptyList()).filter { it.id != seedId && !isMeme(it) }
            .distinctBy { it.id }.let { sameSongOnce(seed, it) }
        if (ytMix.size >= 10 && !dominated(ytMix)) {
            return listOf(seed) + ytMix.take(49)
        }
        // 한 가수뿐인 믹스는 아래 흉내 내기에 한 갈래로 섞어서 다른 가수 곡도 나오게
        // 2) 흉내 내기 — 네 갈래를 동시에
        val fRelated = pool.submit<List<YtApi.Video>> { ytmRelated(c, seedId) }
        val fYt = pool.submit<List<YtApi.Video>> { ytRelated(seedId) }
        val cleanArtist = BtLyrics.cleanArtist(artist)
        val fArtist = pool.submit<List<YtApi.Video>> {
            if (cleanArtist == null) emptyList() else runCatching {
                YtMusic.search(c, cleanArtist, YtMusic.FILTER_VIDEOS).firstOrNull()?.items.orEmpty()
                    .filter { it.videoId != null && it.subtitle.contains(cleanArtist, ignoreCase = true) }
                    .map { YtApi.Video(it.videoId!!, it.title, cleanArtist, it.thumb) }
            }.getOrDefault(emptyList()).shuffled()
        }
        val related = runCatching { fRelated.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        val yt = runCatching { fYt.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        val byArtist = runCatching { fArtist.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList())
        // 한 다리 건너: 다른 가수의 곡 2개에서 다시 관련 곡 (유튜브 뮤직 관련 항목 = 노래만)
        val hops = (related + yt).filter { BtLyrics.cleanArtist(it.channel) != cleanArtist }.distinctBy { it.id }.take(2)
        val second = hops.map { h -> pool.submit<List<YtApi.Video>> {
                ytmRelated(c, h.id).ifEmpty { ytRelated(h.id) }
            } }
            .flatMap { f -> runCatching { f.get(20, TimeUnit.SECONDS) }.getOrDefault(emptyList()) }

        // 번갈아 섞기 (관련 2 : 유튜브 2 : 같은 가수 1 : 건너 1 비율쯤)
        val lanes = listOf(ArrayDeque(related), ArrayDeque((yt + official + ytMix).distinctBy { it.id }), ArrayDeque(byArtist), ArrayDeque(second.shuffled()))
        val pattern = intArrayOf(0, 1, 0, 2, 1, 3)
        val out = ArrayList<YtApi.Video>()
        out += seed
        val seenIds = hashSetOf(seedId)
        val seenSongs = hashSetOf(key(seed))
        var guard = 0
        while (out.size < 50 && lanes.any { it.isNotEmpty() } && guard++ < 400) {
            for (lane in pattern) {
                val q = lanes[lane]
                while (q.isNotEmpty()) {
                    val v = q.removeFirst()
                    if (seenIds.add(v.id) && seenSongs.add(key(v))) { out += v; break }
                }
                if (out.size >= 50) break
            }
        }
        // 밈·패러디·짜깁기 거르기: 노래 목록(유튜브 뮤직 '노래')이거나, 공식 채널이거나, 제목에 그 채널(가수) 이름이 있어야 통과.
        // 걸러서 너무 적으면(15곡 미만) 금지어만 거른 것으로 채움
        val clean = out.filterIndexed { i, v -> i == 0 || (!isMeme(v) && isOfficialish(v)) }
        if (clean.size >= 15) return clean
        val extra = out.filter { v -> v !in clean && !isMeme(v) }
        return (clean + extra).take(50)
    }

    /** 유튜브 뮤직이 '노래'로 분류한 곡 (공식 음원) */
    private val trusted: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    private val memeWords = Regex("(?i)원작|패러디|parody|밈|\\bmeme|개사|짜깁기|합성|\\bai\\s?(cover|커버|노래|song)|ai커버|성대모사|리액션|reaction|웃긴|ㅋㅋ|드립|몰아보기|모음집|compilation|shorts|모방|흉내|따라 ?부른|(?<![a-z])ai(?![a-z])")

    private val compilationRx = Regex("""(?i)play\s*list|플레이\s*리스트|\[플리\]|플리\s*(?:모음|추천)|노동요|모음집|노래\s*모음|연속\s*재생|\d+\s*시간\s*(?:연속|반복|듣기)|\d+\s*곡\s*(?:모음|연속|듣기)|mix\s*(?:tape|set)|non-?stop|논스톱|베스트\s*\d+곡""")

    /** 여러 곡을 이어 붙인 모음 영상 (믹스에는 한 곡짜리만) */
    private fun isCompilation(v: YtApi.Video) = compilationRx.containsMatchIn(v.title)

    private fun isMeme(v: YtApi.Video) = memeWords.containsMatchIn(v.title) || memeWords.containsMatchIn(v.channel.orEmpty())

    /** 공식 음원 · 공식 채널 · 가수 본인 채널로 보이는지 */
    private fun isOfficialish(v: YtApi.Video): Boolean {
        if (trusted.contains(v.id)) return true
        val ch = v.channel.orEmpty()
        if (ch.endsWith("- Topic", true) || ch.contains("vevo", true)) return true
        val name = ch.replace(Regex("(?i)\\s+and\\s+\\d+\\s+more|official|- topic|vevo|チャンネル|channel|records?|music|엔터테인먼트|entertainment"), " ")
        val t = v.title.lowercase()
        return name.split(Regex("[\\s/,·•|]+")).map { it.trim().lowercase() }.filter { it.length >= 2 }.any { t.contains(it) }
    }

    private fun ytmRelated(c: Context, id: String): List<YtApi.Video> =
        runCatching { YtMusic.related(c, id) }.getOrDefault(emptyList())
            .flatMap { s -> s.items }.filter { it.videoId != null && (it.kind == YtMusic.Kind.SONG || it.kind == YtMusic.Kind.VIDEO) }
            .onEach { if (it.kind == YtMusic.Kind.SONG) trusted.add(it.videoId!!) }
            .map { YtApi.Video(it.videoId!!, it.title, it.subtitle.substringBefore(" • ").substringBefore(" · ").ifBlank { null }, it.thumb) }

    private val musicWords = Regex("(?i)\\bm/?v\\b|official|music|lyric|audio|cover|feat\\.?|\\bft\\.|remix|\\blive\\b|acoustic|" +
        "\\bost\\b|\\bop\\b|\\bed\\b|song|歌ってみた|歌|曲|「|『|노래|뮤직|가사|커버|라이브|\\bmiku\\b|ボカロ|vocaloid|teto|テト|ミク")
    private val notMusic = Regex("(?i)news|뉴스|速報|breaking|recap|roblox|minecraft|마인크래프트|lego|reaction|리액션|gameplay|" +
        "tutorial|vlog|브이로그|asmr|mukbang|먹방|podcast|interview|인터뷰|trailer|예고편|highlights?|하이라이트|shorts?\\b")

    /** 강의·설명·공부·브이로그처럼 말하는 영상 (음악 채널이 올려도 노래가 아님 — '작곡 실력이 느는 사람들의 공통점' 등) */
    private val talk = Regex("(?i)공통점|하는 ?법|방법|강의|강좌|레슨|꿀팁|비법|노하우|해설|분석|리뷰|후기|총정리|기초|입문|배우기|" +
        "공부|연습법|문법|단어|회화|인칭|단수|복수|튜토리얼|따라하기|브이로그|먹방|작곡법|작곡 실력|실력이|미디 ?강|믹싱|마스터링|" +
        "입시|시험|토익|수능|영어로|일본어로|\\bhow to\\b|tutorial|lesson|lecture|course|explained|grammar|pronouns?|vocabulary|" +
        "\\bunit ?\\d+|\\bvolume ?\\d+|\\btips?\\b|review|reaction|리액션|podcast|팟캐스트|interview|인터뷰|documentary|다큐|" +
        "in english|in japanese|\\blearn (easy )?(english|korean|japanese|spanish|chinese|french)|\\b101\\b|(first|second|third) person|personal pronoun|解説|講座|やり方|コツ|レビュー|実況|雑談|切り抜き|vlog")

    @JvmStatic
    fun isTalk(title: String, uploader: String?) = talk.containsMatchIn(title) || talk.containsMatchIn(uploader.orEmpty())

    /** 유튜브 '관련 영상' 에서 노래로 보이는 것만 (뉴스·게임·만화 요약 같은 건 뺌) */
    fun looksLikeMusic(title: String, uploader: String?): Boolean {
        val u = uploader.orEmpty()
        if (notMusic.containsMatchIn(title) || notMusic.containsMatchIn(u)) return false
        if (isTalk(title, u)) return false
        if (u.endsWith("- Topic", true) || u.contains("vevo", true)) return true
        return musicWords.containsMatchIn(title) || title.contains(" - ") || title.contains(" / ") || title.contains("／") ||
            title.contains(" | ") || title.contains("｜")
    }

    /** 유튜브 믹스 (watch?v=X&list=RDX) — 로그인 없이도 유튜브가 만들어 주는 끝없는 목록. 두 쪽까지 받음 */
    private fun youtubeMix(id: String): List<YtApi.Video> {
        val svc = NewPipe.getService(0)
        val url = "https://www.youtube.com/watch?v=$id&list=RD$id"
        val info = org.schabi.newpipe.extractor.playlist.PlaylistInfo.getInfo(svc, url)
        val items = info.relatedItems.toMutableList()
        var next = info.nextPage
        var pages = 0
        while (items.size < 50 && next != null && pages < 2) {
            val more = runCatching { org.schabi.newpipe.extractor.playlist.PlaylistInfo.getMoreItems(svc, url, next) }.getOrNull() ?: break
            items += more.items
            next = more.nextPage
            pages++
        }
        // 1시간짜리 '플레이리스트' 모음 영상은 빼고 노래 한 곡짜리만 (10분 넘으면 모음)
        return items.filterIsInstance<StreamInfoItem>().filter { it.duration <= 0 || it.duration <= 600 }.mapNotNull { s ->
            val vid = YtApi.videoIdFromUrl(s.url) ?: return@mapNotNull null
            YtApi.Video(vid, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
        }
    }

    /** 원래 제목 + 내 언어로 받아 둔 제목 둘 다의 곡 열쇠 */
    private fun songKeys(v: YtApi.Video): List<String> =
        listOfNotNull(v.title, BtTitles.shown("https://www.youtube.com/watch?v=" + v.id, v.title), BtTitles.songCached(v.id)?.title)
            .map { songKey(it) }.filter { it.isNotEmpty() }.distinct()

    private fun songKey(t: String) = BtLyrics.cleanTitle(t.substringBefore(" | ")).lowercase()
        .replace(Regex("(?i)\\blive\\b|라이브|ver\\.?|version|remix|edit"), "")
        .replace(Regex("[^\\p{L}\\p{N}]"), "").take(24)

    /** 같은 노래 다른 버전(라이브·가사·방송)은 빼기 — 'APT.' 다음에 'APT. (Live)'가 바로 나오던 것 */
    private fun sameSongOnce(seed: YtApi.Video, list: List<YtApi.Video>): List<YtApi.Video> {
        fun k(v: YtApi.Video) = BtLyrics.cleanTitle(v.title.substringBefore(" | ")).lowercase()
            .replace(Regex("(?i)\\blive\\b|라이브|ver\\.?|version|remix|edit"), "")
            .replace(Regex("[^\\p{L}\\p{N}]"), "").take(24)
        val keys = arrayListOf(k(seed))
        return list.filter { v ->
            val key = k(v)
            val dup = keys.any { it == key || (it.length >= 3 && key.length >= 3 && (it.contains(key) || key.contains(it))) }
            if (!dup) keys += key
            !dup
        }
    }

    /** 같은 곡 다른 버전을 하나로 보기 위한 열쇠 */
    private fun key(v: YtApi.Video) = BtLyrics.cleanTitle(v.title).lowercase().replace(Regex("\\s+"), "")

    /** 유튜브 '관련 영상' 중 노래 길이인 것 (재생 주소는 안 풂 — 가벼움) */
    private fun ytRelated(id: String): List<YtApi.Video> = runCatching {
        val ex = NewPipe.getService(0).getStreamExtractor("https://www.youtube.com/watch?v=$id")
        ex.fetchPage()
        ex.relatedItems?.items.orEmpty().filterIsInstance<StreamInfoItem>()
            .filter { it.duration in 90..600 && looksLikeMusic(it.name, it.uploaderName) }
            .mapNotNull { s ->
                val vid = YtApi.videoIdFromUrl(s.url) ?: return@mapNotNull null
                YtApi.Video(vid, s.name, s.uploaderName, s.thumbnails.lastOrNull()?.url)
            }
    }.getOrDefault(emptyList())
}
