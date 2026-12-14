package org.schabi.newpipe.player.helper;

import com.google.android.exoplayer2.DefaultLoadControl;

public class LoadController extends DefaultLoadControl {

    public static final String TAG = "LoadController";
    private boolean preloadingEnabled = true;
    /** 귤튜브: 지금 소리만 재생 중인지 (노래 모드·백그라운드) */
    @androidx.annotation.Nullable
    private java.util.function.BooleanSupplier audioOnly;
    /** 소리만일 때 미리 받아 두는 최대치: 7분 · 12MB (지금 곡 전체 + 다음 곡 앞부분, 노래 한 곡은 보통 3~5MB) */
    private static final long AUDIO_AHEAD_US = 7L * 60 * 1_000_000;
    private static final int AUDIO_AHEAD_BYTES = 12 * 1024 * 1024;
    /** 미리 받기를 꺼도 이만큼은 계속 받음 — 안 그러면 다 쓰고 '불러오는 중'에서 멈췄다 오류로 다시 시작됐음 */
    private static final long MIN_AHEAD_US = 5_000_000;

    public void setAudioOnlySupplier(
            @androidx.annotation.Nullable final java.util.function.BooleanSupplier s) {
        audioOnly = s;
    }

    /**
     * 귤튜브: 처음 재생까지 2.5초치를 모으고 시작하던 것(기본값) → 0.8초치만 모이면 바로 시작,
     * 끊겼다 다시 시작할 땐 3초치 (느린 인터넷에서 0.5초마다 멈칫하지 않게) (영상이 '로딩'으로 멈춰 있는 느낌을 줄임). 뒤로 쌓는 양은 그대로.
     */
    public LoadController() {
        super(new com.google.android.exoplayer2.upstream.DefaultAllocator(true,
                        com.google.android.exoplayer2.C.DEFAULT_BUFFER_SEGMENT_SIZE),
                DEFAULT_MIN_BUFFER_MS, DEFAULT_MAX_BUFFER_MS,
                800, 3000,
                DEFAULT_TARGET_BUFFER_BYTES, DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
                DEFAULT_BACK_BUFFER_DURATION_MS, DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME);
    }

    @Override
    public void onPrepared() {
        preloadingEnabled = true;
        super.onPrepared();
    }

    @Override
    public void onStopped() {
        preloadingEnabled = true;
        super.onStopped();
    }

    @Override
    public void onReleased() {
        preloadingEnabled = true;
        super.onReleased();
    }

    @Override
    public boolean shouldContinueLoading(final long playbackPositionUs,
                                         final long bufferedDurationUs,
                                         final float playbackSpeed) {
        if (!preloadingEnabled) {
            return bufferedDurationUs < MIN_AHEAD_US;
        }
        // 귤튜브: 노래(소리만)는 곡 전체를 처음에 다 받아 둠 (기본은 50초 앞까지만 받고 나머지는 재생하면서
        // 조금씩 → 그 사이 VPN·와이파이가 바뀌면 재생 주소가 막혀(403) '불러오는 중'으로 끊겼다 다시 나왔음)
        if (audioOnly != null && audioOnly.getAsBoolean()
                && bufferedDurationUs < AUDIO_AHEAD_US
                && getAllocator().getTotalBytesAllocated() < AUDIO_AHEAD_BYTES) {
            return true;
        }
        return super.shouldContinueLoading(
                playbackPositionUs, bufferedDurationUs, playbackSpeed);
    }

    public void disablePreloadingOfCurrentTrack() {
        preloadingEnabled = false;
    }
}
