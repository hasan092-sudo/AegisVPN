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
        if (!name.endsWith(".apk")) return null;
        File f = new File(UpdateChecker.updateDir(getContext()), name);
        return f.exists() ? f : null;
    }
    @Override public boolean onCreate() { return true; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = fileFor(uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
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
