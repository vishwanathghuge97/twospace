package net.typeblog.shelter.ui;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Guards the post-update reminder wiring: Settings -> About must keep the
 * conditional "Turn off install access" row, and the dialog copy must exist
 * (plain-language safety reminder, matching the in-app updater strings).
 */
public class UpdateReminderUiContractTest {
    private static String readRes(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/res", path)),
                StandardCharsets.UTF_8);
    }

    @Test
    public void settingsAboutHasTurnOffInstallAccessRow() throws Exception {
        String prefs = readRes("xml/preferences_settings.xml");
        assertTrue(prefs.contains("android:key=\"settings_turn_off_install_access\""));
        assertTrue(prefs.contains("android:title=\"@string/update_turn_off_row_title\""));
        assertTrue(prefs.contains("android:summary=\"@string/update_turn_off_row_summary\""));

        String fragment = new String(Files.readAllBytes(Paths.get(
                        "src/main/java/net/typeblog/shelter/ui/SettingsFragment.java")),
                StandardCharsets.UTF_8);
        assertTrue(fragment.contains(
                "SETTINGS_TURN_OFF_INSTALL_ACCESS = \"settings_turn_off_install_access\""));
        assertTrue(fragment.contains("UpdateReminder.isInstallAccessOn"));
        assertTrue(fragment.contains("UpdateReminder.openInstallPermissionSettings"));
    }

    @Test
    public void postUpdateDialogCopyExists() throws Exception {
        String strings = readRes("values/strings_update.xml");
        assertTrue(strings.contains("name=\"update_turn_off_title\">TwoSpace is updated<"));
        assertTrue(strings.contains("name=\"update_turn_off_body\""));
        assertTrue(strings.contains("Allow from this source"));
        assertTrue(strings.contains("name=\"update_turn_off_row_title\">Turn off install access<"));
        assertTrue(strings.contains("name=\"update_turn_off_row_summary\""));
        assertTrue(strings.contains("name=\"update_turn_off_settings_fallback\""));
    }
}
