package net.typeblog.shelter.ui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * Guards the 2.0.6 simplification: the app action sheet must not bring back
 * the confusing "More options" section or M3 MaterialSwitch widgets (the app
 * uses an M2 MaterialComponents theme), and the Second space empty state must
 * offer the in-app APK install action plus the Google-account note.
 */
public class SimplifiedUiContractTest {
    private static String readRes(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/res", path)),
                StandardCharsets.UTF_8);
    }

    @Test
    public void actionSheetHasNoMoreOptionsOrMaterialSwitch() throws Exception {
        String sheet = readRes("layout/sheet_app_actions.xml");
        assertFalse(sheet.contains("MaterialSwitch"));
        assertFalse(sheet.contains("sheet_more_options"));
        assertFalse(sheet.contains("sheet_more_toggle"));
        assertFalse(sheet.contains("sheet_divider_before_more"));
        assertFalse(sheet.contains("sheet_row_widgets"));
        assertFalse(sheet.contains("sheet_row_interaction"));
        for (String id : new String[]{
                "sheet_btn_open", "sheet_row_pause", "sheet_row_clone",
                "sheet_row_shortcut", "sheet_row_uninstall"
        }) {
            assertTrue("missing " + id, sheet.contains(id));
        }
    }

    @Test
    public void removedMoreOptionsStringsAreGone() throws Exception {
        String strings = readRes("values/strings_main.xml");
        assertFalse(strings.contains("sheet_more_options"));
        assertFalse(strings.contains("sheet_allow_widgets"));
        assertFalse(strings.contains("sheet_allow_interaction"));
    }

    @Test
    public void secondSpaceEmptyStateOffersInstallAndGoogleNote() throws Exception {
        String strings = readRes("values/strings_main.xml");
        assertTrue(strings.contains("name=\"main_empty_work_action\">Install app in Second space<"));
        assertTrue(strings.contains("main_empty_work_go_personal"));
        assertTrue(strings.contains("main_empty_work_note"));
        assertTrue(strings.contains("Google accounts don\\'t carry over from Personal"));
        assertTrue(strings.contains("toast_action_failed"));

        String fragment = readRes("layout/fragment_list.xml");
        assertTrue(fragment.contains("fragment_empty_secondary_action"));
        assertTrue(fragment.contains("fragment_empty_note"));
    }
}
