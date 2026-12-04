package org.schabi.newpipe.backtube

import android.widget.TextView
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/**
 * 귤튜브: 댓글 번역 (폰 안에서 — Google ML Kit, 무료·오프라인).
 * 한국어가 아닌 댓글 아래에 '번역하기' → 누르면 한국어로, 다시 누르면 원문.
 * 처음 쓰는 언어는 번역 모델(약 30MB)을 한 번 받음.
 */
object BtTranslate {
    private val translators = HashMap<String, Translator>()
    /** 원문 → 번역 */
    private val done = HashMap<String, String>()
    /** 지금 번역문을 보여 주는 원문들 (목록이 다시 그려져도 유지) */
    private val showing = HashSet<String>()
    private val identifier by lazy { LanguageIdentification.getClient() }

    /** 번역 버튼을 보여 줄 만한 글인지: 글자가 있고 한글이 거의 없음 */
    @JvmStatic
    fun needs(text: CharSequence?): Boolean {
        if (text.isNullOrBlank()) return false
        var letters = 0; var hangul = 0
        for (ch in text) {
            if (Character.isLetter(ch)) {
                letters++
                if (ch in '가'..'힣' || ch in 'ㄱ'..'ㆎ') hangul++
            }
        }
        return letters >= 3 && hangul * 5 < letters
    }

    /**
     * 버튼 연결. original = 원문, show(text) = 본문에 글 넣기.
     * 목록에서 줄이 재사용돼도 맞게 다시 그려 줌.
     */
    @JvmStatic
    fun bind(button: TextView, original: String, show: (CharSequence) -> Unit) {
        if (!needs(original)) { button.visibility = android.view.View.GONE; return }
        button.visibility = android.view.View.VISIBLE
        button.tag = original
        val cached = done[original]
        if (cached != null && original in showing) {
            show(cached); button.text = "원문 보기"
        } else {
            button.text = "번역하기"
        }
        button.setOnClickListener {
            if (original in showing) {
                showing.remove(original); show(original); button.text = "번역하기"
                return@setOnClickListener
            }
            done[original]?.let { t -> showing.add(original); show(t); button.text = "원문 보기"; return@setOnClickListener }
            button.text = "번역 중…"
            // 이 앱은 ML Kit 가 저절로 준비되지 않아서 직접 준비 (안 하면 꺼짐)
            runCatching { com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(button.context.applicationContext) }
            try { translate(original, onModel = { if (button.tag == original) button.text = "번역 모델 받는 중… (처음 한 번)" }) { r ->
                if (button.tag != original) return@translate
                r.onSuccess { t ->
                    done[original] = t; showing.add(original)
                    show(t); button.text = "원문 보기"
                }.onFailure {
                    button.text = "번역하지 못했어요 · 다시"
                }
            } } catch (e: Throwable) {
                button.text = "번역하지 못했어요 · 다시"
            }
        }
    }

    private fun translate(text: String, onModel: () -> Unit, cb: (Result<String>) -> Unit) {
        identifier.identifyLanguage(text)
            .addOnSuccessListener { tag ->
                val src = TranslateLanguage.fromLanguageTag(if (tag == "und") "en" else tag) ?: TranslateLanguage.ENGLISH
                if (src == TranslateLanguage.KOREAN) { cb(Result.success(text)); return@addOnSuccessListener }
                val tr = translators.getOrPut(src) {
                    Translation.getClient(TranslatorOptions.Builder()
                        .setSourceLanguage(src).setTargetLanguage(TranslateLanguage.KOREAN).build())
                }
                onModel()
                tr.downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .addOnSuccessListener {
                        tr.translate(text)
                            .addOnSuccessListener { cb(Result.success(it)) }
                            .addOnFailureListener { cb(Result.failure(it)) }
                    }
                    .addOnFailureListener { cb(Result.failure(it)) }
            }
            .addOnFailureListener { cb(Result.failure(it)) }
    }
}
