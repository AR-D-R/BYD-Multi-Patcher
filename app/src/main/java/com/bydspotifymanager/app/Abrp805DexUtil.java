package com.bydspotifymanager.app;

import java.nio.charset.StandardCharsets;

/** Small, exact-version DEX edits used by the ABRP BYD profile (8.0.5). */
final class Abrp805DexUtil {
    private static final String MAIN_APPLICATION = "Lcom/iternio/abrpapp/MainApplication;";
    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_FINAL = 0x0010;

    /*
     * ABRP 8.0.5 has 3 DEX files in base.apk:
     *   classes.dex   (10,020,088 bytes) - main application classes
     *   classes2.dex  (8,824,140 bytes)  - Mapbox, Nitro, React Native modules
     *   classes3.dex  (4,092,628 bytes)  - remaining modules
     *
     * MainApplication is in classes2.dex (was classes3.dex in 7.1.7)
     * Location patches (Mapbox/Nitro) are in classes2.dex (was classes5.dex)
     * TTS redirect is in classes2.dex (was classes7.dex)
     * classes.dex and classes3.dex need no edits in 8.0.5
     *
     * New DEX injection slots: classes4.dex, classes5.dex (were classes8.dex, classes9.dex)
     */

    // All DEX patches (MainApplication, location, TTS) live in classes2.dex in 8.0.5
    private static final int ABRP_CLASSES2_LENGTH = 8_824_140;

    // TTS redirect in classes2.dex (same DEX as location patches in 8.0.5)
    private static final String STOCK_TTS_DESCRIPTOR = "Landroid/speech/tts/TextToSpeech;";
    private static final String BYD_TTS_CERENCE_DESCRIPTOR = "Landroid/speech/tts/TextToSpeeci;";

    // Exact offsets in classes2.dex for ABRP 8.0.5 (verified against base.apk SHA-256)
    // Mapbox Common LocationServiceImpl.getDeviceLocationProvider: force Android branch
    // Stock at 0x31bdb6: if-eqz v0, +0x2c (words 0x0038 0x000f)
    // Patch: goto +0x3e (words 0x3e28 0x0000) -> AndroidDeviceLocationProvider path
    private static final int MAPBOX_PROVIDER_INSNS = 0x0031bdb6;

    // NitroGeolocation AndroidProviderRouteKt.selectAndroidProviderRoute: always PLATFORM
    private static final int NITRO_ROUTE_INSNS = 0x003795f4;
    private static final int NITRO_PLATFORM_ROUTE_FIELD = 0x28ed;

    // NitroGeolocation.isGooglePlayServicesAvailable: hard false
    private static final int NITRO_GMS_AVAILABLE_INSNS = 0x0038bd8c;

    // NitroBackgroundLocationController.startNativeLocationUpdates branch: NOP FUSED branch
    private static final int NITRO_BACKGROUND_PROVIDER_BRANCH = 0x0039afc4;

    // NitroGeolocation AndroidAccuracyKt.providerOrder: prefer GPS for Balanced/Low accuracy.
    // ABRP 8.0.5 no longer forwards enableHighAccuracy to NitroGeolocation, so Balanced mode
    // normally returns ["network", "gps"] and BYD selects the stale network provider first.
    // Redirect the Balanced branch (original if-eq v0,v1,+0x1d -> 0x34) and Low branch
    // (original if-eq v0,v4,+0x0f -> 0x2b) to the existing HIGH list at 0x48.
    // PASSIVE still falls through to its ["passive"] list.
    private static final int NITRO_PROVIDER_ORDER_BALANCED_BRANCH = 0x0037120e;
    private static final int NITRO_PROVIDER_ORDER_LOW_BRANCH = 0x00371218;

    private Abrp805DexUtil() {}

    static byte[] makeMainApplicationSubclassable(byte[] input) throws Exception {
        if (input == null || input.length != ABRP_CLASSES2_LENGTH
                || input[0] != 'd' || input[1] != 'e' || input[2] != 'x' || input[3] != '\n') {
            throw new IllegalArgumentException("ABRP classes2.dex is not the expected 8.0.5 DEX file");
        }
        byte[] out = input.clone();
        int stringIdsSize = i32(out, 56);
        int stringIdsOff = i32(out, 60);
        int typeIdsSize = i32(out, 64);
        int typeIdsOff = i32(out, 68);
        int classDefsSize = i32(out, 96);
        int classDefsOff = i32(out, 100);
        bounds(out, stringIdsOff, stringIdsSize * 4L, "string_ids");
        bounds(out, typeIdsOff, typeIdsSize * 4L, "type_ids");
        bounds(out, classDefsOff, classDefsSize * 32L, "class_defs");

        int stringIndex = -1;
        for (int i = 0; i < stringIdsSize; i++) {
            int dataOff = i32(out, stringIdsOff + i * 4);
            if (MAIN_APPLICATION.equals(readDexString(out, dataOff))) { stringIndex = i; break; }
        }
        if (stringIndex < 0) throw new IllegalArgumentException("ABRP MainApplication descriptor not found in classes2.dex");

        int typeIndex = -1;
        for (int i = 0; i < typeIdsSize; i++) {
            if (i32(out, typeIdsOff + i * 4) == stringIndex) { typeIndex = i; break; }
        }
        if (typeIndex < 0) throw new IllegalArgumentException("ABRP MainApplication type_id not found");

        int matches = 0;
        for (int i = 0; i < classDefsSize; i++) {
            int def = classDefsOff + i * 32;
            if (i32(out, def) != typeIndex) continue;
            int access = i32(out, def + 4);
            if ((access & ACC_PUBLIC) == 0 || (access & ACC_FINAL) == 0) {
                throw new IllegalArgumentException("Unexpected ABRP MainApplication access flags 0x" + Integer.toHexString(access));
            }
            put32(out, def + 4, access & ~ACC_FINAL);
            matches++;
        }
        if (matches != 1) throw new IllegalArgumentException("Expected one ABRP MainApplication class_def, found " + matches);
        out = DexUtil.repair(out);
        verifyMainApplicationSubclassable(out);
        return out;
    }

    static byte[] forceAndroidLocationManager(byte[] input) throws Exception {
        if (input == null || input.length != ABRP_CLASSES2_LENGTH
                || input[0] != 'd' || input[1] != 'e' || input[2] != 'x' || input[3] != '\n') {
            throw new IllegalArgumentException("Unexpected ABRP 8.0.5 classes2.dex");
        }
        byte[] out = input.clone();

        // Mapbox: force the Android device location provider branch
        requireWords(out, MAPBOX_PROVIDER_INSNS, 0x0038, 0x000f);
        putWord(out, MAPBOX_PROVIDER_INSNS, 0x3e28);
        putWord(out, MAPBOX_PROVIDER_INSNS + 2, 0x0000);

        // Nitro route selection: always return PLATFORM
        requireWords(out, NITRO_ROUTE_INSNS,
                0x0062, 0x2ab0, 0x0133, 0x0005, 0x0162, 0x28ed, 0x0111,
                0x0238, 0x0005, 0x0162, 0x28ec, 0x0111, 0x0162, 0x28ed, 0x0111);
        putWord(out, NITRO_ROUTE_INSNS, 0x0062);
        putWord(out, NITRO_ROUTE_INSNS + 2, NITRO_PLATFORM_ROUTE_FIELD);
        putWord(out, NITRO_ROUTE_INSNS + 4, 0x0011);
        fillWords(out, NITRO_ROUTE_INSNS + 6, 12, 0x0000);

        // Nitro GMS available: hard false
        requireWords(out, NITRO_GMS_AVAILABLE_INSNS,
                0x0071, 0x1689, 0x0000, 0x000c, 0x1154, 0x2b5d, 0x206e, 0x168a,
                0x0010, 0x010a, 0x0139, 0x0004, 0x1112, 0x010f, 0x0112, 0x010f);
        putWord(out, NITRO_GMS_AVAILABLE_INSNS, 0x0012);
        putWord(out, NITRO_GMS_AVAILABLE_INSNS + 2, 0x000f);
        fillWords(out, NITRO_GMS_AVAILABLE_INSNS + 4, 14, 0x0000);

        // Nitro background provider branch: NOP the if-ne
        requireWords(out, NITRO_BACKGROUND_PROVIDER_BRANCH, 0x3033, 0x000e);
        putWord(out, NITRO_BACKGROUND_PROVIDER_BRANCH, 0x0000);
        putWord(out, NITRO_BACKGROUND_PROVIDER_BRANCH + 2, 0x0000);

        // Nitro provider order: Balanced and Low accuracy must prefer GPS over network
        requireWords(out, NITRO_PROVIDER_ORDER_BALANCED_BRANCH, 0x1032, 0x001d);
        putWord(out, NITRO_PROVIDER_ORDER_BALANCED_BRANCH, 0x1032);
        putWord(out, NITRO_PROVIDER_ORDER_BALANCED_BRANCH + 2, 0x0031);
        requireWords(out, NITRO_PROVIDER_ORDER_LOW_BRANCH, 0x4032, 0x000f);
        putWord(out, NITRO_PROVIDER_ORDER_LOW_BRANCH, 0x4032);
        putWord(out, NITRO_PROVIDER_ORDER_LOW_BRANCH + 2, 0x002c);

        out = DexUtil.repair(out);
        verifyAndroidLocationManagerForced(out);
        return out;
    }

    static byte[] redirectTextToSpeechToByd(byte[] input) throws Exception {
        if (input == null || input.length != ABRP_CLASSES2_LENGTH
                || input[0] != 'd' || input[1] != 'e' || input[2] != 'x' || input[3] != '\n') {
            throw new IllegalArgumentException("Unexpected ABRP 8.0.5 classes2.dex for TTS redirect");
        }
        byte[] out = replaceDexStringSameLength(input, STOCK_TTS_DESCRIPTOR, BYD_TTS_CERENCE_DESCRIPTOR, true);
        out = DexUtil.repair(out);
        verifyTextToSpeechRedirect(out);
        return out;
    }

    static void verifyTextToSpeechRedirect(byte[] dex) {
        if (dex == null || dex.length != ABRP_CLASSES2_LENGTH) throw new IllegalArgumentException("Patched ABRP classes2.dex has unexpected length");
        int oldCount = countDexString(dex, STOCK_TTS_DESCRIPTOR);
        int cerenceCount = countDexString(dex, BYD_TTS_CERENCE_DESCRIPTOR);
        if (oldCount != 0 || cerenceCount != 1) throw new IllegalArgumentException("ABRP TTS redirect verification failed; stock=" + oldCount + " Cerence=" + cerenceCount);
        verifyDexStringSortWindow(dex, BYD_TTS_CERENCE_DESCRIPTOR);
    }

    static void verifyTextToSpeechStock(byte[] dex) {
        if (dex == null || dex.length != ABRP_CLASSES2_LENGTH) throw new IllegalArgumentException("ABRP classes2.dex has unexpected length");
        int oldCount = countDexString(dex, STOCK_TTS_DESCRIPTOR);
        int cerenceCount = countDexString(dex, BYD_TTS_CERENCE_DESCRIPTOR);
        if (oldCount != 1 || cerenceCount != 0) throw new IllegalArgumentException("ABRP stock TTS verification failed; stock=" + oldCount + " Cerence=" + cerenceCount);
    }

    static void verifyAndroidLocationManagerForced(byte[] dex) {
        if (dex == null || dex.length != ABRP_CLASSES2_LENGTH) throw new IllegalArgumentException("Patched ABRP classes2.dex has unexpected length");
        requireWords(dex, MAPBOX_PROVIDER_INSNS, 0x3e28, 0x0000);
        requireWords(dex, NITRO_ROUTE_INSNS,
                0x0062, NITRO_PLATFORM_ROUTE_FIELD, 0x0011, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000);
        requireWords(dex, NITRO_GMS_AVAILABLE_INSNS, 0x0012, 0x000f, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000);
        requireWords(dex, NITRO_BACKGROUND_PROVIDER_BRANCH, 0x0000, 0x0000);
        requireWords(dex, NITRO_PROVIDER_ORDER_BALANCED_BRANCH, 0x1032, 0x0031);
        requireWords(dex, NITRO_PROVIDER_ORDER_LOW_BRANCH, 0x4032, 0x002c);
    }

    static void verifyMainApplicationSubclassable(byte[] dex) {
        if (dex == null || dex.length != ABRP_CLASSES2_LENGTH) throw new IllegalArgumentException("Patched ABRP classes2.dex has unexpected length");
        int stringIdsSize = i32(dex, 56);
        int stringIdsOff = i32(dex, 60);
        int typeIdsSize = i32(dex, 64);
        int typeIdsOff = i32(dex, 68);
        int classDefsSize = i32(dex, 96);
        int classDefsOff = i32(dex, 100);
        int stringIndex = -1;
        for (int i = 0; i < stringIdsSize; i++) {
            int dataOff = i32(dex, stringIdsOff + i * 4);
            if (MAIN_APPLICATION.equals(readDexString(dex, dataOff))) { stringIndex = i; break; }
        }
        if (stringIndex < 0) throw new IllegalArgumentException("Patched ABRP MainApplication descriptor missing");
        int typeIndex = -1;
        for (int i = 0; i < typeIdsSize; i++) if (i32(dex, typeIdsOff + i * 4) == stringIndex) { typeIndex = i; break; }
        int matches = 0;
        for (int i = 0; i < classDefsSize; i++) {
            int def = classDefsOff + i * 32;
            if (i32(dex, def) == typeIndex) {
                int access = i32(dex, def + 4);
                if ((access & ACC_PUBLIC) == 0 || (access & ACC_FINAL) != 0) throw new IllegalArgumentException("Patched ABRP MainApplication still has invalid access flags 0x" + Integer.toHexString(access));
                matches++;
            }
        }
        if (matches != 1) throw new IllegalArgumentException("Patched ABRP MainApplication verification found " + matches + " definitions");
    }

    private static byte[] replaceDexStringSameLength(byte[] input, String oldValue, String newValue, boolean exactlyOne) {
        if (oldValue.length() != newValue.length() || oldValue.getBytes(StandardCharsets.UTF_8).length != newValue.getBytes(StandardCharsets.UTF_8).length) {
            throw new IllegalArgumentException("DEX in-place string replacement requires equal-length ASCII strings");
        }
        byte[] out = input.clone();
        int size = i32(out, 56);
        int off = i32(out, 60);
        bounds(out, off, size * 4L, "string_ids");
        int matches = 0;
        byte[] replacement = newValue.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < size; i++) {
            int dataOff = i32(out, off + i * 4);
            if (oldValue.equals(readDexString(out, dataOff))) {
                int textOff = readUleb128(out, dataOff)[1];
                System.arraycopy(replacement, 0, out, textOff, replacement.length);
                matches++;
            }
        }
        if (exactlyOne && matches != 1) throw new IllegalArgumentException("Expected one DEX string " + oldValue + ", found " + matches);
        return out;
    }

    private static void verifyDexStringSortWindow(byte[] dex, String value) {
        int size = i32(dex, 56);
        int off = i32(dex, 60);
        int index = -1;
        for (int i = 0; i < size; i++) {
            int dataOff = i32(dex, off + i * 4);
            if (value.equals(readDexString(dex, dataOff))) { index = i; break; }
        }
        if (index <= 0 || index >= size - 1) throw new IllegalArgumentException("ABRP TTS descriptor is not in a valid DEX sort window");
        String before = readDexString(dex, i32(dex, off + (index - 1) * 4));
        String after = readDexString(dex, i32(dex, off + (index + 1) * 4));
        if (before.compareTo(value) >= 0 || value.compareTo(after) >= 0) throw new IllegalArgumentException("ABRP TTS descriptor would break DEX string ordering: " + before + " < " + value + " < " + after);
    }

    private static int countDexString(byte[] dex, String value) {
        int size = i32(dex, 56);
        int off = i32(dex, 60);
        bounds(dex, off, size * 4L, "string_ids");
        int matches = 0;
        for (int i = 0; i < size; i++) {
            int dataOff = i32(dex, off + i * 4);
            if (value.equals(readDexString(dex, dataOff))) matches++;
        }
        return matches;
    }

    private static void requireWords(byte[] b, int off, int... words) {
        bounds(b, off, words.length * 2L, "DEX instruction assertion");
        for (int i = 0; i < words.length; i++) {
            int actual = u16(b, off + i * 2);
            int expected = words[i] & 0xffff;
            if (actual != expected) throw new IllegalArgumentException("Unexpected ABRP classes2.dex instruction at 0x" + Integer.toHexString(off + i * 2) + ": expected 0x" + Integer.toHexString(expected) + " found 0x" + Integer.toHexString(actual));
        }
    }

    private static void fillWords(byte[] b, int off, int count, int word) { for (int i = 0; i < count; i++) putWord(b, off + i * 2, word); }
    private static void putWord(byte[] b, int off, int word) { bounds(b, off, 2, "DEX instruction write"); b[off] = (byte) word; b[off + 1] = (byte) (word >>> 8); }
    private static int u16(byte[] b, int off) { bounds(b, off, 2, "DEX u16"); return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8); }
    private static String readDexString(byte[] b, int off) { if (off < 0 || off >= b.length) return null; int[] u = readUleb128(b, off); int p = u[1]; int end = p; while (end < b.length && b[end] != 0) end++; if (end >= b.length) return null; return new String(b, p, end - p, StandardCharsets.UTF_8); }
    private static int[] readUleb128(byte[] b, int off) { int result = 0, shift = 0, p = off; while (p < b.length && shift <= 28) { int v = b[p++] & 0xff; result |= (v & 0x7f) << shift; if ((v & 0x80) == 0) return new int[]{result, p}; shift += 7; } throw new IllegalArgumentException("Malformed DEX uleb128"); }
    private static void bounds(byte[] b, int off, long len, String name) { if (off < 0 || len < 0 || off + len > b.length) throw new IllegalArgumentException("Malformed DEX " + name); }
    private static int i32(byte[] b, int o) { if (o < 0 || o + 4 > b.length) throw new IllegalArgumentException("Malformed DEX offset"); return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8) | ((b[o + 2] & 0xff) << 16) | (b[o + 3] << 24); }
    private static void put32(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8); b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24); }
}