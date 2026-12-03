package org.schabi.newpipe.player.playqueue;

import androidx.annotation.NonNull;

import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.List;
import java.util.stream.Collectors;

/**
 * 백튜브: 음악 재생목록용 큐. 곡을 오가도 늘 처음(0:00)부터 재생하고(Player.saveStreamProgressState),
 * 몇 번째 곡인지는 '이어 듣기'를 위해 기억한다(MusicResume).
 */
public final class MusicPlayQueue extends PlayQueue {
    private final String key;

    public MusicPlayQueue(@NonNull final List<StreamInfoItem> items, final int index,
                          @NonNull final String key) {
        super(index, items.stream().map(PlayQueueItem::new).collect(Collectors.toList()));
        this.key = key;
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
