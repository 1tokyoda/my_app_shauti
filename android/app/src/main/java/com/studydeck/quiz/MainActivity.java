package com.studydeck.quiz;

import android.app.Activity;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import androidx.core.content.FileProvider;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private WebView webView;
    private WebView printWebView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile boolean isDownloading = false;
    private long lastBackPressTime = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        webView.addJavascriptInterface(new UpdaterBridge(), "AndroidUpdater");
        webView.addJavascriptInterface(new ExporterBridge(), "AndroidExporter");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    return true;
                }
                return false;
            }
        });

        webView.loadUrl("file:///android_asset/index.html");
        setContentView(webView);
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            webView.evaluateJavascript(
                "(function(){ return (window.__handleBackPress && window.__handleBackPress()) ? 'true' : 'false'; })()",
                value -> {
                    if ("\"true\"".equals(value) || "true".equals(value)) {
                        return;
                    }
                    long now = System.currentTimeMillis();
                    if (now - lastBackPressTime < 2000) {
                        lastBackPressTime = 0;
                        moveTaskToBack(true);
                    } else {
                        lastBackPressTime = now;
                        Toast.makeText(MainActivity.this, "再按一次返回桌面", Toast.LENGTH_SHORT).show();
                    }
                }
            );
        } else {
            super.onBackPressed();
        }
    }

    private void evalJs(final String js) {
        mainHandler.post(() -> {
            if (webView != null) {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private String escapeJs(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ");
    }

    private class ExporterBridge {
        @JavascriptInterface
        public boolean canExport() {
            return true;
        }

        @JavascriptInterface
        public void exportTextFile(final String filename, final String mimeType, final String content) {
            new Thread(() -> {
                OutputStream out = null;
                try {
                    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
                    String safeName = (filename == null || filename.trim().isEmpty()) ? "notes.md" : filename.trim();
                    String safeMime = (mimeType == null || mimeType.trim().isEmpty()) ? "application/octet-stream" : mimeType.trim();

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                        values.put(MediaStore.Downloads.MIME_TYPE, safeMime);
                        values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Shuati");
                        Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                        if (uri == null) throw new Exception("无法创建下载文件");
                        out = getContentResolver().openOutputStream(uri);
                        if (out == null) throw new Exception("无法写入下载文件");
                        out.write(bytes);
                        out.flush();
                        mainHandler.post(() -> Toast.makeText(
                            MainActivity.this,
                            "已保存到下载/Shuati/" + safeName,
                            Toast.LENGTH_LONG
                        ).show());
                    } else {
                        File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Shuati");
                        if (!dir.exists()) dir.mkdirs();
                        File file = new File(dir, safeName);
                        out = new FileOutputStream(file);
                        out.write(bytes);
                        out.flush();
                        mainHandler.post(() -> Toast.makeText(
                            MainActivity.this,
                            "已保存：" + file.getAbsolutePath(),
                            Toast.LENGTH_LONG
                        ).show());
                    }
                    evalJs("window.__onExportDone && window.__onExportDone(\"" + escapeJs(safeName) + "\");");
                } catch (Exception e) {
                    evalJs("window.__onExportError && window.__onExportError(\"" + escapeJs(e.getMessage()) + "\");");
                } finally {
                    try { if (out != null) out.close(); } catch (Exception ignored) {}
                }
            }).start();
        }

        @JavascriptInterface
        public void exportPdf(final String htmlContent, final String jobName) {
            mainHandler.post(() -> {
                try {
                    printWebView = new WebView(MainActivity.this);
                    printWebView.setWebViewClient(new WebViewClient() {
                        @Override
                        public void onPageFinished(WebView view, String url) {
                            PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                            if (pm != null) {
                                String safeJob = (jobName == null || jobName.trim().isEmpty()) ? "机器学习知识点复习库" : jobName.trim();
                                PrintDocumentAdapter adapter = view.createPrintDocumentAdapter(safeJob);
                                PrintAttributes attrs = new PrintAttributes.Builder()
                                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                    .build();
                                pm.print(safeJob, adapter, attrs);
                            }
                        }
                    });
                    printWebView.loadDataWithBaseURL(null, htmlContent, "text/html", "UTF-8", null);
                } catch (Exception e) {
                    evalJs("window.__onExportError && window.__onExportError(\"" + escapeJs(e.getMessage()) + "\");");
                }
            });
        }
    }

    private class UpdaterBridge {
        @JavascriptInterface
        public boolean canInstallInApp() {
            return true;
        }

        @JavascriptInterface
        public void downloadAndInstall(final String apkUrl) {
            if (isDownloading) return;
            if (apkUrl == null || !(apkUrl.startsWith("https://") || apkUrl.startsWith("http://"))) {
                evalJs("window.__onApkError && window.__onApkError(\"下载地址无效\");");
                return;
            }
            isDownloading = true;
            new Thread(() -> {
                HttpURLConnection conn = null;
                InputStream in = null;
                FileOutputStream out = null;
                try {
                    String currentUrl = apkUrl;
                    int redirects = 0;
                    while (redirects < 6) {
                        URL url = new URL(currentUrl);
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(15000);
                        conn.setReadTimeout(30000);
                        conn.setRequestProperty("User-Agent", "ShuatiApp/2.4");
                        int code = conn.getResponseCode();
                        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            if (loc == null || loc.isEmpty()) {
                                throw new Exception("跳转地址为空");
                            }
                            currentUrl = loc;
                            redirects++;
                            continue;
                        }
                        if (code < 200 || code >= 300) {
                            throw new Exception("HTTP " + code);
                        }
                        break;
                    }

                    int total = conn.getContentLength();
                    File outFile = new File(getCacheDir(), "update.apk");
                    if (outFile.exists()) outFile.delete();

                    in = new BufferedInputStream(conn.getInputStream());
                    out = new FileOutputStream(outFile);
                    byte[] buf = new byte[8192];
                    long downloaded = 0;
                    int len;
                    int lastPercent = -1;
                    long lastEmit = 0;

                    while ((len = in.read(buf)) != -1) {
                        out.write(buf, 0, len);
                        downloaded += len;
                        long now = System.currentTimeMillis();
                        int pct = (total > 0) ? (int) Math.min(100, (downloaded * 100L) / total) : -1;
                        if (pct != lastPercent || now - lastEmit > 250) {
                            lastPercent = pct;
                            lastEmit = now;
                            evalJs("window.__onApkProgress && window.__onApkProgress(" + pct + "," + downloaded + "," + total + ");");
                        }
                    }
                    out.flush();
                    evalJs("window.__onApkProgress && window.__onApkProgress(100," + downloaded + "," + (total > 0 ? total : downloaded) + ");");
                    mainHandler.post(() -> installApk(outFile));
                } catch (Exception e) {
                    evalJs("window.__onApkError && window.__onApkError(\"" + escapeJs(e.getMessage()) + "\");");
                } finally {
                    isDownloading = false;
                    try { if (out != null) out.close(); } catch (Exception ignored) {}
                    try { if (in != null) in.close(); } catch (Exception ignored) {}
                    if (conn != null) conn.disconnect();
                }
            }).start();
        }
    }

    private void installApk(File apkFile) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !getPackageManager().canRequestPackageInstalls()) {
                Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                permIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(permIntent);
                evalJs("window.__onApkNeedPermission && window.__onApkNeedPermission();");
                return;
            }
            Uri apkUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            evalJs("window.__onApkReady && window.__onApkReady();");
        } catch (Exception e) {
            evalJs("window.__onApkError && window.__onApkError(\"" + escapeJs("调起安装失败: " + e.getMessage()) + "\");");
        }
    }
}
