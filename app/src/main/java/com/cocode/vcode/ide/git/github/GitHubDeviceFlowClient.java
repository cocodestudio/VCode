package com.cocode.vcode.ide.git.github;

import com.cocode.vcode.ide.core.platform.concurrency.IdeScheduler;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Client implementing the GitHub OAuth 2.0 Device Authorization Flow (RFC 8628).
 */
public class GitHubDeviceFlowClient {

    public static final String CLIENT_ID = "Ov23li6GbHl3HBgK3EEG";
    public static final String ERROR_RATE_LIMITED = "rate_limited";
    public static final String ERROR_SERVER_UNAVAILABLE = "server_unavailable";
    public static final String ERROR_NETWORK = "network_error";

    private static final String BASE_URL = "https://github.com/login/device/code";
    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 15_000;

    public void requestDeviceCode(DeviceCodeCallback callback) {
        IdeScheduler.getInstance().runOnNetwork(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(BASE_URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                conn.setRequestProperty("User-Agent", "VCode-IDE");
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                conn.setDoOutput(true);

                byte[] bodyBytes = ("client_id=" + CLIENT_ID + "&scope=repo%20write%3Apublic_key%20gist").getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bodyBytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bodyBytes);
                }

                int statusCode = conn.getResponseCode();
                String response = readResponse(conn, statusCode).trim();

                if (!response.startsWith("{")) {
                    if (statusCode == 429) {
                        postError(callback, ERROR_RATE_LIMITED);
                    } else if (statusCode >= 500) {
                        postError(callback, ERROR_SERVER_UNAVAILABLE);
                    } else {
                        postError(callback, ERROR_NETWORK);
                    }
                    return;
                }

                JSONObject obj = new JSONObject(response);

                if (obj.has("error")) {
                    String err = obj.optString("error", "");
                    if ("slow_down".equals(err) || "rate_limit_exceeded".equals(err)) {
                        postError(callback, ERROR_RATE_LIMITED);
                    } else {
                        postError(callback, ERROR_SERVER_UNAVAILABLE);
                    }
                    return;
                }

                DeviceCodeResponse res = new DeviceCodeResponse(
                        obj.getString("device_code"),
                        obj.getString("user_code"),
                        obj.optString("verification_uri_complete", obj.optString("verification_uri", "https://github.com/login/device")),
                        obj.getInt("expires_in"),
                        obj.getInt("interval")
                );

                IdeScheduler.getInstance().runOnUi(() -> callback.onSuccess(res));

            } catch (IOException e) {
                postError(callback, ERROR_NETWORK);
            } catch (Exception e) {
                postError(callback, ERROR_SERVER_UNAVAILABLE);
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        });
    }

    private void postError(DeviceCodeCallback callback, String error) {
        IdeScheduler.getInstance().runOnUi(() -> callback.onError(error));
    }

    public void pollForToken(String deviceCode, int initialInterval, AtomicBoolean isCancelled, TokenPollListener listener) {
        IdeScheduler.getInstance().runOnNetwork(() -> {
            int interval = initialInterval;
            long startTime = System.currentTimeMillis();
            long expiryTime = startTime + (900 * 1000); // Default to 15m if not specified, though loop will cancel on expired_token from API anyway

            IdeScheduler scheduler = IdeScheduler.getInstance();

            while (!isCancelled.get()) {
                if (System.currentTimeMillis() > expiryTime) {
                    scheduler.runOnUi(listener::onExpired);
                    return;
                }

                try {
                    Thread.sleep(interval * 1000L);
                } catch (InterruptedException e) {
                    return;
                }

                if (isCancelled.get()) return;

                try {
                    URL url = new URL(TOKEN_URL);
                    HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setRequestProperty("Accept", "application/json");
                    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    conn.setDoOutput(true);

                    String body = "client_id=" + CLIENT_ID +
                            "&device_code=" + deviceCode +
                            "&grant_type=urn:ietf:params:oauth:grant-type:device_code";

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                    }

                    String response = readResponse(conn, conn.getResponseCode()).trim();
                    if (!response.startsWith("{")) {
                        continue;
                    }
                    JSONObject obj = new JSONObject(response);

                    if (obj.has("error")) {
                        String error = obj.getString("error");
                        if ("authorization_pending".equals(error)) {
                            // Keep polling
                            continue;
                        } else if ("slow_down".equals(error)) {
                            interval += 5;
                            continue;
                        } else if ("expired_token".equals(error)) {
                            scheduler.runOnUi(listener::onExpired);
                            return;
                        } else if ("access_denied".equals(error)) {
                            scheduler.runOnUi(listener::onDenied);
                            return;
                        } else {
                            scheduler.runOnUi(() -> listener.onError(error));
                            return;
                        }
                    } else if (obj.has("access_token")) {
                        String token = obj.getString("access_token");
                        scheduler.runOnUi(() -> listener.onSuccess(token));
                        return;
                    }

                } catch (Exception e) {
                    scheduler.runOnUi(() -> listener.onError(e.getMessage()));
                    return;
                }
            }
        });
    }

    private String readResponse(HttpURLConnection conn, int statusCode) throws IOException {
        InputStream is = (statusCode >= 200 && statusCode < 300)
                ? conn.getInputStream() : conn.getErrorStream();
        if (is == null) return "{}";

        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    public interface DeviceCodeCallback {
        void onSuccess(DeviceCodeResponse response);

        void onError(String error);
    }

    public interface TokenPollListener {
        void onSuccess(String accessToken);

        void onExpired();

        void onDenied();

        void onError(String error);
    }

    public static class DeviceCodeResponse {
        public final String deviceCode;
        public final String userCode;
        public final String verificationUriComplete;
        public final int expiresInSeconds;
        public final int intervalSeconds;

        public DeviceCodeResponse(String deviceCode, String userCode, String verificationUriComplete, int expiresInSeconds, int intervalSeconds) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUriComplete = verificationUriComplete;
            this.expiresInSeconds = expiresInSeconds;
            this.intervalSeconds = intervalSeconds;
        }
    }
}
