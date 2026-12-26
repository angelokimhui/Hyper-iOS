package com.angelokimhui.hyperios;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * Finds and downloads the newest runtime-ikernel-* prerelease from this repository's
 * GitHub Releases (asset hyper-ios-ikernel-*.tar.gz). The tarball is only a transport:
 * install-runtime.sh re-validates its manifest, archive entries and iKernel sha256.
 */
final class RuntimeReleaseFetcher {
    static final String REPO = "angelokimhui/Hyper-iOS";
    static final String RELEASES_URL =
            "https://api.github.com/repos/" + REPO + "/releases?per_page=30";
    static final String TAG_PREFIX = "runtime-ikernel-";
    static final String PREFERRED_TAG = "runtime-ikernel-main";
    static final long MAX_BYTES = 64L * 1024 * 1024;

    private RuntimeReleaseFetcher() {}

    static final class Release {
        final String tag;
        final String publishedAt;
        final String assetName;
        final String assetUrl;
        final String assetDigest;
        final long assetSize;

        Release(String tag, String publishedAt, String assetName, String assetUrl,
                String assetDigest, long assetSize) {
            this.tag = tag;
            this.publishedAt = publishedAt;
            this.assetName = assetName;
            this.assetUrl = assetUrl;
            this.assetDigest = assetDigest;
            this.assetSize = assetSize;
        }
    }

    interface Progress {
        void onProgress(long done, long total);
    }

    static Release latest() throws Exception {
        HttpURLConnection connection = open(RELEASES_URL, "application/vnd.github+json");
        try {
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new IOException("GitHub API returned HTTP " + code);
            }
            String body;
            try (InputStream in = connection.getInputStream()) {
                body = readAll(in, 4 * 1024 * 1024);
            }
            JSONArray releases = new JSONArray(body);
            Release best = null;
            String bestTime = "";
            for (int i = 0; i < releases.length(); i++) {
                JSONObject release = releases.optJSONObject(i);
                if (release == null || release.optBoolean("draft", false)) {
                    continue;
                }
                String tag = release.optString("tag_name", "");
                if (!tag.startsWith(TAG_PREFIX)) {
                    continue;
                }
                JSONArray assets = release.optJSONArray("assets");
                if (assets == null) {
                    continue;
                }
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.optJSONObject(j);
                    if (asset == null) {
                        continue;
                    }
                    String name = asset.optString("name", "");
                    if (!name.startsWith("hyper-ios-ikernel-") || !name.endsWith(".tar.gz")) {
                        continue;
                    }
                    String url = asset.optString("browser_download_url", "");
                    if (url.isEmpty()) {
                        continue;
                    }
                    // The publish workflow updates runtime-ikernel-main in place; the
                    // asset's updated_at changes while the release's published_at does not.
                    String stamp = asset.optString("updated_at", "");
                    if (stamp.isEmpty()) {
                        stamp = release.optString("updated_at", release.optString("published_at", ""));
                    }
                    Release candidate = new Release(
                            tag,
                            stamp,
                            name,
                            url,
                            asset.optString("digest", ""),
                            asset.optLong("size", -1));
                    boolean preferred = PREFERRED_TAG.equals(tag);
                    boolean bestPreferred = best != null && PREFERRED_TAG.equals(best.tag);
                    if (best == null
                            || (preferred && !bestPreferred)
                            || (preferred == bestPreferred && candidate.publishedAt.compareTo(bestTime) > 0)) {
                        best = candidate;
                        bestTime = stamp;
                    }
                }
            }
            return best;
        } finally {
            connection.disconnect();
        }
    }

    static void download(Release release, File destination, Progress progress) throws Exception {
        if (release.assetSize > MAX_BYTES) {
            throw new IOException("runtime asset is larger than the 64 MiB safety limit");
        }
        HttpURLConnection connection = open(release.assetUrl, "application/octet-stream");
        try {
            int code = connection.getResponseCode();
            if (code != 200) {
                throw new IOException("runtime download returned HTTP " + code);
            }
            long total = connection.getContentLengthLong();
            if (total <= 0) {
                total = release.assetSize;
            }
            if (total > MAX_BYTES) {
                throw new IOException("runtime asset is larger than the 64 MiB safety limit");
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long done = 0;
            long lastReport = 0;
            byte[] buffer = new byte[65536];
            try (InputStream in = connection.getInputStream();
                 FileOutputStream out = new FileOutputStream(destination)) {
                int read;
                while ((read = in.read(buffer)) > 0) {
                    done += read;
                    if (done > MAX_BYTES) {
                        throw new IOException("runtime asset exceeds the 64 MiB safety limit");
                    }
                    out.write(buffer, 0, read);
                    digest.update(buffer, 0, read);
                    if (progress != null && done - lastReport >= 256 * 1024) {
                        lastReport = done;
                        progress.onProgress(done, total);
                    }
                }
            }
            if (progress != null) {
                progress.onProgress(done, total > 0 ? total : done);
            }
            if (release.assetSize > 0 && done != release.assetSize) {
                throw new IOException("runtime asset size mismatch (expected " + release.assetSize
                        + ", got " + done + ")");
            }
            if (release.assetDigest != null && release.assetDigest.startsWith("sha256:")) {
                String expected = release.assetDigest.substring("sha256:".length());
                String actual = hex(digest.digest());
                if (!actual.equalsIgnoreCase(expected)) {
                    throw new IOException("runtime asset sha256 mismatch");
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection open(String url, String accept) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("User-Agent", "Hyper-iOS/0.2.4 (Android)");
        connection.setRequestProperty("Accept", accept);
        if (url.startsWith("https://api.github.com/")) {
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        }
        return connection;
    }

    private static String readAll(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) > 0) {
            if (out.size() + read > limit) {
                throw new IOException("GitHub API response too large");
            }
            out.write(buffer, 0, read);
        }
        return out.toString(StandardCharsets.UTF_8.name());
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b & 0xff));
        }
        return sb.toString();
    }
}
