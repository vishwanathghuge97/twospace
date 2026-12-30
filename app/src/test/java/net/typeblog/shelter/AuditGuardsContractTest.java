package net.typeblog.shelter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Regression guards for the full-audit fixes:
 * - only kill services/process when MainActivity is actually finishing;
 * - auto-pause disable is synced and stops FreezeService / clears pending apps;
 * - the cross-profile documents provider never waits forever and never
 *   dereferences a missing file-shuttle service;
 * - a failed file-shuttle start still answers the waiting provider.
 */
public class AuditGuardsContractTest {
    private static final String JAVA_ROOT = "src/main/java/net/typeblog/shelter/";

    private static String readJava(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(JAVA_ROOT, path)),
                StandardCharsets.UTF_8);
    }

    @Test
    public void mainActivityOnlyCleansUpWhenFinishing() throws Exception {
        String source = readJava("ui/MainActivity.java");
        assertTrue(source.contains("if (!mRestarting && isFinishing())"));
        assertFalse(source.contains("if (!mRestarting)\n            doOnDestroy();"));
    }

    @Test
    public void autoPauseDisableIsSyncedAndClearsPendingFreeze() throws Exception {
        String freeze = readJava("services/FreezeService.java");
        assertTrue(freeze.contains("public static synchronized void clearPendingApps()"));
        int destroy = freeze.indexOf("public void onDestroy()");
        int clearInDestroy = freeze.indexOf("clearPendingApps();", destroy);
        int nextMethod = freeze.indexOf("private void cancelPendingFreeze", destroy);
        assertTrue("onDestroy must clear pending apps", destroy >= 0
                && clearInDestroy > destroy && clearInDestroy < nextMethod);

        String settings = readJava("util/SettingsManager.java");
        int setter = settings.indexOf("public void setAutoFreezeServiceEnabled");
        int nextGetter = settings.indexOf("// Get the enabled state of the auto freeze service", setter);
        String setterBody = settings.substring(setter, nextGetter);
        assertTrue(setterBody.contains(
                "syncSettingsToProfileBool(LocalStorageManager.PREF_AUTO_FREEZE_SERVICE, enabled)"));

        String dummy = readJava("ui/DummyActivity.java");
        int sync = dummy.indexOf("private void actionSynchronizePreference()");
        String syncBody = dummy.substring(sync);
        assertTrue(syncBody.contains("LocalStorageManager.PREF_AUTO_FREEZE_SERVICE.equals(name)"));
        assertTrue(syncBody.contains("FreezeService.clearPendingApps();"));
        assertTrue(syncBody.contains("stopService(new Intent(this, FreezeService.class));"));
    }

    @Test
    public void documentsProviderUsesBoundedBindAndNullChecks() throws Exception {
        String source = readJava("util/CrossProfileDocumentsProvider.java");
        assertTrue(source.contains("BIND_TIMEOUT_MS"));
        assertTrue(source.contains("mLock.wait(remaining)"));
        assertTrue(source.contains("mBindCompleted"));
        assertFalse(source.contains("mLock.wait();"));
        assertFalse(source.contains("mService.loadFileMeta"));
        assertFalse(source.contains("mService.loadFiles"));
        assertFalse(source.contains("mService.openFile"));
        assertFalse(source.contains("mService.openThumbnail"));
        assertFalse(source.contains("mService.createFile"));
        assertFalse(source.contains("mService.deleteFile"));
        assertFalse(source.contains("mService.isChildOf"));
        assertTrue(source.contains("getContext().startActivity(intent)"));
        assertTrue(source.contains("catch (RuntimeException e)"));
    }

    @Test
    public void fileShuttleHelperAlwaysAnswersCallback() throws Exception {
        String dummy = readJava("ui/DummyActivity.java");
        assertTrue(dummy.contains("private void finishFileShuttle(@Nullable IFileShuttleService shuttle)"));
        assertTrue(dummy.contains("callback.callback(shuttle);"));
        assertTrue(dummy.contains("finishFileShuttle(null);"));
        assertTrue(dummy.contains("finishFileShuttle(IFileShuttleService.Stub.asInterface(service))"));
        assertFalse(dummy.contains("getIntent().getBundleExtra(\"extra\").getBinder(\"callback\")"));
    }
}
