package org.schabi.newpipe.fragments.list.comments;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.schabi.newpipe.R;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.comments.CommentsInfo;
import org.schabi.newpipe.extractor.comments.CommentsInfoItem;
import org.schabi.newpipe.fragments.list.BaseListInfoFragment;
import org.schabi.newpipe.info_list.ItemViewMode;
import org.schabi.newpipe.ktx.ViewUtils;
import org.schabi.newpipe.util.ExtractorHelper;

import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;

public class CommentsFragment extends BaseListInfoFragment<CommentsInfoItem, CommentsInfo> {
    private final CompositeDisposable disposables = new CompositeDisposable();

    private TextView emptyStateDesc;

    public static CommentsFragment getInstance(final int serviceId, final String url,
                                               final String name) {
        final CommentsFragment instance = new CommentsFragment();
        instance.setInitialData(serviceId, url, name);
        return instance;
    }

    public CommentsFragment() {
        super(UserAction.REQUESTED_COMMENTS);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);

        emptyStateDesc = rootView.findViewById(R.id.empty_state_desc);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        final View list = inflater.inflate(R.layout.fragment_comments, container, false);
        // 귤튜브: 맨 위에 '댓글 추가…' 줄 (누르면 댓글 쓰기)
        final android.widget.LinearLayout wrap = new android.widget.LinearLayout(inflater.getContext());
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        wrap.addView(org.schabi.newpipe.backtube.DetailExtras.composerBar(requireActivity(), url,
                () -> { }));  // 새 댓글은 btAddMyComment 로 맨 위에 넣음 (다시 불러오면 목록이 지워졌음)
        wrap.addView(list, new android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return wrap;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        disposables.clear();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Load and handle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    protected Single<ListExtractor.InfoItemsPage<CommentsInfoItem>> loadMoreItemsLogic() {
        return ExtractorHelper.getMoreCommentItems(serviceId, currentInfo, currentNextPage);
    }

    @Override
    protected Single<CommentsInfo> loadResult(final boolean forceLoad) {
        return ExtractorHelper.getCommentsInfo(serviceId, url, forceLoad);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Contract
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void handleResult(@NonNull final CommentsInfo result) {
        super.handleResult(result);

        emptyStateDesc.setText(
                result.isCommentsDisabled()
                        ? R.string.comments_are_disabled
                        : R.string.no_comments);

        ViewUtils.slideUp(requireView(), 120, 150, 0.06f);
        disposables.clear();
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Utils
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void setTitle(final String title) { }

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) { }

    @Override
    protected ItemViewMode getItemViewMode() {
        return ItemViewMode.LIST;
    }

    public boolean scrollToComment(final CommentsInfoItem comment) {
        final int position = infoListAdapter.getItemsList().indexOf(comment);
        if (position < 0) {
            return false;
        }

        itemsList.scrollToPosition(position);
        return true;
    }

    /** 귤튜브: 방금 쓴 내 댓글을 목록 맨 위에 바로 보여 줌 (다시 들어가지 않아도) */
    public void btAddMyComment(final String id, final String text, final String author,
                               final String avatar) {
        if (infoListAdapter == null) {
            return;
        }
        final CommentsInfoItem item = new CommentsInfoItem(serviceId, url, author);
        item.setCommentId(id);
        item.setCommentText(new org.schabi.newpipe.extractor.stream.Description(text,
                org.schabi.newpipe.extractor.stream.Description.Type.PLAIN_TEXT));
        item.setUploaderName(author);
        item.setTextualUploadDate("방금");
        if (avatar != null) {
            item.setUploaderAvatars(java.util.List.of(new org.schabi.newpipe.extractor.Image(
                    avatar, -1, -1, org.schabi.newpipe.extractor.Image.ResolutionLevel.UNKNOWN)));
        }
        infoListAdapter.getItemsList().add(0, item);
        infoListAdapter.notifyDataSetChanged();
        if (itemsList != null) {
            itemsList.scrollToPosition(0);
        }
    }
}
