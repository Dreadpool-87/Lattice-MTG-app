package com.example.data.repository

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONException
import org.json.JSONObject

internal class UpdateIndexException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal data class AppRelease(val tag: String, val versionCode: Long, val sha256: String)

private const val RELEASES = "https://github.com/Dreadpool-87/Lattice-MTG-app/releases"

internal enum class AppUpdateChannel(
    val packageName: String,
    val manifestUrl: String,
    val apkName: String
) {
    STABLE("com.aistudio.latticemtg.k7m2px", "$RELEASES/latest/download/android-update.json", "lattice-android.apk"),
    PREVIEW("com.aistudio.latticemtg.k7m2px.test.preview", "$RELEASES/download/android-preview-channel/preview-update.json", "lattice-android-preview.apk");

    fun parseManifest(json: JSONObject): AppRelease {
        if (this == PREVIEW && (json.optString("channel") != "preview" ||
                json.optString("packageName") != packageName)) {
            throw UpdateIndexException("The update index belongs to a different channel or app.")
        }
        return AppRelease(json.getString("tag"), json.getLong("versionCode"), json.getString("sha256"))
            .also(::validateRelease)
    }

    fun validateRelease(release: AppRelease) {
        require(release.tag.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,79}")))
        require(release.versionCode > 0 && release.sha256.matches(Regex("[a-f0-9]{64}")))
        // Stable and Preview can never cross into the other release channel.
        if (this == PREVIEW) {
            require(release.tag == "android-preview-v${release.versionCode}")
        } else {
            require(!release.tag.startsWith("android-preview-"))
        }
    }

    fun newerRelease(release: AppRelease, installedVersion: Long): AppRelease? {
        validateRelease(release)
        return release.takeIf { it.versionCode > installedVersion }
    }

    fun verifyCandidate(
        release: AppRelease,
        installedVersion: Long,
        candidatePackage: String?,
        candidateVersion: Long?,
        installedSigners: Set<String> = emptySet(),
        candidateSigners: Set<String> = emptySet()
    ) {
        if (newerRelease(release, installedVersion) == null) {
            throw IOException("This update is not newer than the installed app.")
        }
        if (candidatePackage != packageName || candidateVersion != release.versionCode) {
            throw IOException("The update does not match this app or release version.")
        }
        if (this == PREVIEW && !previewSignersMatch(installedSigners, candidateSigners)) {
            throw IOException("The Preview update has a different signing certificate.")
        }
    }

    fun releasePageUrl(release: AppRelease): String {
        validateRelease(release)
        return "$RELEASES/tag/${release.tag}"
    }

    fun decodeManifest(text: String): AppRelease = try {
        parseManifest(JSONObject(text))
    } catch (error: JSONException) {
        throw UpdateIndexException("The update index is not valid release JSON.", error)
    } catch (error: IllegalArgumentException) {
        throw UpdateIndexException("The update index contains invalid release metadata.", error)
    }

    fun downloadUrl(release: AppRelease): String {
        validateRelease(release)
        return "$RELEASES/download/${release.tag}/$apkName"
    }

    companion object {
        fun forPackage(packageName: String): AppUpdateChannel? = entries.firstOrNull { it.packageName == packageName }
    }
}

internal fun previewSignersMatch(installed: Set<String>, candidate: Set<String>): Boolean =
    installed.isNotEmpty() && installed == candidate

internal object AppUpdates {
    private const val MAX_APK_BYTES = 128L * 1024 * 1024
    private val client = OkHttpClient.Builder()
        .followSslRedirects(false)
        .callTimeout(3, TimeUnit.MINUTES)
        .build()

    suspend fun latest(context: Context): AppRelease? = withContext(Dispatchers.IO) {
        val channel = AppUpdateChannel.forPackage(context.packageName) ?: return@withContext null
        val request = Request.Builder().url(channel.manifestUrl).apply {
            if (channel == AppUpdateChannel.PREVIEW) cacheControl(CacheControl.FORCE_NETWORK)
        }.build()
        client.newCall(request).execute().use { response ->
            if (response.code == 404 && channel == AppUpdateChannel.STABLE) return@withContext null
            val body = response.body ?: throw IOException("Empty release response.")
            if (!response.isSuccessful) throw UpdateIndexException("Update server returned HTTP ${response.code}.")
            val source = body.source()
            if (source.request(4097)) throw UpdateIndexException("Invalid release information.")
            val release = channel.decodeManifest(source.readUtf8())
            val installed = context.packageManager.getPackageInfo(context.packageName, 0)
            channel.newerRelease(release, versionCode(installed))
        }
    }

    suspend fun download(context: Context, release: AppRelease): File = withContext(Dispatchers.IO) {
        val channel = AppUpdateChannel.forPackage(context.packageName)
            ?: throw IOException("This app has no update channel.")
        val downloadUrl = channel.downloadUrl(release)
        val packageManager = context.packageManager
        val signingFlags = if (channel == AppUpdateChannel.PREVIEW) signingFlags() else 0
        val installed = packageManager.getPackageInfo(context.packageName, signingFlags)
        if (channel.newerRelease(release, versionCode(installed)) == null) {
            throw IOException("This update is not newer than the installed app.")
        }
        val directory = File(context.cacheDir, "app-updates")
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Could not open the update cache.")
        val apk = File(directory, channel.apkName)
        val temporary = File.createTempFile("download-", ".apk", context.cacheDir)
        try {
            val request = Request.Builder().url(downloadUrl).build()
            val digest = MessageDigest.getInstance("SHA-256")
            client.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) throw IOException("Update download is unavailable.")
                if (body.contentLength() > MAX_APK_BYTES) throw IOException("The update file is too large.")
                copyApk(body, temporary, digest)
            }
            val checksum = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            if (checksum != release.sha256) throw IOException("The update checksum does not match.")
            val archive = packageManager.getPackageArchiveInfo(temporary.path, signingFlags)
            channel.verifyCandidate(
                release = release,
                installedVersion = versionCode(installed),
                candidatePackage = archive?.packageName,
                candidateVersion = archive?.let(::versionCode),
                installedSigners = if (channel == AppUpdateChannel.PREVIEW) signerDigests(installed) else emptySet(),
                candidateSigners = if (channel == AppUpdateChannel.PREVIEW) archive?.let(::signerDigests).orEmpty() else emptySet()
            )
            ensureActive()
            if (!temporary.renameTo(apk)) throw IOException("Could not save the update.")
            apk
        } finally {
            temporary.delete()
        }
    }

    private suspend fun copyApk(body: ResponseBody, destination: File, digest: MessageDigest) =
        withContext(Dispatchers.IO) {
            body.byteStream().use { input ->
                destination.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        total += count
                        if (total > MAX_APK_BYTES) throw IOException("The update file is too large.")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
        }

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners.orEmpty()
        } else {
            info.signatures.orEmpty()
        }
        return signatures.map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}
