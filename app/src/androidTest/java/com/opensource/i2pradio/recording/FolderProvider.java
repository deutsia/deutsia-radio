package com.opensource.i2pradio.recording;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.webkit.MimeTypeMap;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A folder of another app that is lent to this one, see LentFolder. In Java and with Android's own classes only, as Stranger. */
public class FolderProvider extends ContentProvider {
    private static volatile String names = "Eins_20261229_101112.mp3";
    private static final int SIZE = 5000;

    @Override
    public boolean onCreate() {
        return true;
    }

    /** The files that it has from now on, with commas, or with "list" those that are left. */
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (method.equals("names")) names = arg;
        if (method.equals("android:createDocument")) return create(extras);
        Bundle all = new Bundle();
        all.putString("names", names);
        return all;
    }

    /** Android adds the ending of the type, if it knows one. */
    private static Bundle create(Bundle extras) {
        String ending = MimeTypeMap.getSingleton().getExtensionFromMimeType(extras.getString("mime_type"));
        String name = extras.getString("_display_name") + (ending == null ? "" : "." + ending);
        names = names.isEmpty() ? name : names + "," + name;
        Uri folder = extras.getParcelable("uri");
        Bundle made = new Bundle();
        made.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(folder, name));
        return made;
    }

    private static List<String> all() {
        List<String> all = new ArrayList<>(Arrays.asList(names.split(",")));
        all.remove("");
        return all;
    }

    /** The name of a file is its id. */
    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        List<String> path = uri.getPathSegments();
        MatrixCursor cursor = new MatrixCursor(projection);
        if (uri.getLastPathSegment().equals("secret")) {
            Object[] row = new Object[projection.length];
            for (int i = 0; i < row.length; i++) {
                if (projection[i].equals("mime_type")) row[i] = DocumentsContract.Document.MIME_TYPE_DIR;
                else row[i] = projection[i].equals("flags") ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE : 0;
            }
            cursor.addRow(row);
        }
        for (String name : all()) {
            if (!path.get(path.size() - 1).equals("children") && !uri.getLastPathSegment().equals(name)) continue;
            Object[] row = new Object[projection.length];
            for (int i = 0; i < row.length; i++) {
                switch (projection[i]) {
                    case "document_id": case "_display_name": row[i] = name; break;
                    case "mime_type": row[i] = "application/octet-stream"; break;
                    case "_size": row[i] = SIZE; break;
                    default: row[i] = 0;
                }
            }
            cursor.addRow(row);
        }
        return cursor;
    }

    /** Different for each name. */
    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (!all().contains(name)) throw new FileNotFoundException();
        File file = new File(getContext().getCacheDir(), "lent");
        if (mode.contains("w")) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE);
        byte[] sound = new byte[SIZE];
        Arrays.fill(sound, (byte) name.hashCode());
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(sound);
        } catch (IOException e) {
            throw new FileNotFoundException();
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        List<String> all = all();
        boolean isGone = all.remove(uri.getLastPathSegment());
        names = String.join(",", all);
        return isGone ? 1 : 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
