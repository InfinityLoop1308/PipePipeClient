package org.schabi.newpipe.fragments.list.videos;

import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.RelatedItemsHeaderBinding;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.fragments.list.BaseListInfoFragment;
import org.schabi.newpipe.info_list.ItemViewMode;
import org.schabi.newpipe.ktx.ViewUtils;
import org.schabi.newpipe.util.RelatedItemInfo;

import java.util.Queue;
import java.util.function.Supplier;

import io.reactivex.rxjava3.core.Single;

public class RelatedItemsFragment extends BaseListInfoFragment<InfoItem, RelatedItemInfo>
        implements SharedPreferences.OnSharedPreferenceChangeListener {
    private RelatedItemInfo relatedItemInfo;

    /*//////////////////////////////////////////////////////////////////////////
    // Views
    //////////////////////////////////////////////////////////////////////////*/

    private RelatedItemsHeaderBinding headerBinding;

    public static RelatedItemsFragment getInstance(final StreamInfo info) {
        final RelatedItemsFragment instance = new RelatedItemsFragment();
        instance.setInitialData(info);
        return instance;
    }

    public RelatedItemsFragment() {
        super(UserAction.REQUESTED_STREAM);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_related_items, container, false);
    }

    @Override
    public void onViewCreated(@NonNull final View view, @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        final String scopeKey = org.schabi.newpipe.util.translate.TranslateSession
                .relatedScope(url);
        if (infoListAdapter != null) {
            infoListAdapter.setTranslationScope(scopeKey);
        }
        org.schabi.newpipe.util.translate.TranslateSession.scopeVersion.observe(
                getViewLifecycleOwner(), v -> {
                    if (getContext() == null) {
                        return;
                    }
                    final var cfg = org.schabi.newpipe.util.translate.TranslateSettings
                            .read(requireContext());
                    final String currentScope = org.schabi.newpipe.util.translate.TranslateSession
                            .relatedScope(url);
                    if (infoListAdapter != null) {
                        infoListAdapter.setTranslationScope(currentScope);
                        infoListAdapter.notifyDataSetChanged();
                    }
                    if (headerBinding != null) {
                        org.schabi.newpipe.util.translate.TranslateBinder.updateButtonTint(
                                headerBinding.relatedTranslateAllButton,
                                org.schabi.newpipe.util.translate.TranslateSession
                                        .isScopeActive(currentScope, cfg),
                                false,
                                false);
                    }
                });
    }

    @Override
    public void onDestroyView() {
        headerBinding = null;
        super.onDestroyView();
    }

    @Override
    protected Supplier<View> getListHeaderSupplier() {
        if (relatedItemInfo == null || relatedItemInfo.getRelatedItems() == null) {
            return null;
        }

        headerBinding = RelatedItemsHeaderBinding
                .inflate(activity.getLayoutInflater(), itemsList, false);

        final SharedPreferences pref = PreferenceManager
                .getDefaultSharedPreferences(requireContext());
        final boolean autoplay = pref.getBoolean(getString(R.string.auto_queue_key), false);
        headerBinding.autoplaySwitch.setChecked(autoplay);
        headerBinding.autoplaySwitch.setOnCheckedChangeListener((compoundButton, b) ->
                PreferenceManager.getDefaultSharedPreferences(requireContext()).edit()
                        .putBoolean(getString(R.string.auto_queue_key), b).apply());

        final var cfg = org.schabi.newpipe.util.translate.TranslateSettings.read(requireContext());
        final String scopeKey = org.schabi.newpipe.util.translate.TranslateSession
                .relatedScope(url);
        headerBinding.relatedTranslateAllButton.setVisibility(
                cfg.isSurfaceVisible(org.schabi.newpipe.util.translate.TranslateSurface.FEED)
                        ? View.VISIBLE : View.GONE);
        org.schabi.newpipe.util.translate.TranslateBinder.updateButtonTint(
                headerBinding.relatedTranslateAllButton,
                org.schabi.newpipe.util.translate.TranslateSession.isScopeActive(scopeKey, cfg),
                false,
                false);
        headerBinding.relatedTranslateAllButton.setOnClickListener(v -> {
            final String currentScope = org.schabi.newpipe.util.translate.TranslateSession
                    .relatedScope(url);
            if (currentScope == null) {
                return;
            }
            final var currentCfg = org.schabi.newpipe.util.translate.TranslateSettings
                    .read(requireContext());
            final boolean active = org.schabi.newpipe.util.translate.TranslateSession
                    .toggleScope(currentScope, currentCfg);
            org.schabi.newpipe.util.translate.TranslateBinder.updateButtonTint(
                    headerBinding.relatedTranslateAllButton, active, false, false);
            android.widget.Toast.makeText(
                    requireContext(),
                    active ? R.string.translate_related_on_toast : R.string.translate_related_off_toast,
                    android.widget.Toast.LENGTH_SHORT
            ).show();
            if (infoListAdapter != null) {
                infoListAdapter.setTranslationScope(currentScope);
                infoListAdapter.notifyDataSetChanged();
            }
        });
        headerBinding.relatedTranslateAllButton.setOnLongClickListener(v -> {
            org.schabi.newpipe.util.translate.TranslateSettings.showLanguagePicker(
                    requireContext(), () -> {
                        if (infoListAdapter != null) {
                            infoListAdapter.notifyDataSetChanged();
                        }
                    });
            return true;
        });

        return headerBinding::getRoot;
    }

    @Override
    protected Single<ListExtractor.InfoItemsPage<InfoItem>> loadMoreItemsLogic() {
        return Single.fromCallable(ListExtractor.InfoItemsPage::emptyPage);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Contract
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    protected Single<RelatedItemInfo> loadResult(final boolean forceLoad) {
        return Single.fromCallable(() -> relatedItemInfo);
    }

    @Override
    public void showLoading() {
        super.showLoading();
        if (headerBinding != null) {
            headerBinding.getRoot().setVisibility(View.INVISIBLE);
        }
    }

    @Override
    public void handleResult(@NonNull final RelatedItemInfo result) {
        super.handleResult(result);

        if (headerBinding != null) {
            headerBinding.getRoot().setVisibility(View.VISIBLE);
        }
        ViewUtils.slideUp(requireView(), 120, 96, 0.06f);

    }

    /*//////////////////////////////////////////////////////////////////////////
    // Utils
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void setTitle(final String title) {
        // Nothing to do - override parent
    }

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        // Nothing to do - override parent
    }

    private void setInitialData(final StreamInfo info) {
        super.setInitialData(info.getServiceId(), info.getUrl(), info.getName());
        if (this.relatedItemInfo == null) {
            this.relatedItemInfo = RelatedItemInfo.getInfo(info);
        }
    }

    @Override
    public void writeTo(final Queue<Object> objectsToSave) {
        super.writeTo(objectsToSave);
        objectsToSave.add(relatedItemInfo);
    }

    @Override
    public void readFrom(@NonNull final Queue<Object> savedObjects) throws Exception {
        super.readFrom(savedObjects);
        relatedItemInfo = (RelatedItemInfo) savedObjects.poll();
    }

    @Override
    public void onSharedPreferenceChanged(final SharedPreferences sharedPreferences,
                                          final String s) {
        if (headerBinding != null) {
            headerBinding.autoplaySwitch.setChecked(
                    sharedPreferences.getBoolean(
                            getString(R.string.auto_queue_key), false));
        }
    }

    @Override
    protected ItemViewMode getItemViewMode() {
        ItemViewMode mode = super.getItemViewMode();
        // Only list mode is supported. Either List or card will be used.
        if (mode != ItemViewMode.LIST && mode != ItemViewMode.CARD) {
            mode = ItemViewMode.LIST;
        }
        return mode;
    }
}
