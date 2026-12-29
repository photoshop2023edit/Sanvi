package org.schabi.newpipe.fragments.list.music;

import static org.schabi.newpipe.ktx.ViewUtils.animate;
import static org.schabi.newpipe.ktx.ViewUtils.animateHideRecyclerViewAllowingScrolling;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor.InfoItemsPage;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.fragments.list.BaseListFragment;
import org.schabi.newpipe.info_list.ItemViewMode;
import org.schabi.newpipe.ktx.ExceptionUtils;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.Localization;
import org.schabi.newpipe.util.StreamTypeUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

/**
 * Music-first Home feed powered by YouTube's India trending music kiosk,
 * seamlessly extended with paginated {@code music_songs} searches
 * (Hindi songs, new Hindi songs, bhajan). Strictly excludes live streams
 * and deduplicates tracks across all pages.
 */
public class MusicHomeFragment
        extends BaseListFragment<List<StreamInfoItem>, InfoItemsPage<StreamInfoItem>> {

    private static final String KIOSK_TRENDING_MUSIC = "trending_music";
    private static final String DEFAULT_CONTENT_COUNTRY = "IN";
    private static final int MIN_INITIAL_SONGS = 12;
    private static final String[] FALLBACK_QUERIES = {
            "Hindi songs",
            "new Hindi songs",
            "bhajan"
    };

    private static final int PHASE_KIOSK = 0;
    private static final int PHASE_SEARCH = 1;

    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Set<String> seenUrls = new HashSet<>();

    private int serviceId = ServiceList.YouTube.getServiceId();
    @Nullable
    private String kioskUrl;
    @Nullable
    private Page currentNextPage;
    private int currentPhase = PHASE_KIOSK;
    private int currentQueryIndex = 0;
    private boolean hasExhaustedAllSources = false;

    @Nullable
    private TextView loadingLabel;
    @Nullable
    private View noInternetView;
    @Nullable
    private Button emptyRetryButton;
    @Nullable
    private Button noInternetRetryButton;

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setUseDefaultStateSaving(false);
        serviceId = ServiceList.YouTube.getServiceId();
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_music_home, container, false);
    }

    @Override
    protected void initViews(final View rootView, final Bundle savedInstanceState) {
        super.initViews(rootView, savedInstanceState);
        loadingLabel = rootView.findViewById(R.id.loading_label);
        noInternetView = rootView.findViewById(R.id.no_internet_view);
        emptyRetryButton = rootView.findViewById(R.id.empty_retry_button);
        noInternetRetryButton = rootView.findViewById(R.id.no_internet_retry_button);
    }

    @Override
    protected void initListeners() {
        super.initListeners();
        if (emptyRetryButton != null) {
            emptyRetryButton.setOnClickListener(v -> reloadContent());
        }
        if (noInternetRetryButton != null) {
            noInternetRetryButton.setOnClickListener(v -> reloadContent());
        }
    }

    @Override
    public void onDestroyView() {
        disposables.clear();
        loadingLabel = null;
        noInternetView = null;
        emptyRetryButton = null;
        noInternetRetryButton = null;
        super.onDestroyView();
    }

    @Override
    public void onDestroy() {
        disposables.dispose();
        super.onDestroy();
    }

    @Override
    public void onResume() {
        super.onResume();
        if (useAsFrontPage && activity != null) {
            setTitle(getString(R.string.ss_top_bar_title));
        }
    }

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null && useAsFrontPage) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
    }

    @Override
    protected ItemViewMode getItemViewMode() {
        return ItemViewMode.CARD;
    }

    @Override
    protected void startLoading(final boolean forceLoad) {
        super.startLoading(forceLoad);
        disposables.clear();
        seenUrls.clear();
        infoListAdapter.clearStreamItemList();
        currentPhase = PHASE_KIOSK;
        currentQueryIndex = 0;
        currentNextPage = null;
        kioskUrl = null;
        hasExhaustedAllSources = false;

        if (!isNetworkAvailable(getContext())) {
            showNoInternetState();
            return;
        }

        disposables.add(loadInitialMusicFeed(forceLoad)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::handleInitialBatch, this::handleFeedError));
    }

    private Single<InitialBatch> loadInitialMusicFeed(final boolean forceLoad) {
        return Single.fromCallable(() -> {
            ensureIndiaContentCountry();
            final StreamingService service = NewPipe.getService(serviceId);
            final List<StreamInfoItem> collected = new ArrayList<>();
            final Set<String> localSeen = new HashSet<>();

            String resolvedKioskUrl = null;
            Page nextPage = null;
            int phase = PHASE_KIOSK;
            int queryIndex = 0;

            // 1. Try YouTube's trending_music kiosk first (India content country)
            if (service.getKioskList().getAvailableKiosks().contains(KIOSK_TRENDING_MUSIC)) {
                try {
                    final ListLinkHandlerFactory factory = service.getKioskList()
                            .getListLinkHandlerFactoryByType(KIOSK_TRENDING_MUSIC);
                    resolvedKioskUrl = factory.fromId(KIOSK_TRENDING_MUSIC).getUrl();
                    final KioskInfo info = KioskInfo.getInfo(service, resolvedKioskUrl);
                    appendUniqueNonLiveStreams(info.getRelatedItems(), localSeen, collected);
                    nextPage = info.getNextPage();
                } catch (final Throwable t) {
                    if (DEBUG) {
                        Log.w(TAG, "trending_music kiosk unavailable, falling back to search", t);
                    }
                    if (ExceptionUtils.isNetworkRelated(t) && collected.isEmpty()) {
                        throw new RuntimeException(t);
                    }
                    resolvedKioskUrl = null;
                    nextPage = null;
                }
            }

            // 2. If feed is short or kiosk unavailable, supplement via music_songs search
            if (collected.size() < MIN_INITIAL_SONGS) {
                phase = PHASE_SEARCH;
                while (collected.size() < MIN_INITIAL_SONGS
                        && queryIndex < FALLBACK_QUERIES.length) {
                    final String query = FALLBACK_QUERIES[queryIndex];
                    try {
                        final SearchInfo searchInfo = SearchInfo.getInfo(service,
                                service.getSearchQHFactory().fromQuery(
                                        query,
                                        Collections.singletonList(
                                                YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
                                        ""));
                        appendUniqueNonLiveInfoItems(
                                searchInfo.getRelatedItems(), localSeen, collected);
                        nextPage = searchInfo.getNextPage();
                        if (!Page.isValid(nextPage)) {
                            queryIndex++;
                            nextPage = null;
                        } else {
                            break;
                        }
                    } catch (final Throwable t) {
                        if (DEBUG) {
                            Log.w(TAG, "music_songs fallback failed for query=" + query, t);
                        }
                        if (ExceptionUtils.isNetworkRelated(t) && collected.isEmpty()) {
                            throw new RuntimeException(t);
                        }
                        queryIndex++;
                        nextPage = null;
                    }
                }
            }

            return new InitialBatch(collected, localSeen, resolvedKioskUrl,
                    nextPage, phase, queryIndex);
        });
    }

    private void handleInitialBatch(@NonNull final InitialBatch batch) {
        isLoading.set(false);
        hideNoInternetState();
        seenUrls.clear();
        seenUrls.addAll(batch.seenUrls);
        kioskUrl = batch.kioskUrl;
        currentNextPage = batch.nextPage;
        currentPhase = batch.phase;
        currentQueryIndex = batch.queryIndex;
        hasExhaustedAllSources = currentPhase == PHASE_SEARCH
                && !Page.isValid(currentNextPage)
                && currentQueryIndex >= FALLBACK_QUERIES.length;

        if (batch.items.isEmpty()) {
            showEmptyState();
            return;
        }

        handleResult(batch.items);
    }

    @Override
    public void handleResult(final List<StreamInfoItem> result) {
        super.handleResult(result);
        final List<InfoItem> infoItems = new ArrayList<>(result);
        infoListAdapter.addInfoItemList(infoItems);
        showListFooter(hasMoreItems());
    }

    @Override
    protected void loadMoreItems() {
        if (isLoading.get() || hasExhaustedAllSources) {
            showListFooter(false);
            return;
        }
        if (!isNetworkAvailable(getContext())) {
            showListFooter(false);
            return;
        }

        isLoading.set(true);
        showListFooter(true);

        disposables.add(loadNextPageSingle()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::handleMoreBatch, throwable -> {
                    isLoading.set(false);
                    showListFooter(false);
                    if (DEBUG) {
                        Log.w(TAG, "Error loading next music page", throwable);
                    }
                }));
    }

    private Single<MoreBatch> loadNextPageSingle() {
        return Single.fromCallable(() -> {
            ensureIndiaContentCountry();
            final StreamingService service = NewPipe.getService(serviceId);
            final List<StreamInfoItem> newItems = new ArrayList<>();
            final Set<String> localSeen = new HashSet<>(seenUrls);

            int phase = currentPhase;
            int queryIndex = currentQueryIndex;
            Page nextPage = currentNextPage;

            // Continue kiosk pagination if valid
            if (phase == PHASE_KIOSK && kioskUrl != null && Page.isValid(nextPage)) {
                try {
                    final InfoItemsPage<StreamInfoItem> page =
                            KioskInfo.getMoreItems(service, kioskUrl, nextPage);
                    appendUniqueNonLiveStreams(page.getItems(), localSeen, newItems);
                    nextPage = page.getNextPage();
                    if (!Page.isValid(nextPage)) {
                        phase = PHASE_SEARCH;
                        nextPage = null;
                    }
                } catch (final Throwable t) {
                    if (DEBUG) {
                        Log.w(TAG, "Kiosk pagination stopped, switching to music_songs", t);
                    }
                    phase = PHASE_SEARCH;
                    nextPage = null;
                }
            } else if (phase == PHASE_KIOSK) {
                phase = PHASE_SEARCH;
                nextPage = null;
            }

            // Use paginated music_songs queries when needed
            if (phase == PHASE_SEARCH && newItems.isEmpty()) {
                while (newItems.isEmpty() && queryIndex < FALLBACK_QUERIES.length) {
                    final String query = FALLBACK_QUERIES[queryIndex];
                    final List<String> filters = Collections.singletonList(
                            YoutubeSearchQueryHandlerFactory.MUSIC_SONGS);
                    try {
                        if (Page.isValid(nextPage)) {
                            final InfoItemsPage<InfoItem> page =
                                    ExtractorHelper.getMoreSearchItems(
                                            serviceId, query, filters, "", nextPage)
                                            .blockingGet();
                            appendUniqueNonLiveInfoItems(page.getItems(), localSeen, newItems);
                            nextPage = page.getNextPage();
                            if (!Page.isValid(nextPage)) {
                                queryIndex++;
                                nextPage = null;
                            }
                        } else {
                            final SearchInfo searchInfo = ExtractorHelper.searchFor(
                                            serviceId, query, filters, "")
                                    .blockingGet();
                            appendUniqueNonLiveInfoItems(
                                    searchInfo.getRelatedItems(), localSeen, newItems);
                            nextPage = searchInfo.getNextPage();
                            if (!Page.isValid(nextPage)) {
                                queryIndex++;
                                nextPage = null;
                            }
                        }
                    } catch (final Throwable t) {
                        if (DEBUG) {
                            Log.w(TAG, "Search pagination error for query=" + query, t);
                        }
                        queryIndex++;
                        nextPage = null;
                    }
                }
            }

            final boolean exhausted = phase == PHASE_SEARCH
                    && !Page.isValid(nextPage)
                    && queryIndex >= FALLBACK_QUERIES.length;
            return new MoreBatch(newItems, localSeen, nextPage, phase, queryIndex, exhausted);
        });
    }

    private void handleMoreBatch(@NonNull final MoreBatch batch) {
        isLoading.set(false);
        seenUrls.clear();
        seenUrls.addAll(batch.seenUrls);
        currentNextPage = batch.nextPage;
        currentPhase = batch.phase;
        currentQueryIndex = batch.queryIndex;
        hasExhaustedAllSources = batch.exhausted;

        if (!batch.items.isEmpty()) {
            infoListAdapter.addInfoItemList(new ArrayList<>(batch.items));
        }
        showListFooter(hasMoreItems());
    }

    @Override
    protected boolean hasMoreItems() {
        if (hasExhaustedAllSources) {
            return false;
        }
        if (currentPhase == PHASE_KIOSK) {
            return true;
        }
        return Page.isValid(currentNextPage) || currentQueryIndex < FALLBACK_QUERIES.length;
    }

    private void handleFeedError(@NonNull final Throwable throwable) {
        isLoading.set(false);
        final Throwable cause = (throwable instanceof RuntimeException
                && throwable.getCause() != null) ? throwable.getCause() : throwable;

        if (!isNetworkAvailable(getContext()) || ExceptionUtils.isNetworkRelated(cause)) {
            showNoInternetState();
            return;
        }
        if (infoListAdapter.getItemsList().isEmpty()) {
            showError(new ErrorInfo(cause, UserAction.REQUESTED_KIOSK,
                    "Loading SS Sanvi Music home feed"));
        } else {
            showListFooter(false);
        }
    }

    private void ensureIndiaContentCountry() {
        final Context ctx = getContext();
        if (ctx != null) {
            NewPipe.setupLocalization(
                    Localization.getPreferredLocalization(ctx),
                    new ContentCountry(DEFAULT_CONTENT_COUNTRY));
        }
    }

    private void appendUniqueNonLiveStreams(@Nullable final List<StreamInfoItem> items,
                                            @NonNull final Set<String> seen,
                                            @NonNull final List<StreamInfoItem> out) {
        if (items == null) {
            return;
        }
        for (final StreamInfoItem item : items) {
            if (isValidSongItem(item, seen)) {
                out.add(item);
            }
        }
    }

    private void appendUniqueNonLiveInfoItems(@Nullable final List<InfoItem> items,
                                              @NonNull final Set<String> seen,
                                              @NonNull final List<StreamInfoItem> out) {
        if (items == null) {
            return;
        }
        for (final InfoItem item : items) {
            if (item instanceof StreamInfoItem) {
                final StreamInfoItem stream = (StreamInfoItem) item;
                if (isValidSongItem(stream, seen)) {
                    out.add(stream);
                }
            }
        }
    }

    private boolean isValidSongItem(@Nullable final StreamInfoItem item,
                                    @NonNull final Set<String> seen) {
        if (item == null || StreamTypeUtil.isLiveStream(item.getStreamType())) {
            return false;
        }
        final String url = normalizeUrl(item.getUrl());
        if (url.isEmpty() || !seen.add(url)) {
            return false;
        }
        return true;
    }

    @NonNull
    private static String normalizeUrl(@Nullable final String url) {
        if (url == null) {
            return "";
        }
        String normalized = url.trim().toLowerCase(Locale.ROOT);
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    private static boolean isNetworkAvailable(@Nullable final Context context) {
        if (context == null) {
            return true;
        }
        final ConnectivityManager cm =
                (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            return true;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            final Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            final NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        }
        return true;
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Visual states
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void showLoading() {
        super.showLoading();
        hideNoInternetState();
        if (loadingLabel != null) {
            animate(loadingLabel, true, 300);
        }
    }

    @Override
    public void hideLoading() {
        super.hideLoading();
        hideNoInternetState();
        if (loadingLabel != null) {
            animate(loadingLabel, false, 0);
        }
    }

    @Override
    public void showEmptyState() {
        super.showEmptyState();
        hideNoInternetState();
        if (loadingLabel != null) {
            animate(loadingLabel, false, 0);
        }
    }

    @Override
    public void handleError() {
        super.handleError();
        hideNoInternetState();
        if (loadingLabel != null) {
            animate(loadingLabel, false, 0);
        }
    }

    private void showNoInternetState() {
        isLoading.set(false);
        hideLoading();
        hideErrorPanel();
        if (emptyStateView != null) {
            animate(emptyStateView, false, 0);
        }
        if (loadingLabel != null) {
            animate(loadingLabel, false, 0);
        }
        animateHideRecyclerViewAllowingScrolling(itemsList);
        if (noInternetView != null) {
            animate(noInternetView, true, 200);
        }
        showListFooter(false);
    }

    private void hideNoInternetState() {
        if (noInternetView != null) {
            animate(noInternetView, false, 0);
        }
    }

    private static final class InitialBatch {
        final List<StreamInfoItem> items;
        final Set<String> seenUrls;
        @Nullable
        final String kioskUrl;
        @Nullable
        final Page nextPage;
        final int phase;
        final int queryIndex;

        InitialBatch(final List<StreamInfoItem> items,
                     final Set<String> seenUrls,
                     @Nullable final String kioskUrl,
                     @Nullable final Page nextPage,
                     final int phase,
                     final int queryIndex) {
            this.items = items;
            this.seenUrls = seenUrls;
            this.kioskUrl = kioskUrl;
            this.nextPage = nextPage;
            this.phase = phase;
            this.queryIndex = queryIndex;
        }
    }

    private static final class MoreBatch {
        final List<StreamInfoItem> items;
        final Set<String> seenUrls;
        @Nullable
        final Page nextPage;
        final int phase;
        final int queryIndex;
        final boolean exhausted;

        MoreBatch(final List<StreamInfoItem> items,
                  final Set<String> seenUrls,
                  @Nullable final Page nextPage,
                  final int phase,
                  final int queryIndex,
                  final boolean exhausted) {
            this.items = items;
            this.seenUrls = seenUrls;
            this.nextPage = nextPage;
            this.phase = phase;
            this.queryIndex = queryIndex;
            this.exhausted = exhausted;
        }
    }
}
