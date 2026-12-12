package org.schabi.newpipe.info_list.holder;

import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.core.content.ContextCompat;

import org.schabi.newpipe.R;
import org.schabi.newpipe.database.stream.model.StreamStateEntity;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.info_list.InfoItemBuilder;
import org.schabi.newpipe.ktx.ViewUtils;
import org.schabi.newpipe.local.history.HistoryRecordManager;
import org.schabi.newpipe.util.DependentPreferenceHelper;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.StreamTypeUtil;
import org.schabi.newpipe.util.image.CoilHelper;
import org.schabi.newpipe.views.AnimatedProgressBar;

import java.util.concurrent.TimeUnit;

public class StreamMiniInfoItemHolder extends InfoItemHolder {
    public final ImageView itemThumbnailView;
    public final TextView itemVideoTitleView;
    public final TextView itemUploaderView;
    public final TextView itemDurationView;
    private final AnimatedProgressBar itemProgressView;
    /** 귤튜브: 지금 이 칸에 그려진 영상 (뒤에서 읽어 온 값이 다른 칸 것이면 버림) */
    private String boundItemUrl;
    private io.reactivex.rxjava3.disposables.Disposable stateLoad;
    private Runnable pendingPrefetch;

    /** 귤튜브: 화면에 보이는 영상 미리 받기용 */
    public String getBoundItemUrl() {
        return boundItemUrl;
    }

    private int boundServiceId = -1;

    public int getBoundServiceId() {
        return boundServiceId;
    }

    StreamMiniInfoItemHolder(final InfoItemBuilder infoItemBuilder, final int layoutId,
                             final ViewGroup parent) {
        super(infoItemBuilder, layoutId, parent);

        itemThumbnailView = itemView.findViewById(R.id.itemThumbnailView);
        itemVideoTitleView = itemView.findViewById(R.id.itemVideoTitleView);
        itemUploaderView = itemView.findViewById(R.id.itemUploaderView);
        itemDurationView = itemView.findViewById(R.id.itemDurationView);
        itemProgressView = itemView.findViewById(R.id.itemProgressView);
    }

    public StreamMiniInfoItemHolder(final InfoItemBuilder infoItemBuilder, final ViewGroup parent) {
        this(infoItemBuilder, R.layout.list_stream_mini_item, parent);
    }

    @Override
    public void updateFromItem(final InfoItem infoItem,
                               final HistoryRecordManager historyRecordManager) {
        if (!(infoItem instanceof StreamInfoItem)) {
            return;
        }
        final StreamInfoItem item = (StreamInfoItem) infoItem;

        // 귤튜브: 음원 제목이 영어로 와도 내 언어 이름으로 ('Love Expiry Date' → '이별기한')
        org.schabi.newpipe.backtube.BtTitles.bind(itemVideoTitleView, item.getUrl(), item.getName());
        itemUploaderView.setText(item.getUploaderName());

        if (item.getDuration() > 0) {
            itemDurationView.setText(Localization.getDurationString(item.getDuration()));
            itemDurationView.setBackgroundColor(ContextCompat.getColor(itemBuilder.getContext(),
                    R.color.duration_background_color));
            itemDurationView.setVisibility(View.VISIBLE);

            // 귤튜브: 본 위치(빨간 막대)를 DB 에서 읽는 걸 화면 그리는 중에 기다리면(blockingGet)
            // 목록을 넘길 때마다 끊겼음 → 뒤에서 읽고 오면 표시
            itemProgressView.setVisibility(View.GONE);
            if (stateLoad != null) {
                stateLoad.dispose();
                stateLoad = null;
            }
            if (DependentPreferenceHelper
                    .getPositionsInListsEnabled(itemProgressView.getContext())) {
                final String boundUrl = item.getUrl();
                boundItemUrl = boundUrl;
                stateLoad = historyRecordManager.loadStreamState(infoItem)
                        .observeOn(io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
                                .mainThread())
                        .subscribe(st -> {
                            if (!boundUrl.equals(boundItemUrl)) {
                                return;
                            }
                            itemProgressView.setMax((int) item.getDuration());
                            itemProgressView.setProgress((int) TimeUnit.MILLISECONDS
                                    .toSeconds(st.getProgressMillis()));
                            itemProgressView.setVisibility(View.VISIBLE);
                        }, e -> { });
            }
        } else if (StreamTypeUtil.isLiveStream(item.getStreamType())) {
            itemDurationView.setText(R.string.duration_live);
            itemDurationView.setBackgroundColor(ContextCompat.getColor(itemBuilder.getContext(),
                    R.color.live_duration_background_color));
            itemDurationView.setVisibility(View.VISIBLE);
            itemProgressView.setVisibility(View.GONE);
        } else {
            itemDurationView.setVisibility(View.GONE);
            itemProgressView.setVisibility(View.GONE);
        }

        // Default thumbnail is shown on error, while loading and if the url is empty
        CoilHelper.INSTANCE.loadThumbnail(itemThumbnailView, item.getThumbnails());

        itemView.setOnClickListener(view -> {
            if (itemBuilder.getOnStreamSelectedListener() != null) {
                itemBuilder.getOnStreamSelectedListener().selected(item);
            }
        });
        // 귤튜브: 손가락이 닿는 순간부터 영상 정보를 받기 시작 (손을 뗄 때쯤엔 이미 와 있게)
        boundItemUrl = item.getUrl();
        boundServiceId = item.getServiceId();
        // (목록을 넘기려고 닿은 거면 받지 않음: 잠깐 기다렸다가, 넘기기로 바뀌면 취소)
        final Runnable prefetch = () -> org.schabi.newpipe.util.ExtractorHelper
                .prefetchStreamInfo(item.getServiceId(), item.getUrl());
        itemView.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    v.removeCallbacks(pendingPrefetch);
                    pendingPrefetch = prefetch;
                    v.postDelayed(prefetch, 90);
                    break;
                case android.view.MotionEvent.ACTION_UP:
                    if (pendingPrefetch == prefetch) {
                        v.removeCallbacks(prefetch);
                        pendingPrefetch = null;
                        prefetch.run();
                    }
                    break;
                case android.view.MotionEvent.ACTION_CANCEL:
                    v.removeCallbacks(pendingPrefetch);
                    pendingPrefetch = null;
                    break;
                default:
                    break;
            }
            return false;
        });

        switch (item.getStreamType()) {
            case AUDIO_STREAM:
            case VIDEO_STREAM:
            case LIVE_STREAM:
            case AUDIO_LIVE_STREAM:
            case POST_LIVE_STREAM:
            case POST_LIVE_AUDIO_STREAM:
                enableLongClick(item);
                break;
            case NONE:
            default:
                disableLongClick();
                break;
        }
    }

    @Override
    public void updateState(final InfoItem infoItem,
                            final HistoryRecordManager historyRecordManager) {
        final StreamInfoItem item = (StreamInfoItem) infoItem;

        StreamStateEntity state = null;
        if (DependentPreferenceHelper.getPositionsInListsEnabled(itemProgressView.getContext())) {
            state = historyRecordManager
                    .loadStreamState(infoItem)
                    .blockingGet();
        }
        if (state != null && item.getDuration() > 0
                && !StreamTypeUtil.isLiveStream(item.getStreamType())) {
            itemProgressView.setMax((int) item.getDuration());
            if (itemProgressView.getVisibility() == View.VISIBLE) {
                itemProgressView.setProgressAnimated((int) TimeUnit.MILLISECONDS
                        .toSeconds(state.getProgressMillis()));
            } else {
                itemProgressView.setProgress((int) TimeUnit.MILLISECONDS
                        .toSeconds(state.getProgressMillis()));
                ViewUtils.animate(itemProgressView, true, 500);
            }
        } else if (itemProgressView.getVisibility() == View.VISIBLE) {
            ViewUtils.animate(itemProgressView, false, 500);
        }
    }

    private void enableLongClick(final StreamInfoItem item) {
        addMoreButton(item);
        itemView.setLongClickable(true);
        itemView.setOnLongClickListener(view -> {
            if (itemBuilder.getOnStreamSelectedListener() != null) {
                itemBuilder.getOnStreamSelectedListener().held(item);
            }
            return true;
        });
    }

    /** 귤튜브: 제목 오른쪽 ⋮ (유튜브처럼, 꾹 누르기와 같은 메뉴) */
    private android.widget.ImageView moreButton;

    private void addMoreButton(final StreamInfoItem item) {
        if (!(itemView instanceof androidx.constraintlayout.widget.ConstraintLayout)) {
            return;
        }
        final View title = itemView.findViewById(R.id.itemVideoTitleView);
        if (title == null) {
            return;
        }
        final float d = itemView.getResources().getDisplayMetrics().density;
        if (moreButton == null) {
            moreButton = new android.widget.ImageView(itemView.getContext());
            moreButton.setImageResource(R.drawable.ic_more_vert);
            moreButton.setAlpha(0.75f);
            final int pad = (int) (8 * d);
            moreButton.setPadding(pad, pad, pad, pad);
            final androidx.constraintlayout.widget.ConstraintLayout.LayoutParams lp =
                    new androidx.constraintlayout.widget.ConstraintLayout.LayoutParams(
                            (int) (36 * d), (int) (40 * d));
            lp.topToTop = R.id.itemVideoTitleView;
            lp.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID;
            lp.topMargin = (int) (-6 * d);
            ((android.view.ViewGroup) itemView).addView(moreButton, lp);
            final android.view.ViewGroup.MarginLayoutParams tl =
                    (android.view.ViewGroup.MarginLayoutParams) title.getLayoutParams();
            tl.setMarginEnd(tl.getMarginEnd() + (int) (30 * d));
            title.setLayoutParams(tl);
        }
        moreButton.setVisibility(View.VISIBLE);
        moreButton.setOnClickListener(v -> {
            if (itemBuilder.getOnStreamSelectedListener() != null) {
                itemBuilder.getOnStreamSelectedListener().held(item);
            }
        });
    }

    private void disableLongClick() {
        if (moreButton != null) {
            moreButton.setVisibility(View.GONE);
        }
        itemView.setLongClickable(false);
        itemView.setOnLongClickListener(null);
    }
}
