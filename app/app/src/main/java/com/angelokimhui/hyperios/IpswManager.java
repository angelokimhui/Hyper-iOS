package com.angelokimhui.hyperios;

import android.app.DownloadManager;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;

import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Pinned iDroid default firmware (iPhone 14, iOS 27.2.1, build 24B156) and helpers to
 * download it into the phone's normal shared Download folder and verify it there.
 * The IPSW is never stored in app-private storage, git or releases.
 */
final class IpswManager {
    static final String DEVICE = "iPhone14,7";
    static final String DEVICE_NAME = "iPhone 14";
    static final String VERSION = "27.2.1";
    static final String BUILD = "24B156";
    static final String FILE_NAME = "iPhone14,7_27.2.1_24B156_Restore.ipsw";
    static final String URL =
            "https://updates.cdn-apple.com/2026FallFCS/c88fcdd7-5c0b-4f57-81f3-42fc081327fc/"
                    + "iPhone14,7_27.2.1_24B156_Restore.ipsw";
    static final long SIZE_BYTES = 11435790353L;
    static final String SHA256 = "ebff2c5b5f11cf3d77fae9e1e3d245548e46b741cfc39d121ba1f1e87f56f854";

    private static final String PREFS = "hyper_ios_ipsw";
    private static final String KEY_DOWNLOAD_ID = "download_id";
    private static final String KEY_VERIFIED = "verified_sha256";

    private IpswManager() {}

    static final class Cached {
        final Uri uri;
        final long size;
        final String relativePath;

        Cached(Uri uri, long size, String relativePath) {
            this.uri = uri;
            this.size = size;
            this.relativePath = relativePath;
        }

        boolean sizeMatches() {
            return size == SIZE_BYTES;
        }
    }

    enum State { ACTIVE, SUCCESS, FAILED, MISSING }

    static final class DownloadStatus {
        State state = State.MISSING;
        int status;
        int reason;
        long downloaded;
        long total = SIZE_BYTES;
    }

    static final class VerifyResult {
        final boolean ok;
        final String actual;
        final String error;

        VerifyResult(boolean ok, String actual, String error) {
            this.ok = ok;
            this.actual = actual;
            this.error = error;
        }
    }

    interface Progress {
        void onProgress(long done, long total);
    }

    /** Finds the pinned IPSW in the shared Download collection, preferring a size match. */
    static Cached findCached(Context context) {
        Uri collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        String[] projection = {
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
                MediaStore.Downloads.RELATIVE_PATH
        };
        Cached best = null;
        try (Cursor cursor = context.getContentResolver().query(
                collection, projection,
                MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{FILE_NAME}, null)) {
            if (cursor != null) {
                int idCol = cursor.getColumnIndex(MediaStore.Downloads._ID);
                int sizeCol = cursor.getColumnIndex(MediaStore.Downloads.SIZE);
                int relCol = cursor.getColumnIndex(MediaStore.Downloads.RELATIVE_PATH);
                while (cursor.moveToNext()) {
                    if (idCol < 0 || sizeCol < 0) {
                        continue;
                    }
                    String relative = relCol >= 0 ? cursor.getString(relCol) : null;
                    if (relative != null && !relative.isEmpty()
                            && !relative.startsWith(Environment.DIRECTORY_DOWNLOADS)) {
                        continue;
                    }
                    long id = cursor.getLong(idCol);
                    long size = cursor.getLong(sizeCol);
                    Uri uri = ContentUris.withAppendedId(collection, id);
                    Cached candidate = new Cached(uri, size, relative);
                    if (best == null
                            || Math.abs(size - SIZE_BYTES) < Math.abs(best.size - SIZE_BYTES)) {
                        best = candidate;
                    }
                }
            }
        } catch (Exception ignored) {
            // Querying Downloads can fail on unusual providers; treat as not cached.
        }
        return best;
    }

    static long availableBytes(Context context) {
        try {
            StatFs stat = new StatFs(Environment.getExternalStorageDirectory().getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception ignored) {
            try {
                StatFs stat = new StatFs(context.getFilesDir().getAbsolutePath());
                return stat.getAvailableBytes();
            } catch (Exception ignoredToo) {
                return -1;
            }
        }
    }

    static long enqueueDownload(Context context) {
        DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null) {
            return -1;
        }
        DownloadManager.Request request = new DownloadManager.Request(Uri.parse(URL));
        request.setTitle(FILE_NAME);
        request.setDescription("Hyper iOS firmware: iOS " + VERSION + " (" + BUILD + ") for " + DEVICE_NAME);
        request.setMimeType("application/octet-stream");
        request.setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
        request.setAllowedOverMetered(true);
        request.setAllowedOverRoaming(false);
        request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, FILE_NAME);
        try {
            return manager.enqueue(request);
        } catch (Exception ignored) {
            return -1;
        }
    }

    static DownloadStatus queryDownload(Context context, long id) {
        DownloadStatus result = new DownloadStatus();
        DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager == null || id < 0) {
            result.state = State.MISSING;
            return result;
        }
        try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) {
                result.state = State.MISSING;
                return result;
            }
            int statusCol = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS);
            int bytesCol = cursor.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR);
            int totalCol = cursor.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES);
            int reasonCol = cursor.getColumnIndex(DownloadManager.COLUMN_REASON);
            result.status = statusCol >= 0 ? cursor.getInt(statusCol) : 0;
            result.downloaded = bytesCol >= 0 ? cursor.getLong(bytesCol) : 0;
            result.total = totalCol >= 0 ? cursor.getLong(totalCol) : -1;
            if (result.total <= 0) {
                result.total = SIZE_BYTES;
            }
            result.reason = reasonCol >= 0 ? cursor.getInt(reasonCol) : 0;
            if (result.status == DownloadManager.STATUS_SUCCESSFUL) {
                result.state = State.SUCCESS;
                result.downloaded = SIZE_BYTES;
                result.total = SIZE_BYTES;
            } else if (result.status == DownloadManager.STATUS_FAILED) {
                result.state = State.FAILED;
            } else {
                result.state = State.ACTIVE;
            }
        } catch (Exception e) {
            result.state = State.FAILED;
            result.reason = -1;
        }
        return result;
    }

    static void removeDownload(Context context, long id) {
        DownloadManager manager = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
        if (manager != null && id >= 0) {
            try {
                manager.remove(id);
            } catch (Exception ignored) {
                // Nothing else we can do from the app.
            }
        }
    }

    static String failureText(int reason) {
        if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) {
            return "Not enough free space in Downloads.";
        }
        if (reason == DownloadManager.ERROR_FILE_ALREADY_EXISTS) {
            return "A file with this name already exists in Downloads.";
        }
        if (reason == DownloadManager.ERROR_HTTP_DATA_ERROR
                || reason == DownloadManager.ERROR_UNHANDLED_HTTP_CODE) {
            return "Apple's CDN refused or interrupted the download (HTTP error).";
        }
        if (reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS) {
            return "Too many redirects from Apple's CDN.";
        }
        if (reason == DownloadManager.ERROR_DEVICE_NOT_FOUND) {
            return "Storage volume is not available.";
        }
        return "Download failed (reason " + reason + ").";
    }

    static VerifyResult verify(Context context, Uri uri, Progress progress) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            return new VerifyResult(false, "", "SHA-256 is unavailable");
        }
        long done = 0;
        long lastReport = 0;
        byte[] buffer = new byte[1 << 20];
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) {
                return new VerifyResult(false, "", "cannot open the IPSW in Downloads");
            }
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
                done += read;
                if (progress != null && done - lastReport >= (64L << 20)) {
                    lastReport = done;
                    progress.onProgress(done, SIZE_BYTES);
                }
            }
        } catch (Exception e) {
            String message = e.getMessage() == null ? e.toString() : e.getMessage();
            return new VerifyResult(false, "", message);
        }
        if (progress != null) {
            progress.onProgress(done, SIZE_BYTES);
        }
        byte[] hash = digest.digest();
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            hex.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        String actual = hex.toString();
        return new VerifyResult(actual.equalsIgnoreCase(SHA256), actual, null);
    }

    static long savedDownloadId(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_DOWNLOAD_ID, -1);
    }

    static void saveDownloadId(Context context, long id) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_DOWNLOAD_ID, id).apply();
    }

    static void clearDownloadId(Context context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_DOWNLOAD_ID).apply();
    }

    static boolean isVerified(Context context, Uri uri) {
        String expected = uri == null ? "" : SHA256 + " " + uri;
        return !expected.isEmpty() && expected.equals(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_VERIFIED, ""));
    }

    static void setVerified(Context context, Uri uri, boolean verified) {
        String value = verified && uri != null ? SHA256 + " " + uri : "";
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_VERIFIED, value).apply();
    }

    static String humanBytes(long bytes) {
        if (bytes < 0) {
            return "unknown";
        }
        double gib = bytes / (1024.0 * 1024.0 * 1024.0);
        if (gib >= 1.0) {
            return String.format(Locale.US, "%.1f GiB", gib);
        }
        double mib = bytes / (1024.0 * 1024.0);
        return String.format(Locale.US, "%.0f MiB", mib);
    }
}
