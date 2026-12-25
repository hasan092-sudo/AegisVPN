package com.shahriar.vpn;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/** Serves only the downloaded update APK from cache/updates to the system
 *  installer, via a granted content URI (no file:// exposure). */
public final class UpdateFileProvider extends ContentProvider {
    private File fileFor(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return null;
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        // Case-insensitive: an asset named "...APK" is picked and
        // downloaded as an APK, so the provider must serve it too.
        if (!Logic.isApkFileName(name)) return null;
        try {
            File dir = UpdateChecker.updateDir(getContext());
            File f = new File(dir, name);
            if (!dir.getCanonicalPath().equals(
                    f.getCanonicalFile().getParent())) return null;
            return f.isFile() ? f : null;
        } catch (Exception e) {
            return null;
        }
    }
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode)) // read-only, always
            throw new FileNotFoundException("read-only: " + uri);
        File f = fileFor(uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri) {
        return fileFor(uri) == null ? null
                : "application/vnd.android.package-archive";
    }
    @Override public Cursor query(Uri uri, String[] projection, String sel,
                                  String[] args, String sort) {
        File f = fileFor(uri);
        MatrixCursor c = new MatrixCursor(
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        if (f != null) c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }
    @Override public Uri insert(Uri uri, ContentValues v) { return null; }
    @Override public int delete(Uri uri, String s, String[] a) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
