package org.schabi.newpipe.fragments.list.kiosk;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.error.ErrorInfo;
import org.schabi.newpipe.error.UserAction;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.exceptions.ExtractionException;
import org.schabi.newpipe.extractor.kiosk.KioskInfo;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandlerFactory;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.fragments.BackPressable;
import org.schabi.newpipe.fragments.list.BaseListInfoFragment;
import org.schabi.newpipe.util.ExtractorHelper;
import org.schabi.newpipe.util.KioskTranslator;
import org.schabi.newpipe.util.Localization;

import io.reactivex.rxjava3.core.Single;

/**
 * Created by Christian Schabesberger on 23.09.17.
 * <p>
 * Copyright (C) Christian Schabesberger 2017 <chris.schabesberger@mailbox.org>
 * KioskFragment.java is part of NewPipe.
 * </p>
 * <p>
 * NewPipe is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * </p>
 * <p>
 * NewPipe is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * </p>
 * <p>
 * You should have received a copy of the GNU General Public License
 * along with NewPipe. If not, see <http://www.gnu.org/licenses/>.
 * </p>
 */

public class KioskFragment extends BaseListInfoFragment<StreamInfoItem, KioskInfo>
        implements BackPressable {

    String kioskId = "";
    String kioskTranslatedName;
    ContentCountry contentCountry;

    /*//////////////////////////////////////////////////////////////////////////
    // Views
    //////////////////////////////////////////////////////////////////////////*/

    public static KioskFragment getInstance(final int serviceId) throws ExtractionException {
        return getInstance(serviceId, NewPipe.getService(serviceId)
                .getKioskList().getDefaultKioskId());
    }

    public static KioskFragment getInstance(final int serviceId, final String kioskId)
            throws ExtractionException {
        final KioskFragment instance = new KioskFragment();
        final StreamingService service = NewPipe.getService(serviceId);
        final ListLinkHandlerFactory kioskLinkHandlerFactory = service.getKioskList()
                .getListLinkHandlerFactoryByType(kioskId);
        instance.setInitialData(serviceId,
                kioskLinkHandlerFactory.fromId(kioskId).getUrl(), kioskId);
        instance.kioskId = kioskId;
        return instance;
    }

    public KioskFragment() {
        super(UserAction.REQUESTED_KIOSK);
    }

    @Override
    public void onSaveInstanceState(@NonNull final Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("kioskId", kioskId);
        outState.putSerializable("contentCountry", contentCountry);
    }

    @Override
    protected void onRestoreInstanceState(@NonNull final Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        kioskId = savedInstanceState.getString("kioskId", "");
        contentCountry = (ContentCountry) savedInstanceState.getSerializable("contentCountry");
    }

    /*//////////////////////////////////////////////////////////////////////////
    // LifeCycle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        kioskTranslatedName = KioskTranslator.getTranslatedKioskName(kioskId, activity);
        name = kioskTranslatedName;
        contentCountry = Localization.getPreferredContentCountry(requireContext());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!Localization.getPreferredContentCountry(requireContext()).equals(contentCountry)) {
            reloadContent();
        }
        if (useAsFrontPage && activity != null) {
            try {
                setTitle(kioskTranslatedName);
            } catch (final Exception e) {
            showSnackBarError(new ErrorInfo(e, UserAction.UI_ERROR, "Setting kiosk title")
                    .asWarning());
            }
        }
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_kiosk, container, false);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Menu
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void onCreateOptionsMenu(@NonNull final Menu menu,
                                    @NonNull final MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        final ActionBar supportActionBar = activity.getSupportActionBar();
        if (supportActionBar != null && useAsFrontPage) {
            supportActionBar.setDisplayHomeAsUpEnabled(false);
        }
        inflater.inflate(R.menu.menu_kiosk, menu);
        updateKioskTranslateMenu(menu);
    }

    @Override
    public void onPrepareOptionsMenu(@NonNull final Menu menu) {
        super.onPrepareOptionsMenu(menu);
        updateKioskTranslateMenu(menu);
    }

    private void updateKioskTranslateMenu(@NonNull final Menu menu) {
        final var config = org.schabi.newpipe.util.translate.TranslateSettings.read(requireContext());
        final MenuItem globalItem = menu.findItem(R.id.action_translate_global);
        if (globalItem != null) {
            final boolean isHostedInMain = getParentFragment()
                    instanceof org.schabi.newpipe.fragments.MainFragment;
            if (isHostedInMain || useAsFrontPage) {
                globalItem.setVisible(false);
            } else {
                org.schabi.newpipe.util.translate.TranslateBinder.updateMenuItem(
                        globalItem,
                        requireContext(),
                        org.schabi.newpipe.util.translate.TranslateSession
                                .isGlobalTranslateActive(config));
            }
        }
        org.schabi.newpipe.util.translate.TranslateBinder.updateTitlesMenuItem(
                menu.findItem(R.id.action_translate_kiosk),
                requireContext(),
                org.schabi.newpipe.util.translate.TranslateSession.isFeedTranslateActive(config));
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull final MenuItem item) {
        if (item.getItemId() == R.id.action_translate_global) {
            final boolean active = org.schabi.newpipe.util.translate.TranslateSession
                    .toggleGlobalTranslateAll();
            org.schabi.newpipe.util.translate.TranslateBinder.updateMenuItem(
                    item, requireContext(), active);
            activity.invalidateOptionsMenu();
            android.widget.Toast.makeText(
                    requireContext(),
                    active ? R.string.translate_global_on_toast : R.string.translate_global_off_toast,
                    android.widget.Toast.LENGTH_SHORT
            ).show();
            if (infoListAdapter != null) {
                infoListAdapter.notifyDataSetChanged();
            }
            return true;
        }
        if (item.getItemId() == R.id.action_translate_kiosk) {
            final boolean active = org.schabi.newpipe.util.translate.TranslateSession
                    .toggleTitlesOnly();
            final var config = org.schabi.newpipe.util.translate.TranslateSettings
                    .read(requireContext());
            org.schabi.newpipe.util.translate.TranslateBinder.updateTitlesMenuItem(
                    item,
                    requireContext(),
                    org.schabi.newpipe.util.translate.TranslateSession.isFeedTranslateActive(config));
            android.widget.Toast.makeText(
                    requireContext(),
                    active ? R.string.translate_titles_on_toast : R.string.translate_titles_off_toast,
                    android.widget.Toast.LENGTH_SHORT
            ).show();
            if (infoListAdapter != null) {
                infoListAdapter.notifyDataSetChanged();
            }
            return true;
        }
        if (item.getItemId() == R.id.action_search_local) {
            openLocalFilter();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onBackPressed() {
        return closeLocalFilterOnBack();
    }

    @Override
    public void onViewCreated(@NonNull final View view, @Nullable final Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        org.schabi.newpipe.util.translate.TranslateSession.scopeVersion.observe(
                getViewLifecycleOwner(), v -> {
                    if (infoListAdapter != null) {
                        infoListAdapter.notifyDataSetChanged();
                    }
                });
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Load and handle
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public Single<KioskInfo> loadResult(final boolean forceReload) {
        contentCountry = Localization.getPreferredContentCountry(requireContext());
        return ExtractorHelper.getKioskInfo(serviceId, url, forceReload);
    }

    @Override
    public Single<ListExtractor.InfoItemsPage<StreamInfoItem>> loadMoreItemsLogic() {
        return ExtractorHelper.getMoreKioskItems(serviceId, url, currentNextPage);
    }

    /*//////////////////////////////////////////////////////////////////////////
    // Contract
    //////////////////////////////////////////////////////////////////////////*/

    @Override
    public void handleResult(@NonNull final KioskInfo result) {
        super.handleResult(result);

        name = kioskTranslatedName;
        setTitle(kioskTranslatedName);
    }

    @Override
    protected boolean supportsMultiSelect() {
        return true;
    }
}
