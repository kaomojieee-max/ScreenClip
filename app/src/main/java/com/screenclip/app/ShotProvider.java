package com.screenclip.app;

import android.content.ClipDescription;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Arrays;

/**
 * アプリ内に置いたスクショを、読み取り専用で他アプリ（キーボードやチャットアプリ）に渡す。
 * ギャラリー（MediaStore）には一切登録しない。
 * cache は画面を離れたときに消されることがあるので、files に置く。
 */
public class ShotProvider extends ContentProvider {
    static final String MIME = "image/png";
    static final String DIR = "shots";

    static File dir(Context c) {
        return new File(c.getFilesDir(), DIR);
    }

    static Uri uriFor(Context c, File f) {
        return new Uri.Builder()
                .scheme("content")
                .authority(c.getPackageName() + ".shots")
                .appendPath(f.getName())
                .build();
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        Context c = getContext();
        String name = uri.getLastPathSegment();
        if (c == null || name == null || name.contains("/") || name.contains("..")) {
            throw new FileNotFoundException(String.valueOf(uri));
        }
        File f = new File(dir(c), name);
        if (!f.isFile()) throw new FileNotFoundException(name);
        return f;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return MIME;
    }

    @Override
    public String[] getStreamTypes(Uri uri, String mimeTypeFilter) {
        return ClipDescription.compareMimeTypes(MIME, mimeTypeFilter) ? new String[]{MIME} : null;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode != null && (mode.contains("w") || mode.contains("a"))) {
            throw new SecurityException("read only");
        }
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        File f;
        try {
            f = fileFor(uri);
        } catch (FileNotFoundException e) {
            return null;
        }
        if (projection == null) {
            projection = new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        }
        String[] cols = new String[projection.length];
        Object[] vals = new Object[projection.length];
        int n = 0;
        for (String col : projection) {
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                cols[n] = col;
                vals[n++] = f.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                cols[n] = col;
                vals[n++] = f.length();
            }
        }
        MatrixCursor cursor = new MatrixCursor(Arrays.copyOf(cols, n), 1);
        cursor.addRow(Arrays.copyOf(vals, n));
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
