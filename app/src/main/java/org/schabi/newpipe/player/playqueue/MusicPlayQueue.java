package org.schabi.newpipe.player.playqueue;

import androidx.annotation.NonNull;

import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 귤튜브: 음악 재생목록용 큐. 곡을 오가도 늘 처음(0:00)부터 재생하고(Player.saveStreamProgressState),
 * 몇 번째 곡인지는 '이어 듣기'를 위해 기억한다(MusicResume).
 */
public final class MusicPlayQueue extends PlayQueue {
    private final String key;

    public MusicPlayQueue(@NonNull final List<StreamInfoItem> items, final int index,
                          @NonNull final String key) {
        super(index, items.stream().map(PlayQueueItem::new).collect(Collectors.toList()));
        this.key = key;
    }

    /** 자동 믹스로 붙인 곡이 시작되는 자리 (-1 = 없음). 내가 '맨 끝에 추가'한 곡은 이 앞에 들어감 */
    private int autoFrom = -1;

    public int getAutoFrom() {
        return autoFrom;
    }

    public void setAutoFrom(final int i) {
        autoFrom = i;
    }

    /**
     * 내가 추가한 곡: 자동 믹스 곡들 바로 앞(= 내 곡들 맨 뒤)에 넣음.
     * 자동 믹스가 없거나 이미 다 지나갔으면 그냥 맨 끝.
     */
    public synchronized void appendUser(@NonNull final List<PlayQueueItem> items) {
        final int at = autoFrom;
        final int before = size();
        append(items);
        if (at < 0 || at >= before || isShuffled() || at <= getIndex()) {
            return;
        }
        for (int k = 0; k < items.size(); k++) {
            move(before + k, at + k);
        }
        autoFrom = at + items.size();
    }

    @Override
    public void enqueueNext(@NonNull final PlayQueueItem item, final boolean skipIfSame) {
        final int before = size();
        final int at = getIndex() + 1;
        super.enqueueNext(item, skipIfSame);
        if (size() > before && autoFrom >= 0 && at <= autoFrom) {
            autoFrom++;
        }
    }

    @Override
    public synchronized void remove(final int index) {
        if (index >= 0 && index < autoFrom) {
            autoFrom--;
        }
        super.remove(index);
    }

    /** 어떤 재생목록인지 (이어 듣기 저장과 맞춰 보는 값). */
    @NonNull
    public String getKey() {
        return key;
    }

    @Override
    public boolean isComplete() {
        return true;
    }

    @Override
    public void fetch() {
        // 모든 곡을 처음에 다 받아 둠
    }
}
