package com.xinyv.median;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.app.DownloadManager;
import android.webkit.WebView;

import org.json.JSONObject;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.xinyv.median.ByteFormat.humanBytes;

/**
 * Download request-header, filename and status formatting helpers.
 *
 * Extracted from MainActivity (phase 2 / restrained split). All state it needs
 * is exposed through {@link Host}; the rest are same-package static utilities
 * (NetworkSecurity, DownloadStore, DownloadCenterPolicy, ByteFormat, ...).
 * MainActivity keeps one-line delegates so existing call sites are unchanged.
 */
final class DownloadToolkit {
    interface Host {
        DownloadStore downloads();
        SharedPreferences prefs();
        DownloadManager downloadManager();
    }

    private final Host host;

    DownloadToolkit(Host host) {
        this.host = host;
    }

    Map<String, String> downloadContextHeaders(WebView source, String downloadUrl) {
        HashMap<String, String> headers = new HashMap<String, String>();
        String pageUrl = source == null || source.getUrl() == null ? "" : source.getUrl();
        try {
            URL page = NetworkSecurity.parseHttpUrl(pageUrl);
            URL download = NetworkSecurity.parseHttpUrl(downloadUrl);
            if (NetworkSecurity.sameOrigin(page, download)) headers.put("Referer", page.toString());
            else if (!"https".equalsIgnoreCase(page.getProtocol()) || "https".equalsIgnoreCase(download.getProtocol())) {
                String origin = page.getProtocol() + "://" + page.getHost();
                int port = page.getPort();
                if (port >= 0 && port != page.getDefaultPort()) origin += ":" + port;
                headers.put("Referer", origin + "/");
            }
        } catch (Exception ignored) {}
        return headers;
    }

    String uniqueDownloadName(String requested) {
        String name = DownloadFileTypes.sanitize(requested);
        if (name.length() == 0) name = "download.bin";
        HashSet<String> used = new HashSet<String>();
        for (DownloadStore.Item item : host.downloads().getAll()) used.add(item.filename.toLowerCase(Locale.US));
        if (!used.contains(name.toLowerCase(Locale.US))) return name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String extension = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i <= 999; i++) {
            String candidate = base + " (" + i + ")" + extension;
            if (!used.contains(candidate.toLowerCase(Locale.US))) return candidate;
        }
        return base + '-' + System.currentTimeMillis() + extension;
    }

    String downloadHeadersJson(Map<String, String> headers) {
        JSONObject object = new JSONObject();
        if (headers == null) return object.toString();
        for (Map.Entry<String, String> header : headers.entrySet()) {
            String name = header.getKey() == null ? "" : header.getKey().trim();
            String value = header.getValue() == null ? "" : header.getValue();
            if (!NetworkSecurity.validHeader(name, value) || NetworkSecurity.isForbiddenRequestHeader(name) ||
                    NetworkSecurity.isCredentialHeader(name) || "user-agent".equalsIgnoreCase(name)) continue;
            try { object.put(name, value); } catch (Exception ignored) {}
        }
        return object.toString();
    }

    String downloadPolicySummary() {
        ArrayList<String> parts = new ArrayList<String>();
        if (host.prefs().getBoolean("download_wifi_only", false)) parts.add("仅非计费网络"); else parts.add("允许移动网络");
        if (host.prefs().getBoolean("download_allow_roaming", false)) parts.add("允许漫游");
        if (host.prefs().getBoolean("download_charging_only", false)) parts.add("仅充电时");
        parts.add("Median 单连接下载");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) { if (i > 0) out.append(" · "); out.append(parts.get(i)); }
        return out.toString();
    }

    String downloadStatusSummary(long id) {
        DownloadStore.Item item = host.downloads().get(id);
        if (item != null && item.isAdaptive()) return adaptiveDownloadStatus(item);
        DownloadManager manager = host.downloadManager();
        if (manager == null) return "状态未知";
        Cursor cursor = null;
        try {
            cursor = manager.query(new DownloadManager.Query().setFilterById(id));
            if (cursor == null || !cursor.moveToFirst()) return "记录已失效";
            return downloadStatusFromCursor(cursor);
        } catch (Exception e) {
            return "状态未知";
        } finally {
            if (cursor != null) cursor.close();
        }
    }

    String adaptiveDownloadStatus(DownloadStore.Item item) {
        if (DownloadStore.STATUS_COMPLETED.equals(item.status)) {
            return "已完成" + (item.totalBytes > 0L ? " · " + humanBytes(item.totalBytes) : "");
        }
        if (DownloadStore.STATUS_FAILED.equals(item.status)) return "失败 · " + (item.reason.length() == 0 ? "未知原因" : item.reason);
        if (DownloadStore.STATUS_CANCELLED.equals(item.status)) return "已取消";
        if (DownloadStore.STATUS_PAUSED.equals(item.status)) return "已暂停" + (item.reason.length() == 0 ? "" : " · " + item.reason);
        if (DownloadStore.STATUS_WAITING.equals(item.status)) return item.reason.length() == 0 ? "等待中" : item.reason;
        if (DownloadStore.STATUS_PENDING.equals(item.status)) return "准备中";
        long percent = DownloadCenterPolicy.progressPermille(item.downloadedBytes, item.totalBytes) / 10L;
        StringBuilder out = new StringBuilder("下载中");
        if (item.totalBytes > 0L) out.append(" · ").append(percent).append('%');
        if (item.bytesPerSecond > 0L) out.append(" · ").append(humanBytes(item.bytesPerSecond)).append("/s");
        return out.toString();
    }

    Map<Long, String> downloadStatusSummaries(List<DownloadStore.Item> downloads, int limit) {
        HashMap<Long, String> result = new HashMap<Long, String>();
        int count = Math.min(limit, downloads == null ? 0 : downloads.size());
        if (count == 0) return result;
        ArrayList<Long> systemIds = new ArrayList<Long>();
        for (int i = 0; i < count; i++) {
            DownloadStore.Item item = downloads.get(i);
            if (item.isAdaptive()) result.put(Long.valueOf(item.id), adaptiveDownloadStatus(item));
            else systemIds.add(Long.valueOf(item.id));
        }
        if (systemIds.size() == 0) return result;
        long[] ids = new long[systemIds.size()];
        for (int i = 0; i < systemIds.size(); i++) ids[i] = systemIds.get(i).longValue();
        DownloadManager manager = host.downloadManager();
        if (manager == null) return result;
        Cursor cursor = null;
        try {
            cursor = manager.query(new DownloadManager.Query().setFilterById(ids));
            if (cursor == null) return result;
            int idColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID);
            while (cursor.moveToNext()) result.put(Long.valueOf(cursor.getLong(idColumn)), downloadStatusFromCursor(cursor));
        } catch (Exception ignored) {
        } finally { if (cursor != null) cursor.close(); }
        return result;
    }

    String downloadStatusFromCursor(Cursor cursor) {
        int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
        long current = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
        long total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
        if (status == DownloadManager.STATUS_SUCCESSFUL) return "已完成" + (total > 0 ? " · " + humanBytes(total) : "");
        if (status == DownloadManager.STATUS_FAILED) return "失败 · " + downloadReason(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)));
        if (status == DownloadManager.STATUS_PAUSED) return "已暂停 · " + downloadReason(cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)));
        if (status == DownloadManager.STATUS_PENDING) return "等待中";
        return "下载中" + (total > 0 ? " · " + (DownloadCenterPolicy.progressPermille(current, total) / 10) + "%" : "");
    }

    Uri downloadedUri(DownloadStore.Item item) {
        if (item == null) return null;
        if (item.isAdaptive()) {
            if (!DownloadStore.STATUS_COMPLETED.equals(item.status) || item.localUri.length() == 0) return null;
            try { return Uri.parse(item.localUri); } catch (RuntimeException ignored) { return null; }
        }
        DownloadManager manager = host.downloadManager();
        return manager == null ? null : manager.getUriForDownloadedFile(item.id);
    }

    String downloadReason(int reason) {
        if (reason == DownloadManager.PAUSED_WAITING_TO_RETRY) return "等待重试";
        if (reason == DownloadManager.PAUSED_WAITING_FOR_NETWORK) return "等待网络";
        if (reason == DownloadManager.PAUSED_QUEUED_FOR_WIFI) return "等待非计费网络";
        if (reason == DownloadManager.PAUSED_UNKNOWN) return "未知原因";
        if (reason == DownloadManager.ERROR_CANNOT_RESUME) return "无法续传";
        if (reason == DownloadManager.ERROR_DEVICE_NOT_FOUND) return "存储不可用";
        if (reason == DownloadManager.ERROR_FILE_ALREADY_EXISTS) return "文件已存在";
        if (reason == DownloadManager.ERROR_FILE_ERROR) return "文件错误";
        if (reason == DownloadManager.ERROR_HTTP_DATA_ERROR) return "HTTP 数据错误";
        if (reason == DownloadManager.ERROR_INSUFFICIENT_SPACE) return "空间不足";
        if (reason == DownloadManager.ERROR_TOO_MANY_REDIRECTS) return "重定向过多";
        if (reason >= 400 && reason <= 599) return "HTTP " + reason;
        return "代码 " + reason;
    }
}
