package org.schabi.newpipe.local.subscription.item

import android.view.View
import com.xwray.groupie.viewbinding.BindableItem
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.ListEmptyViewBinding

class EmptyPlaceholderItem : BindableItem<ListEmptyViewBinding>() {
    override fun getLayout(): Int = R.layout.list_empty_view
    private var searching = false

    fun updateSearchState(active: Boolean) {
        if (searching == active) return
        searching = active
        notifyChanged()
    }

    override fun bind(viewBinding: ListEmptyViewBinding, position: Int) {
        viewBinding.emptyMessage.setText(
            if (searching) R.string.search_no_results else R.string.empty_subscription_feed_subtitle
        )
    }
    override fun getSpanSize(spanCount: Int, position: Int): Int = spanCount
    override fun initializeViewBinding(view: View) = ListEmptyViewBinding.bind(view)
}
