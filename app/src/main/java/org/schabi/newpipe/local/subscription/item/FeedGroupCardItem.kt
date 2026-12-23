package org.schabi.newpipe.local.subscription.item

import android.view.View
import com.xwray.groupie.viewbinding.BindableItem
import org.schabi.newpipe.R
import org.schabi.newpipe.database.feed.model.FeedGroupEntity
import org.schabi.newpipe.databinding.FeedGroupCardItemBinding
import org.schabi.newpipe.local.subscription.FeedGroupIcon

data class FeedGroupCardItem(
    val groupId: Long = FeedGroupEntity.GROUP_ALL_ID,
    val name: String,
    val icon: FeedGroupIcon,
    val subscriptionCount: Long? = null
) : BindableItem<FeedGroupCardItemBinding>() {
    constructor (feedGroupEntity: FeedGroupEntity) : this(feedGroupEntity.uid, feedGroupEntity.name, feedGroupEntity.icon)

    override fun getId(): Long {
        return when (groupId) {
            FeedGroupEntity.GROUP_ALL_ID -> Long.MIN_VALUE
            else -> groupId
        }
    }

    override fun getLayout(): Int = R.layout.feed_group_card_item

    override fun bind(viewBinding: FeedGroupCardItemBinding, position: Int) {
        viewBinding.title.text = name
        viewBinding.icon.setImageResource(icon.getDrawableRes())
        viewBinding.subscriptionCount.visibility = if (subscriptionCount == null) View.GONE else View.VISIBLE
        viewBinding.subscriptionCount.text = subscriptionCount?.let {
            java.text.NumberFormat.getIntegerInstance().format(it)
        }.orEmpty()
        viewBinding.subscriptionCount.contentDescription = subscriptionCount?.let {
            viewBinding.root.context.getString(R.string.feed_group_subscription_count, it)
        }
    }

    override fun initializeViewBinding(view: View) = FeedGroupCardItemBinding.bind(view)
}
