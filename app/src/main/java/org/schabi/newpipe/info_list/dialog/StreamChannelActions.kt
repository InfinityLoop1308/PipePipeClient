package org.schabi.newpipe.info_list.dialog

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import androidx.preference.PreferenceManager
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers
import io.reactivex.rxjava3.core.Observable
import io.reactivex.rxjava3.core.Single
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.disposables.Disposable
import io.reactivex.rxjava3.schedulers.Schedulers
import org.schabi.newpipe.R
import org.schabi.newpipe.database.subscription.SubscriptionEntity
import org.schabi.newpipe.error.ErrorInfo
import org.schabi.newpipe.error.ErrorUtil
import org.schabi.newpipe.error.UserAction
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.utils.ServiceScopedId
import org.schabi.newpipe.local.subscription.SubscriptionManager
import org.schabi.newpipe.util.ExtractorHelper
import org.schabi.newpipe.util.ServiceHelper

object StreamChannelActions {
    @JvmStatic
    fun confirmBlock(context: Context, items: List<StreamInfoItem>) {
        val ids = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        val channels = mutableListOf<String>()
        for (item in items) {
            val id = ServiceScopedId.of(item.serviceId, item.uploaderId)
            val name = item.uploaderName.orEmpty()
            if (id != null) {
                if (ids.add(id)) channels.add(name.ifBlank { id })
            } else if (name.isNotBlank() && names.add(name)) {
                channels.add(name)
            }
        }
        if (channels.isEmpty()) {
            Toast.makeText(context, R.string.ui_operation_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val app = context.applicationContext
        AlertDialog.Builder(context)
            .setMessage(context.getString(R.string.add_to_filter_list_confirm, channels.joinToString(", ")))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val prefs = PreferenceManager.getDefaultSharedPreferences(app)
                val editor = prefs.edit()
                fun addFilters(key: Int, values: Set<String>) {
                    if (values.isEmpty()) return
                    val filterKey = app.getString(key) + "_set"
                    editor.putStringSet(filterKey, prefs.getStringSet(filterKey, null).orEmpty() + values)
                }
                addFilters(R.string.filter_by_channel_id_key, ids)
                addFilters(R.string.filter_by_channel_key, names)
                editor.apply()
                ServiceHelper.initServices(app)
                Toast.makeText(app, R.string.recaptcha_done_button, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun confirmSubscribe(context: Context, items: List<StreamInfoItem>, disposables: CompositeDisposable) {
        val app = context.applicationContext
        if (items.size == 1) {
            disposables.add(subscribe(app, items))
            return
        }
        AlertDialog.Builder(context)
            .setMessage(R.string.subscribe_selected_channels_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ -> disposables.add(subscribe(app, items)) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @JvmStatic
    fun subscribe(app: Context, items: List<StreamInfoItem>): Disposable {
        val manager = SubscriptionManager(app)
        val seen = mutableSetOf<Pair<Int, String>>()
        val failures = mutableListOf<Throwable>()
        return Observable.fromIterable(items)
            .distinct { it.serviceId to it.url }
            .concatMapSingle { item ->
                Single.fromCallable {
                    val serviceId = item.serviceId
                    val url = item.uploaderUrl?.takeIf { it.isNotBlank() }
                        ?: ExtractorHelper.getStreamInfo(serviceId, item.url, false).blockingGet().uploaderUrl
                    require(!url.isNullOrBlank()) { "No channel for ${item.url}" }
                    if (!seen.add(serviceId to url)) return@fromCallable false
                    val subscriptions = manager.subscriptionTable()
                    if (subscriptions.getSubscription(serviceId, url).blockingGet() != null) {
                        return@fromCallable false
                    }
                    val info = ExtractorHelper.getChannelInfo(serviceId, url, false).blockingGet()
                    if (info.url != url && subscriptions.getSubscription(info.serviceId, info.url)
                            .blockingGet() != null) {
                        return@fromCallable false
                    }
                    manager.insertSubscription(SubscriptionEntity.from(info), info)
                    true
                }.onErrorReturn {
                    failures.add(it)
                    false
                }
            }
            .filter { it }
            .count()
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe({ added ->
                if (failures.isNotEmpty()) {
                    ErrorUtil.createNotification(app, ErrorInfo(failures, UserAction.SUBSCRIPTION_CHANGE,
                        "Subscribing to selected channels"))
                }
                val message = when {
                    failures.isNotEmpty() -> app.getString(
                        R.string.subscribe_selected_channels_result, added, failures.size
                    )
                    added == 0L -> app.getString(R.string.already_subscribed)
                    else -> app.getString(R.string.subscribed_button_title)
                }
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            }, { error ->
                ErrorUtil.createNotification(app, ErrorInfo(error, UserAction.SUBSCRIPTION_CHANGE,
                    "Subscribing to selected channels"))
            })
    }
}
