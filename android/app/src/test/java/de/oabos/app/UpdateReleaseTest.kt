package de.oabos.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateReleaseTest {
    private val digest = "ab".repeat(32)
    private val phone = "oabos-arm64-v8a-release.apk"
    private val tv = "oabos-tv-release.apk"
    private fun url(name: String) = "https://github.com/otsmr/oabos/releases/download/v0.3.1/$name"
    private fun release() = JSONObject().put("tag_name", "v0.3.1").put("draft", false).put("prerelease", false)
        .put("assets", JSONArray(listOf(phone, tv).map { name ->
            JSONObject().put("name", name).put("size", 100).put("digest", "sha256:$digest").put("browser_download_url", url(name))
        }))
    private fun manifest() = JSONObject().put("schema", 1).put("versionCode", 19).put("versionName", "0.3.1").put("minSdk", 26)
        .put("apks", JSONArray(listOf(phone, tv).map { name ->
            JSONObject().put("name", name).put("size", 100).put("sha256", digest)
                .put("abis", JSONArray(if (name == phone) listOf("arm64-v8a") else listOf("arm64-v8a", "armeabi-v7a", "x86_64")))
        }))
    private fun rejected(action: () -> Unit) {
        try { action(); fail("Unsafe update was accepted") } catch (_: IllegalArgumentException) { }
    }
    private fun select(release: JSONObject = release(), manifest: JSONObject = manifest(), version: Long = 18,
        television: Boolean = false, abis: List<String> = listOf("arm64-v8a"), sdk: Int = 35) =
        selectAppUpdate(release, manifest, version, television, abis, sdk)

    @Test fun arm64PhoneChoosesTheSmallPhoneApk() {
        val update = requireNotNull(select())
        assertEquals(phone, update.asset)
        assertEquals(url(phone), update.url)
        assertEquals(update, AppUpdate.read(update.json()))
    }
    @Test fun tvAnd32BitPhonesChooseTheUniversalApk() {
        assertEquals(tv, select(television = true)?.asset)
        assertEquals(tv, select(abis = listOf("armeabi-v7a"))?.asset)
        assertEquals(tv, select(abis = listOf("x86_64"))?.asset)
    }
    @Test fun currentOrOlderVersionsAreIgnored() {
        assertNull(select(version = 19))
        assertNull(select(version = 25))
    }
    @Test fun draftsPrereleasesAndMismatchedTagsAreRejected() {
        rejected { select(release = release().put("draft", true)) }
        rejected { select(release = release().put("prerelease", true)) }
        rejected { select(release = release().put("tag_name", "v0.4.0")) }
    }
    @Test fun incompatibleDevicesAndManifestVersionsAreRejected() {
        rejected { select(sdk = 25) }
        rejected { select(abis = listOf("unsupported")) }
        rejected { select(manifest = manifest().put("schema", 2)) }
        rejected { select(manifest = manifest().put("versionCode", -1)) }
    }
    @Test fun missingOrConflictingIntegrityInformationIsRejected() {
        val badDigest = manifest().apply { getJSONArray("apks").getJSONObject(0).put("sha256", "invalid") }
        rejected { select(manifest = badDigest) }
        val changedDigest = release().apply { getJSONArray("assets").getJSONObject(0).put("digest", "sha256:${"00".repeat(32)}") }
        rejected { select(release = changedDigest) }
        val changedSize = release().apply { getJSONArray("assets").getJSONObject(0).put("size", 101) }
        rejected { select(release = changedSize) }
    }
    @Test fun downloadsMustUseTheExactPublicRepositoryAndAsset() {
        listOf("http://github.com/otsmr/oabos/releases/download/v0.3.1/$phone",
            "https://github.com.evil.example/otsmr/oabos/releases/download/v0.3.1/$phone",
            "https://github.com/another/repo/releases/download/v0.3.1/$phone",
            url(phone) + "?token=secret", url(phone) + "#fragment",
            "https://user:password@github.com/otsmr/oabos/releases/download/v0.3.1/$phone").forEach { unsafe ->
                rejected { releaseAssetUrl(unsafe, "v0.3.1", phone) }
            }
    }
    @Test fun apkIdentityMustMatchTheInstalledAppAndRelease() {
        val update = requireNotNull(select())
        val installed = ApkIdentity("de.oabos.app", 18, "0.3.0", setOf("original-key"))
        val archive = installed.copy(versionCode = 19, versionName = "0.3.1")
        validateUpdateIdentity(update, installed, archive)
        rejected { validateUpdateIdentity(update, installed, archive.copy(packageName = "other.app")) }
        rejected { validateUpdateIdentity(update, installed, archive.copy(signers = setOf("other-key"))) }
        rejected { validateUpdateIdentity(update, installed, archive.copy(signers = emptySet())) }
        rejected { validateUpdateIdentity(update, installed, archive.copy(versionName = "0.3.2")) }
        rejected { validateUpdateIdentity(update, installed, archive.copy(versionCode = 20)) }
        rejected { validateUpdateIdentity(update, archive, archive) }
    }
}
