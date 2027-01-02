package org.schabi.newpipe.settings;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import org.json.JSONObject;
import org.schabi.newpipe.DownloaderImpl;
import org.schabi.newpipe.R;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.util.ServiceHelper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static java.util.Collections.singletonList;

public class ProxySettingsFragment extends BasePreferenceFragment {
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    public void onCreatePreferences(final Bundle savedInstanceState, final String rootKey) {
        addPreferencesFromResourceRegistry();

        Preference proxyToken = findPreference(getString(R.string.proxy_token_key));
        Preference enableProxy = findPreference(getString(R.string.enable_proxy_key));

        proxyToken.setOnPreferenceChangeListener((preference, newValue) -> {
            // Return true first to allow the value to be saved
            mainHandler.postDelayed(() -> {
                final Context ctx = getContext();
                if (ctx != null) {
                    // Now SharedPreferences will have the new value
                    ServiceHelper.initServices(ctx);
                }
            }, 100);
            return true;
        });

        enableProxy.setOnPreferenceChangeListener((preference, newValue) -> {
            // Return true first to allow the value to be saved
            mainHandler.postDelayed(() -> {
                final Context ctx = getContext();
                if (ctx != null) {
                    // Now SharedPreferences will have the new value
                    ServiceHelper.initServices(ctx);
                }
            }, 100);
            return true;
        });

        findPreference(getString(R.string.check_token_validity_key))
                .setOnPreferenceClickListener(preference -> {
                    final Context appContext = requireContext().getApplicationContext();
                    final SharedPreferences pref =
                            PreferenceManager.getDefaultSharedPreferences(appContext);
                    final String token = pref.getString(getString(R.string.proxy_token_key), "");
                    final Map<String, List<String>> headers = new HashMap<>();
                    headers.put("Authorization", singletonList("Bearer " + token));
                    disposables.add(Single.fromCallable(() ->
                            DownloaderImpl.getInstance()
                                    .get("https://api.pipepipe.dev/token-status", headers))
                            .subscribeOn(Schedulers.io())
                            .observeOn(AndroidSchedulers.mainThread())
                            .subscribe(this::handleTokenStatusResponse, e -> {
                                final Context ctx = getContext();
                                if (ctx != null && isAdded()) {
                                    Toast.makeText(ctx, R.string.network_error, Toast.LENGTH_SHORT)
                                            .show();
                                }
                            }));
                    return true;
                });

        findPreference(getString(R.string.donation_encouragement_key))
                .setOnPreferenceClickListener(preference -> {
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setData(Uri.parse(getString(R.string.donation_url)));
                    preference.getContext().startActivity(intent);
                    return true;
                });
    }

    private void handleTokenStatusResponse(final Response resp) {
        final Context ctx = getContext();
        if (ctx == null || !isAdded()) {
            return;
        }
        try {
            final JSONObject jsonObject = new JSONObject(resp.responseBody());
            if (resp.responseCode() >= 400) {
                Toast.makeText(ctx, "Error: " + jsonObject.optString("error"),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            if (jsonObject.optBoolean("is_valid")) {
                final String validUntil = jsonObject.optString("valid_until")
                        .replace("T", " ").split("\\.")[0];
                Toast.makeText(ctx, getString(R.string.valid_until) + ": " + validUntil,
                        Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(ctx, R.string.token_expired, Toast.LENGTH_SHORT).show();
            }
        } catch (final Exception e) {
            Toast.makeText(ctx, R.string.network_error, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        disposables.clear();
        super.onDestroy();
    }
}
