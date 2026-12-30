package net.typeblog.shelter.util;

import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Point;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;

import androidx.annotation.Nullable;

import net.typeblog.shelter.R;
import net.typeblog.shelter.services.FileShuttleService;
import net.typeblog.shelter.services.IFileShuttleService;
import net.typeblog.shelter.services.IFileShuttleServiceCallback;
import net.typeblog.shelter.ui.DummyActivity;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

// A document provider to show files across the profile boundary
// in the system's Documents UI.
// This is an interface to FileShuttleService
public class CrossProfileDocumentsProvider extends DocumentsProvider {
    // The dummy root path that will be replaced by the real path to external storage on the other side
    public static final String DUMMY_ROOT = "/shelter_storage_root/";
    private static final String AUTHORITY = "net.typeblog.shelter.documents";
    // Upper bound for one cross-profile bind round trip. Provider calls run on
    // Binder threads and must never block forever if the other profile cannot
    // start the helper activity or it finishes without calling back.
    private static final long BIND_TIMEOUT_MS = 5000;
    private static final String[] DEFAULT_ROOT_PROJECTION = new String[] {
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID, DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_FLAGS
    };
    private static final String[] DEFAULT_DOCUMENT_PROJECTION = new String[] {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    private volatile IFileShuttleService mService = null;
    private Handler mHandler = new Handler(Looper.getMainLooper());
    // Periodic task to release the handle to the service
    // Since DocumentsProvider may persist for a long time,
    // We just release the service when idle, thus enabling the
    // system to release memory
    private Runnable mReleaseServiceTask = this::releaseService;
    private final Object mLock = new Object();
    private boolean mBindCompleted = false;

    private void doBindService() {
        synchronized (mLock) {
            mService = null;
            mBindCompleted = false;
        }
        // Call DummyActivity on the other side to bind the service for us
        Intent intent = new Intent(DummyActivity.START_FILE_SHUTTLE);
        Bundle extra = new Bundle();
        extra.putBinder("callback", new IFileShuttleServiceCallback.Stub() {
            @Override
            public void callback(IFileShuttleService service) {
                synchronized (mLock) {
                    mService = service;
                    mBindCompleted = true;
                    mLock.notifyAll();
                }
            }
        });
        intent.putExtra("extra", extra);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            try {
                Utility.transferIntentToProfile(getContext(), intent);
            } catch (IllegalStateException e) {
                // Try with the other action.
                // We use distinct intent for parent -> profile and profile -> parent,
                // to avoid the action chooser dialog
                // so as a dirty hack here, we just try the other if one is not found.
                intent.setAction(DummyActivity.START_FILE_SHUTTLE_2);
                Utility.transferIntentToProfile(getContext(), intent);
            }
            getContext().startActivity(intent);
        } catch (RuntimeException e) {
            // Missing profile/forwarder or the system refused to launch the
            // helper activity. Complete the bind with no service instead of
            // waiting for a callback that will never arrive.
            synchronized (mLock) {
                mService = null;
                mBindCompleted = true;
                mLock.notifyAll();
            }
            return;
        }

        // A hack to convert the asynchronous process of starting service to synchronous
        synchronized (mLock) {
            long deadline = SystemClock.uptimeMillis() + BIND_TIMEOUT_MS;
            while (!mBindCompleted) {
                long remaining = deadline - SystemClock.uptimeMillis();
                if (remaining <= 0) break;
                try {
                    mLock.wait(remaining);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    @Nullable
    private synchronized IFileShuttleService ensureServiceBound() {
        IFileShuttleService service = mService;
        if (service == null) {
            doBindService();
            service = mService;
        } else {
            try {
                service.ping();
            } catch (RemoteException | RuntimeException e) {
                doBindService();
                service = mService;
            }
        }
        if (service != null) {
            resetReleaseService();
        }
        return service;
    }

    private void releaseService() {
        synchronized (mLock) {
            mService = null;
        }
    }

    private void resetReleaseService() {
        mHandler.removeCallbacks(mReleaseServiceTask);
        mHandler.postDelayed(mReleaseServiceTask, FileShuttleService.TIMEOUT / 2);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor queryRoots(String[] projection) {
        final MatrixCursor result = new MatrixCursor(projection == null ? DEFAULT_ROOT_PROJECTION : projection);
        final MatrixCursor.RowBuilder row = result.newRow();
        row.add(DocumentsContract.Root.COLUMN_ROOT_ID, DUMMY_ROOT);
        row.add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DUMMY_ROOT);
        row.add(DocumentsContract.Root.COLUMN_ICON, R.mipmap.ic_launcher_egg);
        row.add(DocumentsContract.Root.COLUMN_TITLE,
                Utility.isProfileOwner(getContext()) ?
                        getContext().getString(R.string.fragment_profile_main) :
                        getContext().getString(R.string.fragment_profile_work));
        row.add(DocumentsContract.Root.COLUMN_FLAGS,
                DocumentsContract.Root.FLAG_SUPPORTS_CREATE | DocumentsContract.Root.FLAG_LOCAL_ONLY |
                        DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD); // SUPPORTS_IS_CHILD is required for OPEN_DOCUMENT_TREE
        return result;
    }

    @Override
    public Cursor queryDocument(String documentId, String[] projection) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return null;
        final MatrixCursor result = new MatrixCursor(projection == null ? DEFAULT_DOCUMENT_PROJECTION : projection);
        Map<String, Serializable> fileInfo;
        try {
            fileInfo = service.loadFileMeta(documentId);
        } catch (RemoteException | RuntimeException e) {
            return null;
        }
        includeFile(result, fileInfo);
        return result;
    }

    @Override
    public Cursor queryChildDocuments(String parentDocumentId, String[] projection, String sortOrder) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return null;
        List<Map<String, Serializable>> files;
        try {
            files = service.loadFiles(parentDocumentId);
        } catch (RemoteException | RuntimeException e) {
            return null;
        }
        final MatrixCursor result = new MatrixCursor(projection == null ? DEFAULT_DOCUMENT_PROJECTION : projection);
        // Allow receiving notification on create / delete
        result.setNotificationUri(getContext().getContentResolver(),
                DocumentsContract.buildDocumentUri(AUTHORITY, parentDocumentId));

        if (files != null) {
            for (Map<String, Serializable> file : files) {
                if (file != null) {
                    includeFile(result, file);
                }
            }
        }
        return result;
    }

    @Override
    public ParcelFileDescriptor openDocument(String documentId, String mode, @Nullable CancellationSignal signal) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return null;
        try {
            return service.openFile(documentId, mode);
        } catch (RemoteException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public AssetFileDescriptor openDocumentThumbnail(String documentId, Point sizeHint, CancellationSignal signal) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return null;
        try {
            ParcelFileDescriptor fd = service.openThumbnail(documentId, sizeHint);
            if (fd == null) {
                return null;
            }
            return new AssetFileDescriptor(fd, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
        } catch (RemoteException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public String createDocument(String parentDocumentId, String mimeType, String displayName) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return null;
        try {
            String ret = service.createFile(parentDocumentId, mimeType, displayName);
            getContext().getContentResolver().notifyChange(
                    DocumentsContract.buildDocumentUri(AUTHORITY, parentDocumentId), null);
            return ret;
        } catch (RemoteException | RuntimeException e) {
            return null;
        }
    }

    @Override
    public void deleteDocument(String documentId) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return;
        try {
            String parent = service.deleteFile(documentId);
            if (parent != null) {
                getContext().getContentResolver().notifyChange(
                        DocumentsContract.buildDocumentUri(AUTHORITY, parent), null);
            }
        } catch (RemoteException | RuntimeException e) {
            // Nothing else to do if the other profile went away
        }
    }

    @Override
    public boolean isChildDocument(String parentDocumentId, String documentId) {
        IFileShuttleService service = ensureServiceBound();
        if (service == null) return false;
        try {
            return service.isChildOf(parentDocumentId, documentId);
        } catch (RemoteException | RuntimeException e) {
            return false;
        }
    }

    private void includeFile(MatrixCursor cursor, Map<String, Serializable> fileInfo) {
        if (fileInfo == null) return;
        final MatrixCursor.RowBuilder row = cursor.newRow();
        for (String col : DEFAULT_DOCUMENT_PROJECTION) {
            row.add(col, fileInfo.get(col));
        }
    }
}
