package com.iternio.abrpapp.aivi;

import android.content.Context;
import android.os.Build;

import com.facebook.react.modules.network.OkHttpClientFactory;
import com.facebook.react.modules.network.OkHttpClientProvider;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import okio.Okio;

/**
 * Local ABRP telemetry bridge.
 *
 * ABRP 7.1.7 already opens an SSE subscription to /2/tlm?vehicleIds=... and then feeds
 * those points through its normal processMessageQueue -> updateVehicleTelemetry path.
 * We replace only that stream with locally generated SOC points, so no telemetry token,
 * companion APK or upload to Iternio is needed for battery percentage.
 */
public final class AiviDirectTelemetry {
    private static final long UPDATE_INTERVAL_MS = 2_000L;

    // Proof-of-concept value for BlueStacks / normal Android emulators. Change this to
    // 41.0 or 18.0 for the reducer/planner test without needing BYD hardware.
    public static final double EMULATOR_TEST_SOC = 73.0;

    private static final Pattern VEHICLE_IDS = Pattern.compile("(?:[?&])vehicleIds=([^&#]+)");
    private static volatile boolean installed;

    private AiviDirectTelemetry() {}

    public static synchronized void install(Context context) {
        if (installed) return;
        final Context app = context.getApplicationContext();

        OkHttpClientProvider.setOkHttpClientFactory(new OkHttpClientFactory() {
            @Override public OkHttpClient createNewNetworkModuleClient() {
                return OkHttpClientProvider.createClientBuilder(app)
                        .addInterceptor(new TelemetryInterceptor(app))
                        .build();
            }
        });
        installed = true;
    }

    private static final class TelemetryInterceptor implements Interceptor {
        private final Context context;

        TelemetryInterceptor(Context context) {
            this.context = context;
        }

        @Override public Response intercept(Chain chain) throws IOException {
            Request request = chain.request();
            String url = request.url().toString();
            if (!isTelemetryStream(request, url)) {
                return proceedWithOfflineCache(chain, request, url);
            }

            List<Long> vehicleIds = parseVehicleIds(url);
            if (vehicleIds.isEmpty()) {
                return chain.proceed(request);
            }

            if (vehicleIds.size() != 1) {
                return chain.proceed(request);
            }

            PipedInputStream input = new PipedInputStream(16 * 1024);
            PipedOutputStream output = new PipedOutputStream(input);
            Thread writer = new Thread(new StreamWriter(context, output, vehicleIds),
                    "BYD-ABRP-Telemetry");
            writer.setDaemon(true);
            writer.start();

            BufferedSource source = Okio.buffer(Okio.source(input));
            ResponseBody body = ResponseBody.create(null, -1L, source);
            return new Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .header("Content-Type", "text/event-stream")
                    .header("Cache-Control", "no-cache")
                    .header("Connection", "keep-alive")
                    .body(body)
                    .build();
        }

        private Response proceedWithOfflineCache(Chain chain, Request request, String url) throws IOException {
            if (!isStartupCacheableUrl(url)) {
                return chain.proceed(request);
            }
            String cacheKey = sha256Hex(request.method() + " " + url);
            try {
                Response resp = chain.proceed(request);
                if (resp != null && resp.isSuccessful() && resp.body() != null) {
                    ResponseBody origBody = resp.body();
                    byte[] bytes = origBody.bytes();
                    String contentType = resp.header("Content-Type");
                    writeCache(context, cacheKey, bytes, contentType);
                    BufferedSource replaySource = Okio.buffer(Okio.source(new ByteArrayInputStream(bytes)));
                    ResponseBody replayBody = ResponseBody.create(origBody.contentType(), bytes.length, replaySource);
                    return resp.newBuilder().body(replayBody).build();
                }
                return resp;
            } catch (IOException networkError) {
                CachedEntry cached = readCache(context, cacheKey);
                if (cached != null) {
                    String ct = (cached.contentType != null && !cached.contentType.isEmpty())
                            ? cached.contentType
                            : "application/json; charset=utf-8";
                    BufferedSource source = Okio.buffer(Okio.source(new ByteArrayInputStream(cached.body)));
                    ResponseBody body = ResponseBody.create(null, cached.body.length, source);
                    return new Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .header("Content-Type", ct)
                            .body(body)
                            .build();
                }
                throw networkError;
            }
        }
    }

    private static boolean isStartupCacheableUrl(String url) {
        return url.startsWith("https://accounts.abetterrouteplanner.com/.well-known/openid-configuration")
                || url.startsWith("https://accounts.abetterrouteplanner.com/token")
                || url.startsWith("https://api.iternio.com/1/session/get_session")
                || url.startsWith("https://api.iternio.com/1/session/get_tlm")
                || url.startsWith("https://api.iternio.com/1/vehicles/get_vehicle_data")
                || url.startsWith("https://api.iternio.com/2/vehicle/_list")
                || url.startsWith("https://api.iternio.com/2/app/config")
                || url.startsWith("https://api.iternio.com/2/vehicle-model/");
    }

    private static final class CachedEntry {
        final byte[] body;
        final String contentType;
        CachedEntry(byte[] body, String contentType) {
            this.body = body;
            this.contentType = contentType;
        }
    }

    private static File cacheDir(Context context) {
        File dir = new File(context.getFilesDir(), "byd_tlm_cache");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    private static void writeCache(Context context, String key, byte[] body, String contentType) {
        if (key == null || body == null || body.length == 0) return;
        try {
            File dir = cacheDir(context);
            File bodyFile = new File(dir, key + ".bin");
            try (FileOutputStream fos = new FileOutputStream(bodyFile)) {
                fos.write(body);
            }
            if (contentType != null && !contentType.isEmpty()) {
                File ctFile = new File(dir, key + ".ct");
                try (FileOutputStream fos = new FileOutputStream(ctFile)) {
                    fos.write(contentType.getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Throwable ignored) {}
    }

    private static CachedEntry readCache(Context context, String key) {
        if (key == null) return null;
        try {
            File dir = cacheDir(context);
            File bodyFile = new File(dir, key + ".bin");
            if (!bodyFile.isFile() || bodyFile.length() <= 0) return null;
            byte[] body = readAllBytes(bodyFile);
            String ct = null;
            File ctFile = new File(dir, key + ".ct");
            if (ctFile.isFile() && ctFile.length() > 0 && ctFile.length() < 256) {
                ct = new String(readAllBytes(ctFile), StandardCharsets.UTF_8).trim();
            }
            return new CachedEntry(body, ct);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] readAllBytes(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) >= 0) {
                if (n > 0) baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private static String sha256Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static final class StreamWriter implements Runnable {
        private final Context context;
        private final PipedOutputStream output;
        private final List<Long> vehicleIds;

        StreamWriter(Context context, PipedOutputStream output, List<Long> vehicleIds) {
            this.context = context;
            this.output = output;
            this.vehicleIds = vehicleIds;
        }

        @Override public void run() {
            try {
                // An SSE comment opens the stream immediately even if the BYD provider is not ready yet.
                writeUtf8(": byd direct telemetry\n\n");
                while (!Thread.currentThread().isInterrupted()) {
                    SocReading reading = readSoc(context);
                    if (reading.percent != null) {
                        String time = utcNow();
                        double fraction = reading.percent / 100.0;
                        for (Long vehicleId : vehicleIds) {
                            String json = "{\"vehicleId\":" + vehicleId
                                    + ",\"soc\":{\"frac\":" + formatFraction(fraction)
                                    + ",\"time\":\"" + time
                                    + "\",\"provider\":\"TLM_API\"}}";
                            writeUtf8("data: " + json + "\n\n");
                        }
                    } else {
                        // Keep the SSE alive without making stale telemetry look fresh.
                        writeUtf8(": byd waiting for local soc\n\n");
                    }
                    Thread.sleep(UPDATE_INTERVAL_MS);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (IOException closed) {
                // Normal when ABRP closes or replaces the telemetry subscription.
            } catch (Throwable error) {
                // Keep the production hook silent; ABRP can recreate the stream if needed.
            } finally {
                try { output.close(); } catch (IOException ignored) {}
            }
        }

        private void writeUtf8(String value) throws IOException {
            output.write(value.getBytes(StandardCharsets.UTF_8));
            output.flush();
        }
    }

    private static SocReading readSoc(Context context) {
        if (isEmulator()) {
            return new SocReading(EMULATOR_TEST_SOC, "emulator fixed-SOC proof value");
        }
        BydBatteryReader.Reading byd = BydBatteryReader.read(context);
        return new SocReading(byd.percent, byd.detail);
    }

    private static boolean isTelemetryStream(Request request, String url) {
        if (!"GET".equalsIgnoreCase(request.method())) return false;
        if (!url.contains("vehicleIds=")) return false;
        // Version-locked ABRP 7.1.7 uses the v2 Iternio telemetry stream. Match both the
        // canonical public URL and a path-only equivalent in case the app changes host aliases.
        return url.contains("/2/tlm?") || url.contains("/2/tlm&");
    }

    private static List<Long> parseVehicleIds(String url) {
        ArrayList<Long> result = new ArrayList<>();
        Matcher matcher = VEHICLE_IDS.matcher(url);
        if (!matcher.find()) return result;
        String raw = matcher.group(1)
                .replace("%2C", ",")
                .replace("%2c", ",");
        for (String value : raw.split(",")) {
            try {
                long id = Long.parseLong(value.trim());
                if (id > 0 && !result.contains(id)) result.add(id);
            } catch (NumberFormatException ignored) {}
        }
        return result;
    }

    private static boolean isEmulator() {
        String all = (safe(Build.MANUFACTURER) + " " + safe(Build.BRAND) + " "
                + safe(Build.MODEL) + " " + safe(Build.PRODUCT) + " "
                + safe(Build.HARDWARE) + " " + safe(Build.FINGERPRINT)).toLowerCase(Locale.US);
        if (all.contains("bluestacks") || all.contains("bst") || all.contains("emulator")
                || all.contains("goldfish") || all.contains("ranchu") || all.contains("vbox")
                || all.contains("sdk_gphone") || all.contains("generic_x86")) {
            return true;
        }
        // BlueStacks can spoof a physical phone model/fingerprint, but its Android VM still
        // exposes an x86 ABI. BYD production head units for this patch are ARM64.
        for (String abi : Build.SUPPORTED_ABIS) {
            if (abi != null && abi.toLowerCase(Locale.US).contains("x86")) return true;
        }
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String utcNow() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    private static String formatFraction(double value) {
        return String.format(Locale.US, "%.4f", value);
    }

    private static String formatPercent(double value) {
        return String.format(Locale.US, "%.1f", value);
    }

    private static final class SocReading {
        final Double percent;
        final String detail;

        SocReading(Double percent, String detail) {
            this.percent = percent;
            this.detail = detail;
        }
    }
}
