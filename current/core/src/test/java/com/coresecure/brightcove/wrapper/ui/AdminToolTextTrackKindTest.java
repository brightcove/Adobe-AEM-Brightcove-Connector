package com.coresecure.brightcove.wrapper.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Pins the Upload Text Track dialog's Kind list against the kinds Video Cloud actually accepts.
 *
 * <p>Home: this lives in the core module rather than {@code ui.tests} because {@code ui.tests} is
 * the archetype's Docker + WebdriverIO suite, which needs a running AEM instance and a Selenium
 * grid (no local AEM is available here), and the repo has no JS unit-test runner. The dialog's
 * Kind list is static markup, so a focused assertion that reads the packaged resource is the only
 * check that can run in this build.</p>
 *
 * <p>The accepted set is measured, not assumed. Measured 2026-12-08 against Dynamic Ingest:
 * {@code text_tracks[0].kind=transcriptions} answered <b>422</b> "text_tracks[0].kind must be one
 * of: subtitles captions descriptions chapters metadata", while {@code kind=descriptions} was
 * accepted. The CMS API "Managing Text Tracks" reference lists the same five values. Dynamic
 * Ingest's "Ingest Fields Reference" page, which lists transcriptions and omits descriptions, is
 * the page that is wrong.</p>
 */
class AdminToolTextTrackKindTest {

    private static final String UI_APPS = "ui.apps/src/main/content/jcr_root/apps/brightcove";
    private static final String DIALOG =
            "components/tools/brightcoveadmin/brightcoveadmin.html";
    private static final String UI_JS = "clientlibs/clientlib-tools/js/brcUI.js";
    private static final String UI_CSS = "clientlibs/clientlib-tools/css/style.css";

    /** Dynamic Ingest text_tracks.kind, as enumerated by its own 422 on a rejected value. */
    private static final Set<String> ACCEPTED_KINDS = new LinkedHashSet<>(
            List.of("subtitles", "captions", "descriptions", "chapters", "metadata"));

    private static File uiApps;
    private static String dialog;
    private static String js;
    private static String css;

    @BeforeAll
    static void readPackagedResources() throws IOException {
        uiApps = locateUiApps();
        dialog = read(new File(uiApps, DIALOG));
        js = read(new File(uiApps, UI_JS));
        css = read(new File(uiApps, UI_CSS));
    }

    /**
     * The dialog's Kind list is static markup, so the assertion reads the source resource. Fails
     * rather than skips when the file cannot be found: a check that cannot see the file must not
     * report the list as correct.
     */
    private static File locateUiApps() {
        String basedir = System.getProperty("basedir");
        String userDir = System.getProperty("user.dir");
        for (String base : new String[] {basedir, userDir}) {
            if (base == null) {
                continue;
            }
            File dir = new File(base).getAbsoluteFile();
            for (int up = 0; up < 3 && dir != null; up++, dir = dir.getParentFile()) {
                File candidate = new File(dir, UI_APPS);
                if (candidate.isDirectory()) {
                    return candidate;
                }
            }
        }
        throw new IllegalStateException("could not locate " + UI_APPS + " from basedir=" + basedir
                + " user.dir=" + userDir);
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** Values of the {@code <option>}s inside the Kind {@code <select>} in the upload dialog. */
    private static Set<String> dialogKinds() {
        int select = dialog.indexOf("<select id=\"uttKind\"");
        assertTrue(select >= 0, "no <select id=\"uttKind\"> in " + DIALOG);
        int end = dialog.indexOf("</select>", select);
        assertTrue(end > select, "unterminated Kind select in " + DIALOG);

        Set<String> kinds = new LinkedHashSet<>();
        Matcher m = Pattern.compile("<option\\s+value=\"([^\"]+)\"").matcher(dialog.substring(select, end));
        while (m.find()) {
            kinds.add(m.group(1));
        }
        assertFalse(kinds.isEmpty(), "the Kind select has no options");
        return kinds;
    }

    private static Set<String> styledKinds() {
        Set<String> kinds = new LinkedHashSet<>();
        Matcher m = Pattern.compile("\\.brc-track-kind--([a-z]+)\\s*\\{").matcher(css);
        while (m.find()) {
            kinds.add(m.group(1));
        }
        return kinds;
    }

    @Test
    void everyKindTheDialogOffersIsStyled() {
        assertTrue(styledKinds().containsAll(dialogKinds()),
                "no .brc-track-kind--<kind> rule for " + dialogKinds() + " in " + UI_CSS);
    }

    @Test
    void theKindListHasASingleSourceOfTruth() {
        // A comment may mention the array that was removed; an assignment is the drift.
        assertFalse(Pattern.compile("kind_options\\s*=\\s*\\[").matcher(js).find(),
                "brcUI.js must not carry its own Kind list again: the select in " + DIALOG
                        + " is the only one");
        assertFalse(Pattern.compile("value:\\s*[\"'](captions|subtitles|chapters|metadata|descriptions"
                + "|transcriptions)[\"']").matcher(js).find(),
                "brcUI.js builds a second Kind option list again");
        // the dialog is what the upload actually reads
        assertTrue(js.contains("$('#uttKind').val()"),
                "the upload must still read the Kind from the dialog select");
    }

    @Test
    void everyKindTheDialogOffersIsOneVideoCloudAccepts() {
        Set<String> offered = dialogKinds();
        Set<String> rejected = new LinkedHashSet<>(offered);
        rejected.removeAll(ACCEPTED_KINDS);

        assertTrue(rejected.isEmpty(),
                "the dialog offers " + rejected + ", which Video Cloud does not accept; accepted: "
                        + ACCEPTED_KINDS);
        // transcriptions is the kind BCON-341 wrongly offered; Dynamic Ingest rejects it (422).
        assertFalse(offered.contains("transcriptions"),
                "Dynamic Ingest rejects text_tracks[0].kind=transcriptions, so the dialog must not offer it");
        assertEquals(ACCEPTED_KINDS, offered,
                "the dialog must offer exactly the kinds Video Cloud accepts");
    }
}
