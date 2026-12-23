package org.schabi.newpipe.local.subscription.item

import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.appcompat.widget.SearchView
import com.xwray.groupie.viewbinding.BindableItem
import com.xwray.groupie.viewbinding.GroupieViewHolder
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.FeedImportExportGroupBinding
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.ktx.animateRotation
import org.schabi.newpipe.util.ServiceHelper
import org.schabi.newpipe.util.ThemeHelper
import org.schabi.newpipe.views.CollapsibleView

class FeedImportExportItem(
    val onImportPreviousSelected: () -> Unit,
    val onImportFromServiceSelected: (Int) -> Unit,
    val onExportSelected: () -> Unit,
    var isExpanded: Boolean = false,
    private val searchListener: (String) -> Unit
) : BindableItem<FeedImportExportGroupBinding>() {

    private var currentQuery = ""
    private var subscriptionCount: Int? = null
    private var filteredCount: Int? = null

    companion object {
        const val REFRESH_EXPANDED_STATUS = 123
        const val PAYLOAD_UPDATE_SEARCH = "update_search"
        private const val PAYLOAD_UPDATE_COUNT = "update_count"
    }

    override fun bind(viewBinding: FeedImportExportGroupBinding, position: Int, payloads: MutableList<Any>) {
        if (payloads.contains(PAYLOAD_UPDATE_COUNT)) {
            bindSubscriptionTitle(viewBinding)
            if (payloads.all { it == PAYLOAD_UPDATE_COUNT }) return
        }
        if (payloads.contains(REFRESH_EXPANDED_STATUS)) {
            viewBinding.importExportOptions.apply { if (isExpanded) expand() else collapse() }
            return
        }

        // Get reference to the search view we'll add to the layout
        val searchView = viewBinding.subscriptionSearch

        // Clear any previous listeners to avoid duplicates
        searchView.setOnQueryTextListener(null)

        // Set the search view text to match the current filter state
        if (searchView.query.toString() != currentQuery) {
            searchView.setQuery(currentQuery, false)
        }

        // Set new listener
        searchView.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean = true

            override fun onQueryTextChange(newText: String?): Boolean {
                val query = newText ?: ""
                currentQuery = query
                searchListener(query)
                return true
            }
        })


        super.bind(viewBinding, position, payloads)
    }

    // Method to update the search query from outside
    fun updateSearchQuery(query: String) {
        currentQuery = query
        // Force a refresh of the view
        notifyChanged(PAYLOAD_UPDATE_SEARCH)
    }


    fun updateSubscriptionCount(count: Int, matches: Int? = null) {
        if (subscriptionCount == count && filteredCount == matches) return
        subscriptionCount = count
        filteredCount = matches
        notifyChanged(PAYLOAD_UPDATE_COUNT)
    }

    private fun bindSubscriptionTitle(viewBinding: FeedImportExportGroupBinding) {
        val context = viewBinding.root.context
        val title = context.getString(R.string.tab_subscriptions)
        viewBinding.subscriptionTitle.text = subscriptionCount?.let {
            val matches = filteredCount
            if (matches == null) {
                context.getString(R.string.subscription_title_with_count, title, it)
            } else {
                context.getString(R.string.subscription_title_with_search_count, title, matches, it)
            }
        } ?: title
    }

    override fun getLayout(): Int = R.layout.feed_import_export_group

    override fun bind(viewBinding: FeedImportExportGroupBinding, position: Int) {
        bindSubscriptionTitle(viewBinding)
        if (viewBinding.importFromOptions.childCount == 0) setupImportFromItems(viewBinding.importFromOptions)
        if (viewBinding.exportToOptions.childCount == 0) setupExportToItems(viewBinding.exportToOptions)

        expandIconListener?.let { viewBinding.importExportOptions.removeListener(it) }
        expandIconListener = CollapsibleView.StateListener { newState ->
            viewBinding.importExportExpandIcon.animateRotation(
                250, if (newState == CollapsibleView.COLLAPSED) 0 else 180
            )
        }

        viewBinding.importExportOptions.currentState = if (isExpanded) CollapsibleView.EXPANDED else CollapsibleView.COLLAPSED
        viewBinding.importExportExpandIcon.rotation = if (isExpanded) 180F else 0F
        viewBinding.importExportOptions.ready()

        viewBinding.importExportOptions.addListener(expandIconListener)
        viewBinding.importExport.setOnClickListener {
            viewBinding.importExportOptions.switchState()
            isExpanded = viewBinding.importExportOptions.currentState == CollapsibleView.EXPANDED
        }
    }

    override fun unbind(viewHolder: GroupieViewHolder<FeedImportExportGroupBinding>) {
        super.unbind(viewHolder)
        expandIconListener?.let { viewHolder.binding.importExportOptions.removeListener(it) }
        expandIconListener = null
    }

    override fun initializeViewBinding(view: View) = FeedImportExportGroupBinding.bind(view)

    private var expandIconListener: CollapsibleView.StateListener? = null

    private fun addItemView(title: String, @DrawableRes icon: Int, container: ViewGroup): View =
        addItemView(title, AppCompatResources.getDrawable(container.context, icon), container)

    private fun addItemView(title: String, icon: Drawable?, container: ViewGroup): View {
        val itemRoot = View.inflate(container.context, R.layout.subscription_import_export_item, null)
        val titleView = itemRoot.findViewById<TextView>(android.R.id.text1)
        val iconView = itemRoot.findViewById<ImageView>(android.R.id.icon1)

        titleView.text = title
        iconView.setImageDrawable(icon)

        container.addView(itemRoot)
        return itemRoot
    }

    private fun setupImportFromItems(listHolder: ViewGroup) {
        val previousBackupItem = addItemView(
            listHolder.context.getString(R.string.previous_export),
            R.drawable.ic_backup, listHolder
        )
        previousBackupItem.setOnClickListener { onImportPreviousSelected() }

        val iconColor = if (ThemeHelper.isLightThemeSelected(listHolder.context)) Color.BLACK else Color.WHITE
        // every service, including plugins, whose subscription extractor supports a source
        for (service in NewPipe.getServices()) {
            val subscriptionExtractor = runCatching { service.subscriptionExtractor }.getOrNull()
                ?: continue
            if (subscriptionExtractor.supportedSources.isEmpty()) continue

            val itemView = addItemView(
                service.serviceInfo.name, ServiceHelper.getIconDrawable(listHolder.context, service.serviceId),
                listHolder
            )
            val iconView = itemView.findViewById<ImageView>(android.R.id.icon1)
            iconView.setColorFilter(iconColor, PorterDuff.Mode.SRC_IN)

            itemView.setOnClickListener { onImportFromServiceSelected(service.serviceId) }
        }
    }

    private fun setupExportToItems(listHolder: ViewGroup) {
        val previousBackupItem = addItemView(
            listHolder.context.getString(R.string.file),
            R.drawable.ic_save, listHolder
        )
        previousBackupItem.setOnClickListener { onExportSelected() }
    }
}
