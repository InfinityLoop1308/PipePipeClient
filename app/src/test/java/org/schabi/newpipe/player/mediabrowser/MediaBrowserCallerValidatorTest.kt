package org.schabi.newpipe.player.mediabrowser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaBrowserCallerValidatorTest {

    private fun baseSnapshot(
        packageName: String = "com.example.untrusted",
        uid: Int = 10200,
        ownUid: Int = 10100,
        uidMatchesPackage: Boolean = true,
        isSystemApp: Boolean = false,
        hasMediaContentControl: Boolean = false,
        hasBluetoothPermission: Boolean = false,
        isPlatformSigned: Boolean = false,
        signingCertSha256: String? = "00:11:22:33",
    ) = MediaBrowserCallerValidator.CallerSnapshot(
        packageName = packageName,
        uid = uid,
        ownUid = ownUid,
        uidMatchesPackage = uidMatchesPackage,
        isSystemApp = isSystemApp,
        hasMediaContentControl = hasMediaContentControl,
        hasBluetoothPermission = hasBluetoothPermission,
        isPlatformSigned = isPlatformSigned,
        signingCertSha256 = signingCertSha256,
    )

    @Test
    fun allowsOwnAndSystemUids() {
        assertTrue(MediaBrowserCallerValidator.isAllowedSnapshot(baseSnapshot(uid = 10100, ownUid = 10100)))
        assertTrue(MediaBrowserCallerValidator.isAllowedSnapshot(baseSnapshot(uid = 1000)))
        assertTrue(MediaBrowserCallerValidator.isAllowedSnapshot(baseSnapshot(uid = 0)))
        assertTrue(MediaBrowserCallerValidator.isAllowedSnapshot(baseSnapshot(uid = 1002)))
    }

    @Test
    fun allowsPrivilegedSystemAndVerifiedAndroidAutoCallers() {
        assertTrue(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(hasMediaContentControl = true),
            ),
        )
        assertTrue(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(isPlatformSigned = true),
            ),
        )
        assertTrue(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(isSystemApp = true, hasBluetoothPermission = true),
            ),
        )

        val autoCert = MediaBrowserCallerValidator.VERIFIED_RELEASE_CALLERS
            .getValue("com.google.android.projection.gearhead")
            .first()
        assertTrue(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(
                    packageName = "com.google.android.projection.gearhead",
                    signingCertSha256 = autoCert.uppercase(),
                ),
            ),
        )
    }

    @Test
    fun rejectsUntrustedSpoofedAndUnverifiedThirdPartyCallers() {
        // Plain untrusted 3rd-party app
        assertFalse(MediaBrowserCallerValidator.isAllowedSnapshot(baseSnapshot()))

        // Non-system 3rd-party app holding Bluetooth permission must NOT bypass validation
        assertFalse(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(isSystemApp = false, hasBluetoothPermission = true),
            ),
        )

        // Android Auto package name with wrong certificate fails closed
        assertFalse(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(
                    packageName = "com.google.android.projection.gearhead",
                    signingCertSha256 = "aa:bb:cc:dd",
                ),
            ),
        )

        // Spoofed package name whose UID does not match fails closed even with valid cert/flags
        val autoCert = MediaBrowserCallerValidator.VERIFIED_RELEASE_CALLERS
            .getValue("com.google.android.projection.gearhead")
            .first()
        assertFalse(
            MediaBrowserCallerValidator.isAllowedSnapshot(
                baseSnapshot(
                    packageName = "com.google.android.projection.gearhead",
                    uidMatchesPackage = false,
                    hasMediaContentControl = true,
                    signingCertSha256 = autoCert,
                ),
            ),
        )
    }

    @Test
    fun sha256ColonHexFormatsLowercaseColonSeparatedDigest() {
        assertEquals(
            "e3:b0:c4:42:98:fc:1c:14:9a:fb:f4:c8:99:6f:b9:24:27:ae:41:e4:64:9b:93:4c:a4:95:99:1b:78:52:b8:55",
            MediaBrowserCallerValidator.sha256ColonHex(ByteArray(0)),
        )
    }
}
