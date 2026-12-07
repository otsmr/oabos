package de.oabos.app

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal const val UPDATE_REPOSITORY = "otsmr/oabos"
internal const val UPDATE_MANIFEST = "oabos-update.json"
internal const val MAX_UPDATE_BYTES = 512L * 1024 * 1024

internal data class ApkIdentity(val packageName: String, val versionCode: Long, val versionName: String, val signers: Set<String>)

internal fun validateUpdateIdentity(update: AppUpdate, installed: ApkIdentity, archive: ApkIdentity) {
    require(archive.packageName == installed.packageName) { "The downloaded APK belongs to another app." }
    require(archive.versionCode == update.versionCode && archive.versionName == update.versionName && archive.versionCode > installed.versionCode) {
        "The APK version is incorrect or is not newer than the installed app."
    }
    require(installed.signers.isNotEmpty() && archive.signers == installed.signers) {
        "The update uses a different signing key. Install a release build with the original OAbos signing key first."
    }
}

internal data class AppUpdate(
    val versionCode: Long,
    val versionName: String,
    val asset: String,
    val url: String,
    val sha256: String,
    val size: Long,
) {
    fun json() = JSONObject().put("versionCode", versionCode).put("versionName", versionName)
        .put("asset", asset).put("url", url).put("sha256", sha256).put("size", size)

    companion object {
        fun read(value: JSONObject) = AppUpdate(value.getLong("versionCode"), value.getString("versionName"),
            value.getString("asset"), value.getString("url"), value.getString("sha256"), value.getLong("size"))
    }
}

internal fun releaseAssetUrl(url: String, tag: String, name: String): String {
    val parsed = url.toHttpUrlOrNull() ?: throw IOException("GitHub returned an invalid download URL.")
    require(parsed.isHttps && parsed.host == "github.com" && parsed.port == 443 &&
        parsed.username.isEmpty() && parsed.password.isEmpty() && parsed.query == null && parsed.fragment == null &&
        parsed.pathSegments == listOf("otsmr", "oabos", "releases", "download", tag, name)) {
        "The update must come from $UPDATE_REPOSITORY on GitHub."
    }
    return parsed.toString()
}

internal fun selectAppUpdate(
    release: JSONObject, manifest: JSONObject, installedVersion: Long, television: Boolean,
    supportedAbis: List<String>, sdk: Int,
): AppUpdate? {
    require(!release.optBoolean("draft") && !release.optBoolean("prerelease")) { "Only stable releases can be installed." }
    require(manifest.optInt("schema") == 1) { "Unsupported update manifest." }
    val version = manifest.getLong("versionCode")
    val name = manifest.getString("versionName")
    require(version in 1..Int.MAX_VALUE.toLong() && Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(name)) { "Invalid release version." }
    val tag = release.getString("tag_name")
    require(tag == "v$name") { "The release tag does not match the APK version." }
    if (version <= installedVersion) return null
    require(sdk >= manifest.getInt("minSdk")) { "This update requires a newer Android version." }
    val desired = if (!television && "arm64-v8a" in supportedAbis) "oabos-arm64-v8a-release.apk" else "oabos-tv-release.apk"
    val apk = manifest.getJSONArray("apks").objects().singleOrNull { it.text("name") == desired }
        ?: throw IOException("The release does not contain a compatible APK.")
    require(apk.getJSONArray("abis").strings().any { it in supportedAbis }) { "This update does not support this device." }
    val asset = release.getJSONArray("assets").objects().singleOrNull { it.text("name") == desired }
        ?: throw IOException("The release APK has not been published yet.")
    val size = apk.getLong("size")
    val digest = apk.getString("sha256").lowercase()
    require(size in 1..MAX_UPDATE_BYTES && size == asset.getLong("size") && Regex("[a-f0-9]{64}").matches(digest)) {
        "The release has invalid APK verification information."
    }
    asset.text("digest").takeIf { it.isNotBlank() }?.let {
        require(it == "sha256:$digest") { "The release APK checksum does not match its manifest." }
    }
    return AppUpdate(version, name, desired, releaseAssetUrl(asset.getString("browser_download_url"), tag, desired), digest, size)
}
