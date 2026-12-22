package org.schabi.newpipe.fragments.list.sponsorblock;

import static org.schabi.newpipe.util.TimeUtils.millisecondsToString;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import io.reactivex.rxjava3.core.Single;
import org.schabi.newpipe.R;
import org.schabi.newpipe.databinding.FragmentSponsorBlockBinding;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockAction;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockCategory;
import org.schabi.newpipe.extractor.sponsorblock.SponsorBlockSegment;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.fragments.StateSaverFragment;
import org.schabi.newpipe.util.SponsorBlockHelper;
import org.schabi.newpipe.util.SponsorBlockMode;

import java.util.Queue;

public class SponsorBlockFragment
        extends StateSaverFragment
        implements CompoundButton.OnCheckedChangeListener,
        SponsorBlockSegmentListAdapterListener {
    StreamInfo streamInfo = null;
    FragmentSponsorBlockBinding binding;
    Integer markedStartTime = null;
    Integer markedEndTime = null;
    private SponsorBlockSegmentListAdapter segmentListAdapter;
    private int currentProgress = -1;
    private @Nullable SponsorBlockFragmentListener sponsorBlockFragmentListener;
    private SponsorBlockMode currentSponsorBlockMode = null;

    public SponsorBlockFragment() {
    }

    public SponsorBlockFragment(@NonNull final StreamInfo streamInfo) {
        this.streamInfo = streamInfo;
    }

    @Override
    public String generateSuffix() {
        return "." + System.nanoTime() + ".sponsorblock";
    }

    @Override
    public void writeTo(final Queue<Object> objectsToSave) {
        objectsToSave.add(streamInfo);
    }

    @Override
    public void readFrom(@NonNull final Queue<Object> savedObjects) {
        streamInfo = (StreamInfo) savedObjects.poll();
    }

    @Override
    public void onCreate(final Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
    }

    @Override
    public void onAttach(@NonNull final Context context) {
        super.onAttach(context);

        if (streamInfo == null) {
            return;
        }

        segmentListAdapter = new SponsorBlockSegmentListAdapter(context, this);
        segmentListAdapter.setItems(streamInfo.getSponsorBlockSegments());
    }

    @Override
    public void onDetach() {
        super.onDetach();
    }

    @Override
    public View onCreateView(@NonNull final LayoutInflater inflater,
                             @Nullable final ViewGroup container,
                             @Nullable final Bundle savedInstanceState) {
        binding = FragmentSponsorBlockBinding.inflate(inflater, container, false);

        binding.sponsorBlockControlsMarkSegmentStart.setOnClickListener(v ->
                doMarkPendingSegment(true));
        binding.sponsorBlockControlsMarkSegmentEnd.setOnClickListener(v ->
                doMarkPendingSegment(false));
        binding.sponsorBlockControlsSegmentStart.setOnClickListener(v -> {
            if (markedStartTime == null) {
                showTimeInputDialog(true);
            } else {
                doPendingSegmentSeek(true);
            }
        });
        binding.sponsorBlockControlsSegmentEnd.setOnClickListener(v -> {
            if (markedEndTime == null) {
                showTimeInputDialog(false);
            } else {
                doPendingSegmentSeek(false);
            }
        });
        binding.sponsorBlockControlsSegmentStart.setOnLongClickListener(v -> {
            showTimeInputDialog(true);
            return true;
        });
        binding.sponsorBlockControlsSegmentEnd.setOnLongClickListener(v -> {
            showTimeInputDialog(false);
            return true;
        });
        binding.sponsorBlockControlsClearSegment.setOnClickListener(v ->
                doClearPendingSegment());
        binding.sponsorBlockControlsSubmitSegment.setOnClickListener(v ->
                doSubmitPendingSegment());

        binding.segmentList.setAdapter(segmentListAdapter);

        binding.skippingIsEnabledSwitch.setChecked(
                currentSponsorBlockMode == SponsorBlockMode.ENABLED);

        binding.skippingIsEnabledSwitch.setOnCheckedChangeListener(this);

        return binding.getRoot();
    }

    @Override
    public void onCheckedChanged(final CompoundButton buttonView, final boolean isChecked) {
        if (buttonView.getId() == R.id.skipping_is_enabled_switch) {
            if (sponsorBlockFragmentListener != null) {
                sponsorBlockFragmentListener.onSkippingEnabledChanged(isChecked);
            }
        }
    }

    public void setListener(final SponsorBlockFragmentListener listener) {
        sponsorBlockFragmentListener = listener;
    }

    public void setSponsorBlockMode(@NonNull final SponsorBlockMode mode) {
        currentSponsorBlockMode = mode;

        if (binding == null) {
            return;
        }

        binding.skippingIsEnabledSwitch.setOnCheckedChangeListener(null);
        binding.skippingIsEnabledSwitch.setChecked(mode == SponsorBlockMode.ENABLED);
        binding.skippingIsEnabledSwitch.setOnCheckedChangeListener(this);
    }

    public void setCurrentProgress(final int progress) {
        currentProgress = progress;
    }

    @SuppressLint("SetTextI18n")
    public void clearPendingSegment() {
        markedStartTime = null;
        markedEndTime = null;

        binding.sponsorBlockControlsSegmentStart.setText("00:00:00");
        binding.sponsorBlockControlsSegmentEnd.setText("00:00:00");

        if (sponsorBlockFragmentListener != null) {
            sponsorBlockFragmentListener.onRequestClearPendingSegment();
        }
    }

    public void refreshSponsorBlockSegments() {
        if (segmentListAdapter == null) {
            return;
        }

        segmentListAdapter.setItems(streamInfo.getSponsorBlockSegments());
        segmentListAdapter.notifyDataSetChanged();
    }

    private void doMarkPendingSegment(final boolean isStart) {
        if (currentProgress < 0) {
            return;
        }

        if (isStart) {
            if (markedEndTime != null && currentProgress > markedEndTime) {
                Toast.makeText(getContext(),
                        getString(R.string.sponsor_block_invalid_start_toast),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            markedStartTime = currentProgress;
        } else {
            if (markedStartTime != null && currentProgress < markedStartTime) {
                Toast.makeText(getContext(),
                        getString(R.string.sponsor_block_invalid_end_toast),
                        Toast.LENGTH_SHORT).show();
                return;
            }
            markedEndTime = currentProgress;
        }

        if (markedStartTime != null) {
            binding.sponsorBlockControlsSegmentStart.setText(
                    millisecondsToString(markedStartTime));
        }

        if (markedEndTime != null) {
            binding.sponsorBlockControlsSegmentEnd.setText(
                    millisecondsToString(markedEndTime));
        }

        if (markedStartTime != null && markedEndTime != null) {
            if (sponsorBlockFragmentListener != null) {
                sponsorBlockFragmentListener.onRequestNewPendingSegment(
                        markedStartTime, markedEndTime);
            }
        }

        final String message = isStart
                ? getString(R.string.sponsor_block_marked_start_toast)
                : getString(R.string.sponsor_block_marked_end_toast);
        Toast.makeText(getContext(),
                message,
                Toast.LENGTH_SHORT).show();
    }

    private void showTimeInputDialog(final boolean isStart) {
        final Context context = requireContext();
        final Integer existing = isStart ? markedStartTime : markedEndTime;
        final EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setHint(R.string.sponsor_block_time_input_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        final int initial = existing != null ? existing : Math.max(currentProgress, 0);
        input.setText(millisecondsToString(initial));
        input.selectAll();

        final AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(isStart ? R.string.sponsor_block_enter_start_time
                        : R.string.sponsor_block_enter_end_time)
                .setView(input)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, null)
                .create();
        dialog.setOnShowListener(d ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                    final Integer millis = parseTimeToMillis(input.getText().toString());
                    if (millis == null) {
                        Toast.makeText(context, R.string.sponsor_block_invalid_time_toast,
                                Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (applyMarkedTime(isStart, millis)) {
                        dialog.dismiss();
                    }
                }));
        dialog.show();
    }

    @Nullable
    private static Integer parseTimeToMillis(final String text) {
        final String[] parts = text.trim().split(":", -1);
        if (parts.length < 1 || parts.length > 3) {
            return null;
        }
        try {
            double seconds = 0;
            for (int i = 0; i < parts.length; i++) {
                final String part = parts[i].trim();
                if (part.isEmpty() || part.startsWith("-") || part.startsWith("+")) {
                    return null;
                }
                final boolean last = i == parts.length - 1;
                if (!last && !part.matches("\\d+")) {
                    return null;
                }
                seconds = seconds * 60 + Double.parseDouble(part);
            }
            final double millis = seconds * 1000;
            if (Double.isNaN(millis) || millis > Integer.MAX_VALUE) {
                return null;
            }
            return (int) Math.round(millis);
        } catch (final NumberFormatException e) {
            return null;
        }
    }

    /** Applies a manually entered time; returns false if it was rejected. */
    private boolean applyMarkedTime(final boolean isStart, final int millis) {
        if (isStart) {
            if (markedEndTime != null && millis > markedEndTime) {
                Toast.makeText(getContext(), R.string.sponsor_block_invalid_start_toast,
                        Toast.LENGTH_SHORT).show();
                return false;
            }
            markedStartTime = millis;
        } else {
            if (markedStartTime != null && millis < markedStartTime) {
                Toast.makeText(getContext(), R.string.sponsor_block_invalid_end_toast,
                        Toast.LENGTH_SHORT).show();
                return false;
            }
            markedEndTime = millis;
        }
        updatePendingSegmentUI();
        if (markedStartTime != null && markedEndTime != null
                && sponsorBlockFragmentListener != null) {
            sponsorBlockFragmentListener.onRequestNewPendingSegment(
                    markedStartTime, markedEndTime);
        }
        return true;
    }

    @SuppressLint("SetTextI18n")
    private void doClearPendingSegment() {
        new AlertDialog
                .Builder(requireContext())
                .setMessage(R.string.sponsor_block_clear_marked_segment_prompt)
                .setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss())
                .setPositiveButton(R.string.yes, (dialog, which) -> {
                    clearPendingSegment();
                    dialog.dismiss();
                })
                .show();
    }

    private void doPendingSegmentSeek(final boolean isStart) {
        if (isStart && markedStartTime != null) {
            onSkipToTimestampRequested((long) markedStartTime);
        } else if (markedEndTime != null) {
            onSkipToTimestampRequested((long) markedEndTime);
        }
    }

    private void doSubmitPendingSegment() {
        final Context context = requireContext();

        if (markedStartTime == null || markedEndTime == null) {
            Toast.makeText(context,
                    getString(R.string.sponsor_block_missing_times_toast),
                    Toast.LENGTH_SHORT).show();
            return;
        }

        final AlertDialog.Builder builder = new AlertDialog.Builder(context);
        builder.setTitle(R.string.sponsor_block_select_a_category);
        builder.setNegativeButton(R.string.cancel, (dialog, which) -> dialog.dismiss());
        builder.setItems(new String[]{
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.SPONSOR),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.INTRO),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.OUTRO),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.INTERACTION),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.HIGHLIGHT),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.SELF_PROMO),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.NON_MUSIC),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.PREVIEW),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.FILLER),
                SponsorBlockHelper.convertCategoryToFriendlyName(
                        context, SponsorBlockCategory.HOOK)
        }, (dialog, which) -> {
            final SponsorBlockCategory category = SponsorBlockCategory.values()[which];
            final SponsorBlockAction action = category == SponsorBlockCategory.HIGHLIGHT
                    ? SponsorBlockAction.POI
                    : SponsorBlockAction.SKIP;
            final SponsorBlockSegment newSegment =
                    new SponsorBlockSegment(
                            "", markedStartTime, markedEndTime, category, action, -1);
            if (sponsorBlockFragmentListener != null) {
                sponsorBlockFragmentListener.onRequestSubmitPendingSegment(newSegment);
            }
            dialog.dismiss();
        });
        builder.show();
    }

    @Override
    public void onSkipToTimestampRequested(final long positionMillis) {
        if (sponsorBlockFragmentListener != null) {
            sponsorBlockFragmentListener.onSeekToRequested(positionMillis);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (markedStartTime != null) {
            outState.putInt("markedStartTime", markedStartTime);
        }
        if (markedEndTime != null) {
            outState.putInt("markedEndTime", markedEndTime);
        }
    }

    @Override
    public void onViewStateRestored(@Nullable Bundle savedInstanceState) {
        super.onViewStateRestored(savedInstanceState);
        if (savedInstanceState != null) {
            if (savedInstanceState.containsKey("markedStartTime")) {
                markedStartTime = savedInstanceState.getInt("markedStartTime");
            }
            if (savedInstanceState.containsKey("markedEndTime")) {
                markedEndTime = savedInstanceState.getInt("markedEndTime");
            }
        }
        refreshSponsorBlockSegments();
        updatePendingSegmentUI();
    }

    private void updatePendingSegmentUI() {
        if (markedStartTime != null) {
            binding.sponsorBlockControlsSegmentStart.setText(millisecondsToString(markedStartTime));
        }
        if (markedEndTime != null) {
            binding.sponsorBlockControlsSegmentEnd.setText(millisecondsToString(markedEndTime));
        }
    }
}
