package de.oabos.app

import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppUpdateSecurityTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val flags get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Test fun androidReadsRealApkCertificatesAndRejectsSameVersionInstalls() {
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        val file = File(context.applicationInfo.sourceDir)
        val archive = requireNotNull(context.packageManager.getPackageArchiveInfo(file.absolutePath, flags))
        assertTrue(packageSigners(installed).isNotEmpty())
        assertEquals(packageSigners(installed), packageSigners(archive))
        val same = AppUpdate(installed.code(), installed.versionName.orEmpty(), "test.apk", "", "", file.length())
        try { validateUpdateApk(context, file, same); fail("Same-version APK was accepted") }
        catch (expected: IllegalArgumentException) { assertTrue(expected.message.orEmpty().contains("not newer")) }
    }

    @Test fun anotherRealPackageCannotReplaceOabos() {
        val testApk = File(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir)
        val target = AppUpdate(Long.MAX_VALUE, "future", "test.apk", "", "", testApk.length())
        try { validateUpdateApk(context, testApk, target); fail("Another package was accepted") }
        catch (expected: IllegalArgumentException) { assertTrue(expected.message.orEmpty().contains("another app")) }
    }

    @Test fun installerProviderOnlySharesTheUpdateCache() {
        val authority = "${context.packageName}.updates"
        val update = File(context.cacheDir, "updates/provider-test.apk")
        update.parentFile?.mkdirs()
        update.writeText("fixture")
        try {
            val uri = FileProvider.getUriForFile(context, authority, update)
            assertEquals("content", uri.scheme)
            assertEquals(authority, uri.authority)
            assertEquals("fixture", context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
            try {
                FileProvider.getUriForFile(context, authority, File(context.filesDir, "private-account-data"))
                fail("Installer provider exposed private app files")
            } catch (_: IllegalArgumentException) { }
        } finally { update.delete() }
    }
}
