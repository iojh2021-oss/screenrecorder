package com.iojh.screenrecorder;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Where screenshots and videos go: the folder the user picked, or the app's gallery folder. */
final class Storage {
    static final String DIR_SHOT = "dir_shot", DIR_VIDEO = "dir_video", AUDIO = "audio";
    private static final String LAST = "last_uri", LAST_MIME = "last_mime";

    /** A file being written. Call finish() exactly once. */
    static final class Target {
        Uri uri;
        String mime, where;
        boolean mediaStore;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("settings", Context.MODE_PRIVATE);
    }

    static String defaultPath(String key) {
        return (DIR_SHOT.equals(key) ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES)
                + "/ScreenRecorder";
    }

    static String label(Context c, String key) {
        String s = prefs(c).getString(key, null);
        if (s == null) return defaultPath(key);
        String id = DocumentsContract.getTreeDocumentId(Uri.parse(s));
        return id.startsWith("primary:") ? "حافظه داخلی/" + id.substring(8) : id.replace(':', '/');
    }

    static Target create(Context c, String key) throws Exception {
        boolean shot = DIR_SHOT.equals(key);
        String mime = shot ? "image/png" : "video/mp4";
        String name = (shot ? "Shot_" : "Screen_")
                + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date())
                + (shot ? ".png" : ".mp4");
        ContentResolver cr = c.getContentResolver();
        Target t = new Target();
        t.mime = mime;

        String tree = prefs(c).getString(key, null);
        if (tree != null) {
            try {
                Uri treeUri = Uri.parse(tree);
                Uri parent = DocumentsContract.buildDocumentUriUsingTree(
                        treeUri, DocumentsContract.getTreeDocumentId(treeUri));
                t.uri = DocumentsContract.createDocument(cr, parent, mime, name);
                t.where = label(c, key);
            } catch (Exception e) {
                t.uri = null; // folder deleted or access revoked: fall back to the default folder
            }
        }
        if (t.uri == null) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, defaultPath(key));
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri base = shot
                    ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            t.uri = cr.insert(base, cv);
            t.mediaStore = true;
            t.where = defaultPath(key);
        }
        if (t.uri == null) throw new IllegalStateException("فایل ساخته نشد");
        return t;
    }

    static void finish(Context c, Target t, boolean ok) {
        ContentResolver cr = c.getContentResolver();
        try {
            if (!ok) {
                if (t.mediaStore) cr.delete(t.uri, null, null);
                else DocumentsContract.deleteDocument(cr, t.uri);
                return;
            }
            if (t.mediaStore) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
                cr.update(t.uri, cv, null, null);
            }
            prefs(c).edit().putString(LAST, t.uri.toString()).putString(LAST_MIME, t.mime).apply();
        } catch (Exception ignored) {
        }
    }

    static Uri last(Context c) {
        String s = prefs(c).getString(LAST, null);
        return s == null ? null : Uri.parse(s);
    }

    static String lastMime(Context c) {
        return prefs(c).getString(LAST_MIME, "image/png");
    }
}
