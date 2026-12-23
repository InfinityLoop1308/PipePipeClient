package org.schabi.newpipe.local.subscription

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.preference.PreferenceManager
import com.xwray.groupie.Group
import io.reactivex.rxjava3.schedulers.Schedulers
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

    enum class SortMode { NAME_ASC, NAME_DESC, SUBSCRIBERS_DESC, SUBSCRIBERS_ASC }

    private val preferences = PreferenceManager.getDefaultSharedPreferences(application)
    var sortMode: SortMode = runCatching {
        SortMode.valueOf(preferences.getString("subscription_list_sort_mode", SortMode.NAME_ASC.name)
            ?: SortMode.NAME_ASC.name)
    }.getOrDefault(SortMode.NAME_ASC)
        private set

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
        sortMode = mode
        preferences.edit().putString("subscription_list_sort_mode", mode.name).apply()
        val state = stateLiveData.value as? SubscriptionState.LoadedState ?: return
        applyFilter(state.subscriptions, searchQuery.value)
    }

    private fun sortSubscriptions(subscriptions: List<Group>): List<Group> {
        val byName = compareBy<Group> { (it as? ChannelItem)?.infoItem?.name?.lowercase().orEmpty() }
        val comparator = when (sortMode) {
            SortMode.NAME_ASC -> byName
            SortMode.NAME_DESC -> byName.reversed()
            SortMode.SUBSCRIBERS_DESC -> compareByDescending<Group> {
                (it as? ChannelItem)?.infoItem?.subscriberCount?.takeIf { count -> count >= 0 } ?: -1L
            }.then(byName)
            SortMode.SUBSCRIBERS_ASC -> compareBy<Group> {
                (it as? ChannelItem)?.infoItem?.subscriberCount?.takeIf { count -> count >= 0 } ?: Long.MAX_VALUE
            }.then(byName)
        }
        // Keep the existing alphabetical order for the default mode.
        return if (sortMode == SortMode.NAME_ASC) subscriptions else subscriptions.sortedWith(comparator)
    }

    private fun applyFilter(subscriptions: List<Group>, query: String?) {
        if (query.isNullOrBlank()) {
            filteredSubscriptionsLiveData.value = sortSubscriptions(subscriptions)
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

        filteredSubscriptionsLiveData.value = sortSubscriptions(filteredList)
    }


    private var feedGroupItemsDisposable = feedDatabaseManager.groups()
        .throttleLatest(DEFAULT_THROTTLE_TIMEOUT, TimeUnit.MILLISECONDS)
        .map { it.map(::FeedGroupCardItem) }
        .subscribeOn(Schedulers.io())
        .subscribe(
            { mutableFeedGroupsLiveData.postValue(it) },
            { mutableStateLiveData.postValue(SubscriptionState.ErrorState(it)) }
        )

    private var stateItemsDisposable = subscriptionManager.subscriptions()
        .throttleLatest(DEFAULT_THROTTLE_TIMEOUT, TimeUnit.MILLISECONDS)
        .map { it.map { entity -> ChannelItem(entity.toChannelInfoItem(), entity.uid, ChannelItem.ItemVersion.MINI) } }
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
