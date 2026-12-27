package net.typeblog.shelter.util;

import java.io.File;
import java.io.IOException;

// Pure path validation helpers for FileShuttleService.
// Kept free of Android dependencies so they can be unit tested on the JVM.
public final class FilePathUtils {
    private FilePathUtils() {
    }

    // Resolve a document id/path to a canonical File confined under rootPath.
    // Accepted forms:
    //   - paths starting with dummyRoot (mapped to rootPath)
    //   - absolute paths that canonicalize to rootPath or a descendant of it
    // Everything else (relative paths, ".." escapes, symlink escapes, other
    // storage roots) returns null.
    public static File resolve(String rootPath, String dummyRoot, String path) {
        if (rootPath == null || dummyRoot == null || path == null || path.isEmpty()) {
            return null;
        }
        try {
            String candidate;
            if (path.startsWith(dummyRoot)) {
                String suffix = path.substring(dummyRoot.length());
                candidate = rootPath + File.separator + suffix;
            } else if (new File(path).isAbsolute()) {
                candidate = path;
            } else {
                return null;
            }
            File root = new File(rootPath).getCanonicalFile();
            File resolved = new File(candidate).getCanonicalFile();
            return isWithin(root, resolved) ? resolved : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    // Both files are expected to be canonical.
    public static boolean isWithin(File root, File candidate) {
        if (root == null || candidate == null) {
            return false;
        }
        String rootPath = root.getPath();
        String candidatePath = candidate.getPath();
        if (candidatePath.equals(rootPath)) {
            return true;
        }
        String prefix = rootPath.endsWith(File.separator) ? rootPath : rootPath + File.separator;
        return candidatePath.startsWith(prefix);
    }

    public static boolean isSafeDisplayName(String displayName) {
        if (displayName == null) {
            return false;
        }
        if (displayName.isEmpty() || ".".equals(displayName) || "..".equals(displayName)) {
            return false;
        }
        return displayName.indexOf('/') < 0
                && displayName.indexOf('\\') < 0
                && displayName.indexOf('\0') < 0;
    }
}
