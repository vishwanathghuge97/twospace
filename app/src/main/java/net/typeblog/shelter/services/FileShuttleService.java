package net.typeblog.shelter.services;

import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Point;
import android.media.ThumbnailUtils;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import androidx.annotation.Nullable;

import net.typeblog.shelter.R;
import net.typeblog.shelter.ShelterApplication;
import net.typeblog.shelter.util.CrossProfileDocumentsProvider;
import net.typeblog.shelter.util.FilePathUtils;
import net.typeblog.shelter.util.Utility;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

// A service to forward file information across the profile boundary
public class FileShuttleService extends Service {
    public static final long TIMEOUT = 10000;
    // Periodic task to stop the service when idle.
    // This service does not need to persist.
    private Runnable mSuicideTask = this::suicide;
    private Handler mHandler = new Handler(Looper.getMainLooper());
    private File mStorageRoot = null;
    private IFileShuttleService.Stub mStub = new IFileShuttleService.Stub() {
        @Override
        public void ping() {
            // Dummy method
            resetSuicideTask();
        }

        @Override
        public List<Map<String, Serializable>> loadFiles(String path) {
            resetSuicideTask();
            ArrayList<Map<String, Serializable>> ret = new ArrayList<>();
            File dir = resolveFile(path);
            if (dir != null && dir.isDirectory()) {
                File[] children = dir.listFiles();
                if (children != null) {
                    for (File child : children) {
                        // Re-validate each child so symlinks pointing outside storage are skipped
                        File safeChild = resolveFile(child.getAbsolutePath());
                        if (safeChild != null) {
                            ret.add(buildFileMeta(safeChild));
                        }
                    }
                }
            }
            return ret;
        }

        @Override
        public Map<String, Serializable> loadFileMeta(String path) {
            resetSuicideTask();
            File f = resolveFile(path);
            if (f == null) {
                return null;
            }
            return buildFileMeta(f);
        }

        @Override
        public ParcelFileDescriptor openFile(String path, String mode) {
            resetSuicideTask();
            File f = resolveFile(path);
            if (f == null || mode == null) {
                return null;
            }
            int numericMode;
            try {
                numericMode = ParcelFileDescriptor.parseMode(mode);
            } catch (IllegalArgumentException e) {
                return null;
            }

            try {
                if ((numericMode & ParcelFileDescriptor.MODE_WRITE_ONLY) != 0) {
                    // When the file is opened in writable mode, and the file is of a media
                    // type, we need to notify the media scanner of the update.
                    // Even though this is done as part of file creation as well, that scan
                    // might have failed because it happened before the writer was able to
                    // finish writing.
                    return ParcelFileDescriptor.open(f, numericMode, mHandler, (e) ->
                            notifyMediaScannerIfNecessary(f, mimeTypeFor(f)));
                } else {
                    return ParcelFileDescriptor.open(f, numericMode);
                }
            } catch (IOException e) {
                return null;
            }
        }

        @Override
        public ParcelFileDescriptor openThumbnail(String path, Point sizeHint) {
            resetSuicideTask();
            File f = resolveFile(path);
            if (f == null || sizeHint == null) {
                return null;
            }
            String fullPath = f.getAbsolutePath();
            String mime = mimeTypeFor(f);
            if (mime == null) {
                return null;
            }
            if (mime.startsWith("image/")) {
                // Image thumbnail
                return loadImageThumbnail(fullPath, sizeHint);
            } else if (mime.startsWith("video/")) {
                // Video thumbnail
                return loadVideoThumbnail(fullPath);
            } else {
                return null;
            }
        }

        @Override
        public String createFile(String path, String mimeType, String displayName) {
            resetSuicideTask();
            if (!FilePathUtils.isSafeDisplayName(displayName)) {
                return null;
            }
            File parent = resolveFile(path);
            if (parent == null || !parent.isDirectory()) {
                return null;
            }
            boolean isDirectory =
                    DocumentsContract.Document.MIME_TYPE_DIR.equals(mimeType);
            boolean shouldAppendExtension =
                    mimeType != null && !isDirectory && !mimeType.equals("application/octet-stream");

            // Append extension for files if a MIME type is specified
            String name = displayName;
            if (shouldAppendExtension) {
                String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType);
                if (extension != null && !extension.isEmpty()) {
                    String extensionPart = "." + extension;
                    if (!name.endsWith(extensionPart)) {
                        name += extensionPart;
                    }
                }
            }
            if (!FilePathUtils.isSafeDisplayName(name)) {
                return null;
            }

            // Now we can create the file / directory
            File f;
            try {
                f = new File(parent, name).getCanonicalFile();
            } catch (IOException | SecurityException e) {
                return null;
            }
            File root = storageRoot();
            if (root == null || !FilePathUtils.isWithin(root, f)
                    || !parent.equals(f.getParentFile())) {
                return null;
            }
            try {
                if ((isDirectory && !f.mkdir()) || (!isDirectory && !f.createNewFile())) {
                    return null;
                }
            } catch (IOException | SecurityException e) {
                return null;
            }

            notifyMediaScannerIfNecessary(f, mimeType);

            return f.getAbsolutePath();
        }

        @Override
        public String deleteFile(String path) {
            resetSuicideTask();
            File f = resolveFile(path);
            File root = storageRoot();
            if (f == null || root == null || f.equals(root)) {
                return null;
            }
            f.delete();
            File parent = f.getParentFile();
            return parent != null && FilePathUtils.isWithin(root, parent)
                    ? parent.getAbsolutePath() : null;
        }

        @Override
        public boolean isChildOf(String parent, String child) {
            File parentFile = resolveFile(parent);
            File childFile = resolveFile(child);
            if (parentFile == null || childFile == null || parentFile.equals(childFile)) {
                return false;
            }
            return parentFile.exists() && parentFile.isDirectory()
                    && childFile.exists()
                    && FilePathUtils.isWithin(parentFile, childFile);
        }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        resetSuicideTask();
        return mStub;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        android.util.Log.d("FileShuttleService", "being destroyed");
    }

    @Nullable
    private File storageRoot() {
        if (mStorageRoot == null) {
            try {
                mStorageRoot = Environment.getExternalStorageDirectory().getCanonicalFile();
            } catch (IOException | SecurityException e) {
                return null;
            }
        }
        return mStorageRoot;
    }

    @Nullable
    private File resolveFile(String path) {
        File root = storageRoot();
        if (root == null) {
            return null;
        }
        return FilePathUtils.resolve(root.getPath(),
                CrossProfileDocumentsProvider.DUMMY_ROOT, path);
    }

    @Nullable
    private String mimeTypeFor(File f) {
        String extension = Utility.getFileExtension(f.getAbsolutePath());
        if (extension == null) {
            return null;
        }
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
    }

    private Map<String, Serializable> buildFileMeta(File f) {
        HashMap<String, Serializable> map = new HashMap<>();
        map.put(DocumentsContract.Document.COLUMN_DOCUMENT_ID, f.getAbsolutePath());
        if (f.equals(storageRoot())) {
            // Show "TwoSpace" as the name of the root directory
            map.put(DocumentsContract.Document.COLUMN_DISPLAY_NAME, getString(R.string.app_name));
        } else {
            map.put(DocumentsContract.Document.COLUMN_DISPLAY_NAME, f.getName());
        }
        map.put(DocumentsContract.Document.COLUMN_SIZE, f.length());
        map.put(DocumentsContract.Document.COLUMN_LAST_MODIFIED, f.lastModified());

        if (f.isDirectory()) {
            map.put(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.MIME_TYPE_DIR);
            map.put(DocumentsContract.Document.COLUMN_FLAGS,
                    DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE |
                            DocumentsContract.Document.FLAG_SUPPORTS_DELETE);
        } else {
            String mime = mimeTypeFor(f);
            int flags = DocumentsContract.Document.FLAG_SUPPORTS_DELETE;
            if (mime != null && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                flags |= DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL;
            }
            if (mime == null) {
                mime = "application/unknown";
            }
            map.put(DocumentsContract.Document.COLUMN_MIME_TYPE, mime);
            map.put(DocumentsContract.Document.COLUMN_FLAGS, flags);
        }
        return map;
    }

    private void resetSuicideTask() {
        mHandler.removeCallbacks(mSuicideTask);
        mHandler.postDelayed(mSuicideTask, TIMEOUT);
    }

    private void suicide() {
        mHandler.removeCallbacks(mSuicideTask);
        ((ShelterApplication) getApplication()).unbindFileShuttleService();
        stopSelf();
    }

    private ParcelFileDescriptor loadImageThumbnail(String fullPath, Point sizeHint) {
        int id = Utility.getMediaStoreId(FileShuttleService.this, fullPath);
        if (id == -1) {
            // Fallback to directly loading thumbnail from file
            return loadBitmapThumbnail(fullPath, sizeHint);
        }
        Cursor result = MediaStore.Images.Thumbnails.queryMiniThumbnail(
                getContentResolver(), id, MediaStore.Images.Thumbnails.MINI_KIND, null);
        if (result.getCount() == 0) {
            // If no thumbnail is found, we try to request one first
            MediaStore.Images.Thumbnails.getThumbnail(
                    getContentResolver(), id, MediaStore.Images.Thumbnails.MINI_KIND, null);
            result = MediaStore.Images.Thumbnails.queryMiniThumbnail(
                    getContentResolver(), id, MediaStore.Images.Thumbnails.MINI_KIND, null);
        }
        if (result.getCount() == 0) {
            // Fallback to directly loading thumbnail from file
            return loadBitmapThumbnail(fullPath, sizeHint);
        } else {
            result.moveToFirst();
            try {
                int index = result.getColumnIndex(MediaStore.Images.Thumbnails.DATA);
                return getContentResolver().openFileDescriptor(
                        Uri.fromFile(new File(result.getString(index))), "r");
            } catch (FileNotFoundException e) {
                return null;
            }
        }
    }

    private ParcelFileDescriptor loadVideoThumbnail(String fullPath) {
        // The MediaStore interface for video thumbnails just do not work at all
        // It can't even retrieve video IDs from the database
        // Anyway, use this as a temporary fix.
        // TODO: Figure out how to use the MediaStore interface with videos
        Bitmap bmp = ThumbnailUtils.createVideoThumbnail(fullPath, MediaStore.Video.Thumbnails.MINI_KIND);
        return bitmapToFd(bmp);
    }

    // Fallback method for thumbnail loading: just load from disk, but load a scaled down version
    private ParcelFileDescriptor loadBitmapThumbnail(String path, Point sizeHint) {
        Bitmap bmp = Utility.decodeSampledBitmap(path, sizeHint.x, sizeHint.y);

        if (bmp == null) {
            return null;
        }

        return bitmapToFd(bmp);
    }

    private ParcelFileDescriptor bitmapToFd(Bitmap bmp) {
        ParcelFileDescriptor[] pair;
        try {
            // Use a pipe as a virtual in-memory ParcelFileDescriptor
            pair = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            return null;
        }


        // Send the bitmap into the pipe in another thread, so that we can return the
        // reading fd to the Documents UI before we finish sending the Bitmap.
        new Thread(() -> {
            try (FileOutputStream os = new FileOutputStream(pair[1].getFileDescriptor())) {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, os);
                os.flush();
            } catch (IOException e) {
                // ...
            }
            bmp.recycle();
        }).start();

        return pair[0];
    }

    private void notifyMediaScannerIfNecessary(File f, String mimeType) {
        // Notify the media scanner to scan the file as needed
        // This has to be done AFTER file creation
        if (mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))) {
            Intent intent = new Intent(Intent.ACTION_MEDIA_SCANNER_SCAN_FILE);
            intent.setData(Uri.fromFile(f));
            sendBroadcast(intent);
        }
    }
}
