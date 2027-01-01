package org.schabi.newpipe.util.selection;

import android.app.Activity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.MenuRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;

import org.schabi.newpipe.R;
import org.schabi.newpipe.info_list.dialog.StreamAction;
import org.schabi.newpipe.info_list.dialog.StreamActionContext;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Toolbar shown on top of the main toolbar while a list is in selection mode.
 * <p>
 * The view lives in the activity layout and is shared by all fragments, so a fragment should
 * bind it when it becomes the visible page ({@code onResume}) and {@link #release()} it when it
 * stops being visible ({@code onPause}).
 * </p>
 */
public final class SelectionToolbar {

    public interface OnActionListener {
        /** @return true if the action was handled */
        boolean onSelectionAction(@NonNull MenuItem item);
    }

    /** The toolbar currently owned by the visible page, used to route the back press. */
    @Nullable
    private static SelectionToolbar current;

    private final Toolbar toolbar;
    private final SelectionController<?> controller;
    @Nullable private final Supplier<StreamActionContext> streams;
    private final Map<StreamAction, MenuItem> streamItems = new EnumMap<>(StreamAction.class);

    private SelectionToolbar(@NonNull final Toolbar toolbar,
                             @MenuRes final int menuRes,
                             @NonNull final SelectionController<?> controller,
                             @Nullable final Supplier<StreamActionContext> streams,
                             @NonNull final OnActionListener actionListener) {
        this.toolbar = toolbar;
        this.controller = controller;
        this.streams = streams;
        toolbar.getMenu().clear();
        toolbar.inflateMenu(menuRes);
        if (streams != null) {
            final Menu menu = toolbar.getMenu();
            for (final StreamAction action : StreamAction.values()) {
                final MenuItem item = menu.add(Menu.NONE, View.generateViewId(),
                        action.getToolbarOrder(), action.getTitle());
                if (action.getIcon() != 0) {
                    item.setIcon(action.getIcon());
                    item.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                }
                item.setOnMenuItemClickListener(clicked -> {
                    if (controller.isActive() && action.execute(streams.get())) {
                        controller.exit();
                    }
                    return true;
                });
                streamItems.put(action, item);
            }
        }
        toolbar.setNavigationOnClickListener(v -> controller.exit());
        toolbar.setOnMenuItemClickListener(actionListener::onSelectionAction);
    }

    /** @return null if the activity has no selection toolbar */
    @Nullable
    public static SelectionToolbar bind(@Nullable final Activity activity,
                                        @MenuRes final int menuRes,
                                        @NonNull final SelectionController<?> controller,
                                        @Nullable final Supplier<StreamActionContext> streams,
                                        @NonNull final OnActionListener actionListener) {
        if (activity == null) {
            return null;
        }
        final Toolbar toolbar = activity.findViewById(R.id.selection_toolbar);
        if (toolbar == null) {
            return null;
        }
        final SelectionToolbar selectionToolbar =
                new SelectionToolbar(toolbar, menuRes, controller, streams, actionListener);
        selectionToolbar.update(controller);
        current = selectionToolbar;
        return selectionToolbar;
    }

    /**
     * Exits the selection mode of the visible page, if any.
     *
     * @return true if the back press has been consumed
     */
    public static boolean onBackPressed() {
        if (current != null && current.controller.isActive()) {
            current.controller.exit();
            return true;
        }
        return false;
    }

    /** Syncs visibility, title and action availability with the controller state. */
    public void update(@NonNull final SelectionController<?> controller) {
        if (!controller.isActive()) {
            toolbar.setVisibility(View.GONE);
            setMainToolbarFocusable(true);
            return;
        }
        final boolean wasHidden = toolbar.getVisibility() != View.VISIBLE;
        toolbar.setVisibility(View.VISIBLE);
        // the main toolbar stays below this one, don't let the TV focus reach it
        setMainToolbarFocusable(false);
        final int count = controller.getSelectedCount();
        toolbar.setTitle(toolbar.getResources()
                .getString(R.string.selection_count, count));
        for (int i = 0; i < toolbar.getMenu().size(); i++) {
            final MenuItem item = toolbar.getMenu().getItem(i);
            // Select all / invert are always usable; the rest needs at least one item
            final int id = item.getItemId();
            if (id == R.id.action_selection_select_range) {
                item.setEnabled(count >= 2);
            } else {
                item.setEnabled(count > 0
                        || id == R.id.action_selection_select_all
                        || id == R.id.action_selection_invert);
            }
        }
        if (streams != null) {
            final StreamActionContext target = streams.get();
            streamItems.forEach((action, item) -> item.setVisible(action.isVisible(target)));
        }
        if (wasHidden) {
            toolbar.post(() -> {
                for (int i = 0; i < toolbar.getMenu().size(); i++) {
                    final View view = toolbar.findViewById(toolbar.getMenu().getItem(i).getItemId());
                    if (view != null && view.isEnabled() && view.requestFocus()) {
                        return;
                    }
                }
            });
        }
    }

    private void setMainToolbarFocusable(final boolean focusable) {
        final View main = toolbar.getRootView().findViewById(R.id.toolbar_layout);
        if (main instanceof ViewGroup) {
            ((ViewGroup) main).setDescendantFocusability(focusable
                    ? ViewGroup.FOCUS_AFTER_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
    }

    /** Hides the toolbar and detaches it from the owner; selection state is kept. */
    public void release() {
        if (current == this) {
            current = null;
        }
        toolbar.setVisibility(View.GONE);
        setMainToolbarFocusable(true);
        toolbar.setNavigationOnClickListener(null);
        toolbar.setOnMenuItemClickListener(null);
        toolbar.getMenu().clear();
    }
}
