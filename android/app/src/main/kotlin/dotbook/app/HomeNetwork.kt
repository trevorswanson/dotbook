package dotbook.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import dotbook.core.isHomeAddress
import java.net.InetAddress
import java.net.URI

/**
 * From Android 17, an app can't reach a server on the home network until the person allows it. Until then, connections
 * just time out.
 */
object HomeNetwork {
    @SuppressLint("InlinedApi") // Only a name, and only used from Android 17.
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    fun allowed(context: Context) =
        Build.VERSION.SDK_INT < 37 || context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Whether Android is what keeps the app from this server. Looks the name up, so it runs off the main thread. */
    fun blocks(context: Context, address: String): Boolean {
        if (allowed(context)) return false
        val host = runCatching { URI(address).host }.getOrNull()?.trim('[', ']') ?: return false
        if (host.endsWith(".local", ignoreCase = true)) return true
        return runCatching { InetAddress.getAllByName(host).any(::isHomeAddress) }.getOrDefault(false)
    }

    fun openSettings(context: Context) =
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
}
