package com.iternio.abrpapp.aivi;

import android.content.Context;
import android.os.Build;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local ABRP telemetry bridge.
 *
 * ABRP 8.0.5 already opens an SSE subscription to /2/tlm?vehicleIds=... and then feeds
 * those points through its normal processMessageQueue -> updateVehicleTelemetry path.
 * We replace only that stream with locally generated SOC points, so no telemetry token,
 * companion APK or upload to Iternio is needed for battery percentage.
 *
 * The HTTP/OkHttp classes in ABRP 8.0.5 are R8-obfuscated, so the actual HTTP interceptor
 * lives in the default-package AiviBydHttpHook class and is installed by reflection.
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
        try {
            Class.forName("AiviBydHttpHook")
                    .getMethod("install", Context.class)
                    .invoke(null, app);
            installed = true;
        } catch (Throwable ignored) {
            // Production build intentionally does not emit ABRP runtime diagnostics.
        }
    }

    public static boolean isTelemetryStream(String method, String url) {
        if (!"GET".equalsIgnoreCase(method)) return false;
        if (url == null || !url.contains("vehicleIds=")) return false;
        // Version-locked ABRP 8.0.5 uses the v2 Iternio telemetry stream. Match both the
        // canonical public URL and a path-only equivalent in case the app changes host aliases.
        return url.contains("/2/tlm?") || url.contains("/2/tlm&");
    }

    public static List<Long> parseVehicleIds(String url) {
        ArrayList<Long> result = new ArrayList<>();
        if (url == null) return result;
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

    public static SocReading readSoc(Context context) {
        if (isEmulator()) {
            return new SocReading(EMULATOR_TEST_SOC, "emulator fixed-SOC proof value");
        }
        BydBatteryReader.Reading byd = BydBatteryReader.read(context);
        return new SocReading(byd.percent, byd.detail);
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

    public static String utcNow() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date());
    }

    public static String formatFraction(double value) {
        return String.format(Locale.US, "%.4f", value);
    }

    public static String formatPercent(double value) {
        return String.format(Locale.US, "%.1f", value);
    }

    public static final class SocReading {
        public final Double percent;
        public final String detail;

        SocReading(Double percent, String detail) {
            this.percent = percent;
            this.detail = detail;
        }
    }
}
