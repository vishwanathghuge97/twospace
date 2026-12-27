package net.typeblog.shelter.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

public class FilePathUtilsTest {
    private static final String DUMMY_ROOT = "/shelter_storage_root/";

    @Rule
    public TemporaryFolder mTemp = new TemporaryFolder();

    @Test
    public void resolveMapsDummyRootAndAcceptsPathsInsideRoot() throws Exception {
        File root = mTemp.newFolder("root");
        File child = new File(root, "DCIM/photo.jpg");
        File outside = new File(mTemp.getRoot(), "outside.txt");

        File rootResolved = FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT, DUMMY_ROOT);
        assertNotNull(rootResolved);
        assertEquals(root.getCanonicalPath(), rootResolved.getPath());

        File dummyChild = FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT,
                DUMMY_ROOT + "DCIM/photo.jpg");
        assertNotNull(dummyChild);
        assertEquals(child.getCanonicalPath(), dummyChild.getPath());

        File absoluteChild = FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT,
                child.getAbsolutePath());
        assertNotNull(absoluteChild);
        assertEquals(child.getCanonicalPath(), absoluteChild.getPath());

        assertNull(FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT, outside.getAbsolutePath()));
        assertNull(FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT, "relative/path"));
        assertNull(FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT, ""));
        assertNull(FilePathUtils.resolve(root.getAbsolutePath(), DUMMY_ROOT, null));
        assertNull(FilePathUtils.resolve(null, DUMMY_ROOT, DUMMY_ROOT));
    }

    @Test
    public void resolveRejectsTraversalPrefixSiblingsAndSymlinkEscapes() throws Exception {
        File parent = mTemp.newFolder("parent");
        File root = new File(parent, "root");
        assertTrue(root.mkdir());
        File sibling = new File(parent, "root2");
        assertTrue(sibling.mkdir());
        File outsideFile = new File(parent, "secret.txt");
        assertTrue(outsideFile.createNewFile());

        String rootPath = root.getAbsolutePath();
        String dummyEscape = DUMMY_ROOT + "../secret.txt";
        assertNull(FilePathUtils.resolve(rootPath, DUMMY_ROOT, dummyEscape));

        String absoluteEscape = new File(root, "../secret.txt").getAbsolutePath();
        assertNull(FilePathUtils.resolve(rootPath, DUMMY_ROOT, absoluteEscape));

        assertNull(FilePathUtils.resolve(rootPath, DUMMY_ROOT,
                new File(sibling, "file.txt").getAbsolutePath()));

        // A symlink inside the root pointing outside must be rejected after canonicalization
        try {
            Path link = new File(root, "escape-link").toPath();
            Files.createSymbolicLink(link, outsideFile.toPath());
            assertNull(FilePathUtils.resolve(rootPath, DUMMY_ROOT,
                    new File(root, "escape-link").getAbsolutePath()));
            assertNull(FilePathUtils.resolve(rootPath, DUMMY_ROOT,
                    DUMMY_ROOT + "escape-link"));
        } catch (UnsupportedOperationException | java.io.IOException | SecurityException ignored) {
            // Filesystem without symlink support: nothing more to check here
        }
    }

    @Test
    public void isWithinChecksDirectoryBoundaries() throws Exception {
        File root = mTemp.newFolder("root").getCanonicalFile();
        File child = new File(root, "child").getCanonicalFile();
        File sibling = new File(mTemp.getRoot(), "root2").getCanonicalFile();

        assertTrue(FilePathUtils.isWithin(root, root));
        assertTrue(FilePathUtils.isWithin(root, child));
        assertFalse(FilePathUtils.isWithin(root, sibling));
        assertFalse(FilePathUtils.isWithin(root, mTemp.getRoot().getCanonicalFile()));
        assertFalse(FilePathUtils.isWithin(root, null));
        assertFalse(FilePathUtils.isWithin(null, root));
    }

    @Test
    public void safeDisplayNameRejectsSeparatorsAndDotNames() {
        assertTrue(FilePathUtils.isSafeDisplayName("photo.jpg"));
        assertTrue(FilePathUtils.isSafeDisplayName("caf\u00e9 \u2764.txt"));
        assertTrue(FilePathUtils.isSafeDisplayName("..foo"));
        assertTrue(FilePathUtils.isSafeDisplayName("foo..bar"));

        assertFalse(FilePathUtils.isSafeDisplayName(null));
        assertFalse(FilePathUtils.isSafeDisplayName(""));
        assertFalse(FilePathUtils.isSafeDisplayName("."));
        assertFalse(FilePathUtils.isSafeDisplayName(".."));
        assertFalse(FilePathUtils.isSafeDisplayName("a/b"));
        assertFalse(FilePathUtils.isSafeDisplayName("../escape"));
        assertFalse(FilePathUtils.isSafeDisplayName("a\\b"));
        assertFalse(FilePathUtils.isSafeDisplayName("a\0b"));
        assertFalse(FilePathUtils.isSafeDisplayName("dir/"));
    }
}
