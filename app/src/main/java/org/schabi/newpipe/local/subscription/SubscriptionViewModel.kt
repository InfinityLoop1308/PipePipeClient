package org.schabi.newpipe.local.subscription

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceManager
import com.xwray.groupie.Group
import io.reactivex.rxjava3.core.Flowable
import io.reactivex.rxjava3.processors.BehaviorProcessor
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.local.feed.FeedDatabaseManager
import org.schabi.newpipe.local.subscription.item.ChannelItem
import org.schabi.newpipe.local.subscription.item.FeedGroupCardItem
import org.schabi.newpipe.util.DEFAULT_THROTTLE_TIMEOUT
import java.util.concurrent.TimeUnit

class SubscriptionViewModel(application: Application) : AndroidViewModel(application) {
    private var feedDatabaseManager: FeedDatabaseManager = FeedDatabaseManager(application)
    private var subscriptionManager = SubscriptionManager(application)

    private val mutableStateLiveData = MutableLiveData<SubscriptionState>()
    private val mutableFeedGroupsLiveData = MutableLiveData<List<Group>>()
    val stateLiveData: LiveData<SubscriptionState> = mutableStateLiveData
    val feedGroupsLiveData: LiveData<List<Group>> = mutableFeedGroupsLiveData

    enum class SortMode {
        NAME_ASC, NAME_DESC, SUBSCRIBERS_DESC, SUBSCRIBERS_ASC, ADDED_DESC, ADDED_ASC
    }

    private val preferences = PreferenceManager.getDefaultSharedPreferences(application)
    private val sortKey = application.getString(R.string.subscription_list_sort_mode_key)
    private val sortModes = BehaviorProcessor.createDefault(
        SortMode.values().firstOrNull { it.name == preferences.getString(sortKey, null) }
            ?: SortMode.NAME_ASC
    )
    val sortMode: SortMode get() = sortModes.value!!

    private val searchQuery = MutableLiveData<String>()
    val filteredSubscriptionsLiveData = MediatorLiveData<List<Group>>()

    init {
        // Setup the filtering logic
        filteredSubscriptionsLiveData.addSource(stateLiveData) { state ->
            if (state is SubscriptionState.LoadedState) {
                applyFilter(state.subscriptions, searchQuery.value)
            }
        }

        filteredSubscriptionsLiveData.addSource(searchQuery) { query ->
            val currentState = stateLiveData.value
            if (currentState is SubscriptionState.LoadedState) {
                applyFilter(currentState.subscriptions, query)
            }
        }
    }

    fun updateSearchQuery(query: String?) {
        searchQuery.value = query
    }

    fun getCurrentSearchQuery(): String {
        return searchQuery.value ?: ""
    }

    fun updateSortMode(mode: SortMode) {
        if (mode == sortMode) return
        preferences.edit().putString(sortKey, mode.name).apply()
        sortModes.onNext(mode)
    }

    // The DAO supplies name order. Stable sorts preserve it for equal and unknown counts.
    private fun sortSubscriptions(items: List<ChannelItem>, mode: SortMode): List<ChannelItem> =
        when (mode) {
            SortMode.NAME_ASC -> items
            SortMode.NAME_DESC -> items.asReversed()
            // Each channel item uses the auto-generated subscription UID as its ID.
            SortMode.ADDED_DESC -> items.sortedByDescending(ChannelItem::getId)
            SortMode.ADDED_ASC -> items.sortedBy(ChannelItem::getId)
            SortMode.SUBSCRIBERS_DESC -> items.sortedByDescending { it.infoItem.subscriberCount.coerceAtLeast(-1L) }
            SortMode.SUBSCRIBERS_ASC -> items.sortedBy {
                it.infoItem.subscriberCount.takeIf { count -> count >= 0 } ?: Long.MAX_VALUE
            }
        }

    private fun applyFilter(subscriptions: List<Group>, query: String?) {
        if (query.isNullOrBlank()) {
            filteredSubscriptionsLiveData.value = subscriptions
            return
        }

        val lowercaseQuery = query.lowercase()
        val filteredList = subscriptions.filter { group ->
            when (group) {
                is ChannelItem -> {
                    group.infoItem.name.lowercase().contains(lowercaseQuery)
                }
                else -> true // Keep other items
            }
        }

        filteredSubscriptionsLiveData.value = filteredList
    }


    private var feedGroupItemsDisposable = feedDatabaseManager.groups()
        .throttleLatest(DEFAULT_THROTTLE_TIMEOUT, TimeUnit.MILLISECONDS)
        .map { it.map(::FeedGroupCardItem) }
        .subscribeOn(Schedulers.io())
        .subscribe(
            { mutableFeedGroupsLiveData.postValue(it) },
            { mutableStateLiveData.postValue(SubscriptionState.ErrorState(it)) }
        )

    private val stateItemsDisposable = Flowable.combineLatest(
        subscriptionManager.subscriptions()
            .throttleLatest(DEFAULT_THROTTLE_TIMEOUT, TimeUnit.MILLISECONDS)
            .map { entities ->
                entities.map { ChannelItem(it.toChannelInfoItem(), it.uid, ChannelItem.ItemVersion.MINI) }
            },
        sortModes
    ) { items, mode -> items to mode }
        .observeOn(Schedulers.computation())
        .map { (items, mode) -> sortSubscriptions(items, mode) }
        .subscribeOn(Schedulers.io())
        .subscribe(
            { mutableStateLiveData.postValue(SubscriptionState.LoadedState(it)) },
            { mutableStateLiveData.postValue(SubscriptionState.ErrorState(it)) }
        )

    override fun onCleared() {
        super.onCleared()
        stateItemsDisposable.dispose()
        feedGroupItemsDisposable.dispose()
    }

    sealed class SubscriptionState {
        data class LoadedState(val subscriptions: List<Group>) : SubscriptionState()
        data class ErrorState(val error: Throwable? = null) : SubscriptionState()
    }
}
