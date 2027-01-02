package org.schabi.newpipe.player.mediabrowser

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.security.MessageDigest
import java.util.Locale

/**
 * Validates callers connecting to [org.schabi.newpipe.player.PlayerServiceForAuto].
 *
 * Allows:
 * - Own UID
 * - System / Root / Bluetooth UIDs and platform-signed packages
 * - Packages holding [Manifest.permission.MEDIA_CONTENT_CONTROL]
 * - System apps holding Bluetooth permissions (AVRCP / car head-unit stacks)
 * - Verified Android Auto / Google Assistant / Wear OS release packages matched by SHA-256
 *   signing certificate digest
 *
 * All other callers fail closed (`false` -> `onGetRoot` returns `null`).
 */
object MediaBrowserCallerValidator {
    private const val ROOT_UID = 0
    private const val BLUETOOTH_UID = 1002
    private const val ANDROID_PLATFORM_PACKAGE = "android"
    private const val PERMISSION_BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
    private const val PERMISSION_BLUETOOTH_PRIVILEGED = "android.permission.BLUETOOTH_PRIVILEGED"

    internal val VERIFIED_RELEASE_CALLERS: Map<String, Set<String>> = mapOf(
        // Android Auto (prod release + rotated prod release key from AOSP UAMP)
        "com.google.android.projection.gearhead" to setOf(
            "fd:b0:0c:43:db:de:8b:51:cb:31:2a:a8:1d:3b:5f:a1:77:13:ad:b9:4b:28:f5:98:d7:7f:8e:b8:9d:ac:ee:df",
            "1c:a8:dc:c0:be:d3:cb:d8:72:d2:cb:79:12:00:c0:29:2c:a9:97:57:68:a8:2d:67:6b:8b:42:4f:b6:5b:52:95",
        ),
        // Wear OS companion (prod release key)
        "com.google.android.wearable.app" to setOf(
            "85:cd:59:73:54:1b:e6:f4:77:d8:47:a0:bc:c6:aa:25:27:68:4b:81:9c:d5:96:85:29:66:4c:b0:71:57:b6:fe",
        ),
        // Google App / Assistant (prod release key)
        "com.google.android.googlequicksearchbox" to setOf(
            "f0:fd:6c:5b:41:0f:25:cb:25:c3:b5:33:46:c8:97:2f:ae:30:f8:ee:74:11:df:91:04:80:ad:6b:2d:60:db:83",
        ),
        // Google Assistant on Android Automotive OS (prod release key)
        "com.google.android.carassistant" to setOf(
            "74:b6:fb:f7:10:e8:d9:0d:44:d3:40:12:58:89:b4:23:06:a6:2c:43:79:d0:e5:a6:62:20:e3:a6:8a:bf:90:e2",
        ),
    )

    internal data class CallerSnapshot(
        val packageName: String,
        val uid: Int,
        val ownUid: Int,
        val uidMatchesPackage: Boolean,
        val isSystemApp: Boolean,
        val hasMediaContentControl: Boolean,
        val hasBluetoothPermission: Boolean,
        val isPlatformSigned: Boolean,
        val signingCertSha256: String?,
    )

    internal fun isAllowedSnapshot(snapshot: CallerSnapshot): Boolean {
        if (snapshot.uid == snapshot.ownUid) {
            return true
        }
        if (snapshot.uid == Process.SYSTEM_UID ||
            snapshot.uid == ROOT_UID ||
            snapshot.uid == BLUETOOTH_UID
        ) {
            return true
        }
        if (snapshot.packageName.isBlank() || !snapshot.uidMatchesPackage) {
            return false
        }
        if (snapshot.isPlatformSigned || snapshot.hasMediaContentControl) {
            return true
        }
        if (snapshot.isSystemApp && snapshot.hasBluetoothPermission) {
            return true
        }
        val expectedCerts = VERIFIED_RELEASE_CALLERS[snapshot.packageName] ?: return false
        val actualCert = snapshot.signingCertSha256?.lowercase(Locale.ROOT) ?: return false
        return actualCert in expectedCerts
    }

    @JvmStatic
    fun isAllowedCaller(context: Context, clientPackageName: String, clientUid: Int): Boolean {
        val ownUid = Process.myUid()
        if (clientUid == ownUid ||
            clientUid == Process.SYSTEM_UID ||
            clientUid == ROOT_UID ||
            clientUid == BLUETOOTH_UID
        ) {
            return true
        }
        if (clientPackageName.isBlank()) {
            return false
        }
        val pm = context.packageManager
        val packagesForUid = runCatching { pm.getPackagesForUid(clientUid) }.getOrNull()
            ?: return false
        if (clientPackageName !in packagesForUid) {
            return false
        }
        val pkgInfo = getPackageInfoWithCerts(pm, clientPackageName) ?: return false
        val appInfo = pkgInfo.applicationInfo ?: return false
        if (appInfo.uid != clientUid) {
            return false
        }
        val isSystemApp = (appInfo.flags and
            (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        val hasMediaContentControl = pm.checkPermission(
            Manifest.permission.MEDIA_CONTENT_CONTROL,
            clientPackageName,
        ) == PackageManager.PERMISSION_GRANTED
        val hasBluetoothPermission = pm.checkPermission(
            Manifest.permission.BLUETOOTH,
            clientPackageName,
        ) == PackageManager.PERMISSION_GRANTED ||
            pm.checkPermission(
                PERMISSION_BLUETOOTH_CONNECT,
                clientPackageName,
            ) == PackageManager.PERMISSION_GRANTED ||
            pm.checkPermission(
                PERMISSION_BLUETOOTH_PRIVILEGED,
                clientPackageName,
            ) == PackageManager.PERMISSION_GRANTED
        val isPlatformSigned = pm.checkSignatures(
            ANDROID_PLATFORM_PACKAGE,
            clientPackageName,
        ) == PackageManager.SIGNATURE_MATCH
        val signingCertSha256 = extractSingleSignerSha256(pkgInfo)

        return isAllowedSnapshot(
            CallerSnapshot(
                packageName = clientPackageName,
                uid = clientUid,
                ownUid = ownUid,
                uidMatchesPackage = true,
                isSystemApp = isSystemApp,
                hasMediaContentControl = hasMediaContentControl,
                hasBluetoothPermission = hasBluetoothPermission,
                isPlatformSigned = isPlatformSigned,
                signingCertSha256 = signingCertSha256,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoWithCerts(pm: PackageManager, packageName: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching { pm.getPackageInfo(packageName, flags) }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun extractSingleSignerSha256(pkgInfo: PackageInfo): String? {
        val certBytes: ByteArray = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) {
                return null
            }
            val signers = signingInfo.apkContentsSigners
            if (signers == null || signers.size != 1) {
                return null
            }
            signers[0].toByteArray()
        } else {
            val sigs = pkgInfo.signatures
            if (sigs == null || sigs.size != 1) {
                return null
            }
            sigs[0].toByteArray()
        }
        return sha256ColonHex(certBytes)
    }

    internal fun sha256ColonHex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString(":") { b -> "%02x".format(Locale.ROOT, b.toInt() and 0xff) }
    }
}
