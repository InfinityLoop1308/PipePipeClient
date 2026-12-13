package org.schabi.newpipe.error

import android.content.Context
import android.os.Parcelable
import androidx.annotation.StringRes
import kotlinx.parcelize.Parcelize
import org.schabi.newpipe.extractor.Info
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.ktx.isInterruptedCaused
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.math.min

@Parcelize
class ErrorInfo private constructor(
    val stackTraces: Array<String>,
    val userAction: UserAction,
    val serviceName: String,
    val request: String,
    val presentation: ErrorPresentation,
    val impact: ErrorImpact
) : Parcelable {
    fun getMessage(context: Context): String = presentation.getMessage(context)

    fun asWarning(): ErrorInfo = if (impact != ErrorImpact.ERROR) this else ErrorInfo(
        stackTraces, userAction, serviceName, request, presentation, ErrorImpact.WARNING
    )

    constructor(
        stackTraces: Array<String>,
        userAction: UserAction,
        serviceName: String,
        request: String,
        @StringRes messageStringId: Int
    ) : this(
        stackTraces, userAction, serviceName, request, ErrorPresentation(messageStringId), ErrorImpact.ERROR
    )

    private constructor(
        errors: List<Throwable>,
        userAction: UserAction,
        serviceId: Int?,
        request: String
    ) : this(
        throwableListToStringList(errors), userAction,
        serviceId?.let { getServiceNameFromId(it) } ?: SERVICE_NONE, request,
        ErrorResolver.resolve(errors.firstOrNull(), userAction, serviceId),
        if (errors.firstOrNull()?.isInterruptedCaused == true) ErrorImpact.SILENT else ErrorImpact.ERROR
    )

    // constructors with single throwable
    constructor(throwable: Throwable, userAction: UserAction, request: String) :
        this(listOf(throwable), userAction, null, request)
    constructor(throwable: Throwable, userAction: UserAction, request: String, serviceId: Int) :
        this(listOf(throwable), userAction, serviceId, request)
    constructor(throwable: Throwable, userAction: UserAction, request: String, info: Info?) :
        this(listOf(throwable), userAction, info?.serviceId, request)

    // constructors with list of throwables
    constructor(throwable: List<Throwable>, userAction: UserAction, request: String) :
        this(throwable, userAction, null, request)
    constructor(throwable: List<Throwable>, userAction: UserAction, request: String, serviceId: Int) :
        this(throwable, userAction, serviceId, request)
    constructor(throwable: List<Throwable>, userAction: UserAction, request: String, info: Info?) :
        this(throwable, userAction, info?.serviceId, request)

    companion object {
        const val SERVICE_NONE = "none"

        private fun getStackTrace(throwable: Throwable): String {
            StringWriter().use { stringWriter ->
                PrintWriter(stringWriter, true).use { printWriter ->
                    throwable.printStackTrace(printWriter)
                    return stringWriter.buffer.toString()
                }
            }
        }

        fun throwableToStringList(throwable: Throwable) = arrayOf(getStackTrace(throwable))

        fun throwableListToStringList(throwable: List<Throwable>) =
            Array(min(throwable.size, 20)) { i -> getStackTrace(throwable[i]) }

        private fun getServiceNameFromId(serviceId: Int) = NewPipe.getNameOfService(serviceId) +
                if (serviceId != -1) {
                    " (" + (if (ServiceList.getById(serviceId)?.hasTokens() == true) "Logged in" else "Anonymous") + ")"
                } else {
                    ""
                }
    }
}
