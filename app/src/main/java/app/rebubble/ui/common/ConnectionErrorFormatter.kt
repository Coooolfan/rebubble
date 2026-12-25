package app.rebubble.ui.common

import android.content.Context
import app.rebubble.R
import app.rebubble.data.remote.api.ApiException
import app.rebubble.data.remote.api.AuthError
import app.rebubble.data.repo.InvalidServerConfigException
import kotlinx.serialization.SerializationException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Maps connection failures to user-facing messages without collapsing distinct causes together. */
object ConnectionErrorFormatter {
    private val guidQueryPattern = Regex("([?&]guid=)[^&\\s]+")

    fun describe(context: Context, failure: Throwable): String = when (failure) {
        is AuthError -> context.getString(R.string.onboarding_password_rejected)
        is ApiException -> context.getString(
            R.string.connection_server_error_format,
            failure.status,
            failure.errorMessage?.takeIf { it.isNotBlank() }
                ?: failure.errorType?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.connection_unknown_error_detail),
        )
        is SerializationException -> withDetails(
            context.getString(R.string.connection_protocol_error),
            context,
            failure,
        )
        is InvalidServerConfigException -> context.getString(R.string.connection_invalid_config)
        is UnknownHostException -> context.getString(R.string.connection_unknown_host)
        is ConnectException -> context.getString(R.string.connection_refused)
        is SocketTimeoutException -> context.getString(R.string.connection_timeout)
        is SSLException -> context.getString(
            R.string.connection_tls_error_format,
            detailFor(failure),
        )
        is IOException -> withDetails(
            context.getString(R.string.onboarding_unreachable),
            context,
            failure,
        )
        else -> context.getString(
            R.string.connection_unexpected_error_format,
            detailFor(failure),
        )
    }

    private fun withDetails(message: String, context: Context, failure: Throwable): String =
        message + "\n" + context.getString(R.string.connection_error_detail_format, detailFor(failure))

    private fun detailFor(failure: Throwable): String {
        val raw = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        val redacted = guidQueryPattern.replace(raw) { match -> match.groupValues[1] + "…" }
        return redacted.lineSequence().firstOrNull().orEmpty().take(180)
    }
}
