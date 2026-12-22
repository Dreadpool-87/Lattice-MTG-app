package com.example

import com.example.data.repository.AppRelease
import com.example.data.repository.AppUpdateChannel
import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateChannelTest {
    private val stable = AppUpdateChannel.STABLE
    private val preview = AppUpdateChannel.PREVIEW
    private val hash = "a".repeat(64)
    private val update = AppRelease("android-preview-v11", 11, hash)
    private val signer = setOf("b".repeat(64))

    private fun manifest(
        tag: String = update.tag,
        code: Long = update.versionCode,
        packageName: String = preview.packageName,
        channel: String = "preview"
    ) = JSONObject()
        .put("tag", tag).put("versionCode", code).put("sha256", hash)
        .put("packageName", packageName).put("channel", channel)

    @Test
    fun channelsUseDistinctFixedReleaseLocations() {
        assertEquals(stable, AppUpdateChannel.forPackage(stable.packageName))
        assertEquals(preview, AppUpdateChannel.forPackage(preview.packageName))
        assertNull(AppUpdateChannel.forPackage(stable.packageName + ".other"))
        assertTrue(stable.manifestUrl.endsWith("/latest/download/android-update.json"))
        assertTrue(preview.manifestUrl.endsWith("/download/android-preview-channel/preview-update.json"))
        assertTrue(preview.downloadUrl(update).endsWith("/android-preview-v11/lattice-android-preview.apk"))
        val official = stable.parseManifest(JSONObject().put("tag", "android-v1.6").put("versionCode", 7).put("sha256", hash))
        assertTrue(stable.downloadUrl(official).endsWith("/android-v1.6/lattice-android.apk"))
        assertThrows(IllegalArgumentException::class.java) { preview.downloadUrl(official) }
        assertThrows(IllegalArgumentException::class.java) { stable.downloadUrl(update) }
    }

    @Test
    fun previewRejectsWrongChannelPackageTagAndChecksum() {
        assertEquals(update, preview.parseManifest(manifest()))
        assertThrows(IOException::class.java) { preview.parseManifest(manifest(channel = "stable")) }
        assertThrows(IOException::class.java) { preview.parseManifest(manifest(packageName = stable.packageName)) }
        assertThrows(IllegalArgumentException::class.java) { preview.parseManifest(manifest(tag = "android-v1.6")) }
        assertThrows(IllegalArgumentException::class.java) { preview.parseManifest(manifest(code = 12)) }
        assertThrows(IllegalArgumentException::class.java) {
            preview.parseManifest(manifest().put("sha256", "invalid"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            preview.parseManifest(manifest(tag = "../android-preview-v11"))
        }
    }

    @Test
    fun previewNeverOffersSameOrOlderVersion() {
        assertEquals(update, preview.newerRelease(update, 10))
        assertNull(preview.newerRelease(update, 11))
        assertNull(preview.newerRelease(update, 12))
    }

    @Test
    fun previewOnlyAcceptsNewerMatchingPackageVersionAndSigners() {
        preview.verifyCandidate(update, 10, preview.packageName, 11L, signer, signer)
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 11, preview.packageName, 11L, signer, signer)
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, stable.packageName, 11L, signer, signer)
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, preview.packageName, 12L, signer, signer)
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, null, null, signer, signer)
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, preview.packageName, 11L, signer, setOf("c".repeat(64)))
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, preview.packageName, 11L, signer, signer + "c".repeat(64))
        }
        assertThrows(IOException::class.java) {
            preview.verifyCandidate(update, 10, preview.packageName, 11L)
        }
    }
}
