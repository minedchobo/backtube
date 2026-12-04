package org.schabi.newpipe.backtube

/** 유튜브가 주는 '볼 수 없는 이유'(영어)를 알아듣기 쉬운 한국어로. */
object BtErrors {
    private val IN_TIME = Regex("in (\\d+) (minute|hour|day|week|month)s?", RegexOption.IGNORE_CASE)

    private fun whenKo(msg: String): String? {
        if (msg.contains("few moments", true) || msg.contains("shortly", true)) return "곧"
        val m = IN_TIME.find(msg) ?: return null
        val unit = when (m.groupValues[2].lowercase()) {
            "minute" -> "분"; "hour" -> "시간"; "day" -> "일"; "week" -> "주"; else -> "개월"
        }
        return "${m.groupValues[1]}$unit 후"
    }

    @JvmStatic
    fun friendly(raw: String?): String {
        val m = raw?.trim().orEmpty()
        return when {
            m.contains("live event will begin", true) || m.contains("will begin in", true) ||
                m.contains("live stream", true) && m.contains("begin", true) -> {
                val w = whenKo(m)
                "아직 시작하지 않은 실시간 방송이에요." + (w?.let { " ($it 시작)" } ?: "") + "\n시작 시간이 되면 볼 수 있어요."
            }
            m.contains("premiere", true) -> {
                val w = whenKo(m)
                "최초 공개 전인 영상이에요." + (w?.let { " ($it 공개)" } ?: "") + "\n공개되면 볼 수 있어요."
            }
            m.contains("members-only", true) || m.contains("join this channel", true) || m.contains("members only", true) ->
                "채널 멤버십 회원만 볼 수 있는 영상이에요."
            m.contains("removed by the uploader", true) || m.contains("deleted", true) ->
                "올린 사람이 삭제한 영상이에요."
            m.contains("copyright", true) ->
                "저작권 문제로 막힌 영상이에요."
            m.contains("violat", true) || m.contains("community guidelines", true) || m.contains("terms of service", true) ->
                "유튜브 정책 위반으로 삭제된 영상이에요."
            m.contains("terminated", true) ->
                "운영이 중지된 채널의 영상이에요."
            m.contains("private", true) ->
                "비공개 영상이에요. 올린 사람만 볼 수 있어요."
            m.contains("confirm your age", true) || m.contains("age-restricted", true) || m.contains("inappropriate", true) ->
                "연령 제한 영상이라 이 앱에서는 볼 수 없어요."
            m.contains("country", true) || m.contains("region", true) || m.contains("location", true) ->
                "이 나라(지역)에서는 볼 수 없는 영상이에요."
            m.contains("not a bot", true) || m.contains("sign in to confirm", true) ->
                "유튜브가 잠시 접속을 막았어요. 잠시 뒤 다시 시도하거나 와이파이/데이터를 바꿔 보세요."
            m.contains("purchase", true) || m.contains("rent", true) || m.contains("paid", true) ->
                "돈을 내야 볼 수 있는 영상이에요."
            m.contains("unavailable", true) || m.isEmpty() ->
                "유튜브에서 볼 수 없게 된 영상이에요. (삭제·비공개 등)"
            else -> "볼 수 없는 영상이에요.\n($m)"
        }
    }
}
