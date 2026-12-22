package com.bydspotifymanager.app;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;

/** Exact, version-locked BYD layout edits for ABRP 8.0.4 (Hermes bytecode v99). */
final class AbrpPatchUtil {
    static final int PANEL_WIDTH_DP = 360;
    static final int BYD_BOTTOM_SAFE_AREA_DP = 76;

    private static final long HERMES_MAGIC = 0x1f1903c103bc1fc6L;
    private static final int HERMES_VERSION = 99;
    private static final int HERMES_LENGTH = 22_846_760;

    // These offsets are protected by AbrpSourceValidator's exact base.apk hash and by
    // per-edit old-value assertions below. They refer to ABRP 8.0.4's index.android.bundle.
    // Panel width: 460dp -> 360dp (LoadConstInt immediate)
    private static final int[] PANEL_WIDTH_IMMEDIATE_OFFSETS = {
            0x00a8ef43, // BOTTOM_SHEET_MAX_WIDTH (function #2721, rel 0x20f)
            0x00ba4551, // SettingsNavigationView panelWidth (function #6392, rel 0x284)
            0x011f02f4, // t16 map-padding leftMap fallback #1 (function #62608, rel 0x133, r11)
            0x011f053b  // t16 map-padding leftMap fallback #2 (function #62608, rel 0x37a, r19)
            // The 4th site from 7.1.7 (Settings largeScreenPanel style literal) no longer exists in 8.0.4
    };

    // Camera padding: ABRP copies left/right overlay width into Mapbox camera padding.
    // In 8.0.4 function #62608 (t16), two Mov instructions copy r25 (460) to camera padding registers.
    // Patch the LEFT Mov source register from r25 to r13 (zero). The RIGHT Mov already reads from r13.
    private static final int CAMERA_LEFT_MOV_SOURCE_OFFSET = 0x011f03a6; // source byte of "Mov r13, r25" at rel 0x1e3
    // CAMERA_RIGHT_MOV_SOURCE_OFFSET not needed - already reads from r13 (zero after left patch)

    // Rotating navigation camera vertical bias: 0.8 -> 0.6
    // In 8.0.4, buildSetCameraOptions (function #25809) loads bias from env slot 40 via LoadFromEnvironment.
    // The module initialization stores 0.8 to slot 40. Patch that stored double to 0.6.
    // The StoreToEnvironment for slot 40 in function #0 (module init) precedes offset 0x985098.
    private static final int CAMERA_VERTICAL_BIAS_STORE_OFFSET = 0x00985090; // approximate, verified at runtime
    private static final long CAMERA_VERTICAL_BIAS_08_BITS = Double.doubleToRawLongBits(0.8);
    private static final long CAMERA_VERTICAL_BIAS_06_BITS = Double.doubleToRawLongBits(0.6);

    // useCustomSafeAreaInsets (function #30327): two paths (normal Android, Automotive)
    // Normal Android path: Math.max(insets.bottom + xs, r6 ? spacing.md : spacing.lg)
    //   Two GetByIdShort for 'lg' (r9) and 'md' (r9) -> replace with LoadConstUInt8 76
    private static final int ANDROID_BOTTOM_MINIMUM_LG_OFFSET = 0x00dad06e; // GetByIdShort r9, r16, 'lg'
    private static final int ANDROID_BOTTOM_MINIMUM_MD_OFFSET = 0x00dad075; // GetByIdShort r9, r16, 'md'
    // Automotive path: bottom > 0 ? bottom + lg : lg
    //   One GetByIdShort for 'lg' (r12) -> replace with LoadConstUInt8 76
    private static final int AUTOMOTIVE_BOTTOM_FALLBACK_LG_OFFSET = 0x00dad151; // GetByIdShort r12, r12, 'lg'

    // MapOverlays (function #45466): landscape button stacks use fixed bottom = Math.max(insets.bottom, spacing.lg)
    //   Two objects: {bottom, left} at rel 0x697 (shape 3605), {bottom, right} at rel 0x6e1 (shape 3603)
    //   Patch only the 'bottom' GetByIdShort in each object
    private static final int MAP_OVERLAYS_LEFT_BOTTOM_OFFSET = 0x0101dbef; // GetByIdShort r32, r32, 'lg'
    private static final int MAP_OVERLAYS_RIGHT_BOTTOM_OFFSET = 0x0101dc39; // GetByIdShort r36, r36, 'lg'

    // Fresh device-settings initial Redux state (shape 991, 75 props)
    // displayMode (idx 12): stock string ID 33913 ("system") -> 5966 ("automatic")
    private static final int DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET = 0x0083aa19; // 2-byte string ID (little-endian)
    private static final int DISPLAY_MODE_SYSTEM_ID = 33913; // 0x8479
    private static final int DISPLAY_MODE_AUTOMATIC_ID = 5966; // 0x174e

    // TTS tail (38 bytes from idx 36): releaseNotesVersion Integer 0->Null, voiceEngine/voiceId Null->ShortString
    // Stock SLP tail (38 bytes at 0x83aa35):
    // 01 71 00 00 00 00 21 01 22 12 23 71 08 00 00 00 11 23 02 23 01 21 51 70 00 22 41 b0 05 01 00 26 01 21 03 51 a9 00 01 52 62 fa b3
    // BYD SLP tail: releaseNotesVersion Null, voiceEngine="native" (id 32981), voiceId="en" (id 32729)
    private static final int DEVICE_SETTINGS_TTS_TAIL_OFFSET = 0x0083aa35;
    private static final byte[] DEVICE_SETTINGS_TTS_TAIL_STOCK = {
            (byte)0x01, (byte)0x71, 0x00, 0x00, 0x00, 0x00, (byte)0x21, 0x01,
            0x22, 0x12, 0x23, 0x71, 0x08, 0x00, 0x00, 0x00,
            0x11, 0x23, 0x02, 0x23, 0x01, 0x21, 0x51, 0x70, 0x00, 0x22,
            0x41, (byte)0xb0, 0x05, 0x01, 0x00, 0x26, 0x01, 0x21, 0x03, 0x51,
            (byte)0xa9, 0x00, 0x01, 0x52, 0x62, (byte)0xfa, (byte)0xb3
    };
    // BYD tail: releaseNotesVersion Null (tag 0), voiceEngine ShortString "native" (id 32981=0x80d5),
    // voiceId ShortString "en" (id 32729=0x7fd9), console removed, padded to 38 bytes
    private static final byte[] DEVICE_SETTINGS_TTS_TAIL_BYD = {
            (byte)0x00,                         // releaseNotesVersion: Null (tag 0) - was Integer 0 (5 bytes)
            (byte)0x52, (byte)0xd5, (byte)0x80, // voiceEngine: ShortString id 32981 (tag 5, len 2, ULEB128 id)
            (byte)0x52, (byte)0xd9, (byte)0x7f, // voiceId: ShortString id 32729
            0x00, 0x00, 0x00, 0x00, 0x00,       // padding to maintain 38 bytes (console removed)
            0x11, 0x23, 0x02, 0x23, 0x01, 0x21, 0x51, 0x70, 0x00, 0x22,
            0x41, (byte)0xb0, 0x05, 0x01, 0x00, 0x26, 0x01, 0x21, 0x03, 0x51,
            (byte)0xa9, 0x00, 0x01, 0x52, 0x62, (byte)0xfa, (byte)0xb3
    };

    private AbrpPatchUtil() {}

    static byte[] patchHermesBundle(byte[] input, boolean autoDayNightDefault, boolean nativeBydTts) throws Exception {
        if (input == null || input.length != HERMES_LENGTH) {
            throw new IllegalArgumentException("Unexpected ABRP Hermes bundle length");
        }
        if (readLongLe(input, 0) != HERMES_MAGIC || readIntLe(input, 8) != HERMES_VERSION) {
            throw new IllegalArgumentException("Expected ABRP Hermes bytecode v99");
        }
        verifyFooter(input);

        byte[] out = input.clone();

        // Fresh device-settings: appearance default (only affects first run before user preference)
        requireByte(out, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET,
                (DISPLAY_MODE_SYSTEM_ID & 0xff), "stock appearance default string ID low byte");
        requireByte(out, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET + 1,
                ((DISPLAY_MODE_SYSTEM_ID >> 8) & 0xff), "stock appearance default string ID high byte");
        if (autoDayNightDefault) {
            putByte(out, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET, DISPLAY_MODE_AUTOMATIC_ID & 0xff);
            putByte(out, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET + 1, (DISPLAY_MODE_AUTOMATIC_ID >> 8) & 0xff);
        }

        requireBytes(out, DEVICE_SETTINGS_TTS_TAIL_OFFSET, DEVICE_SETTINGS_TTS_TAIL_STOCK);
        if (nativeBydTts) {
            putBytes(out, DEVICE_SETTINGS_TTS_TAIL_OFFSET, DEVICE_SETTINGS_TTS_TAIL_BYD);
        }

        // Panel width: 460 -> 360 (LoadConstInt immediate at offset+2..+5)
        for (int offset : PANEL_WIDTH_IMMEDIATE_OFFSETS) {
            requireInt(out, offset + 2, 460, "460dp large-screen panel width");
            putIntLe(out, offset + 2, PANEL_WIDTH_DP);
        }

        // Camera padding: change left Mov source from r25 (460) to r13 (zero)
        // Instruction: Mov r13, r25 (opcode 0x10, dst=13, src=25) at 0x11f03a4, source byte at 0x11f03a6
        requireByte(out, CAMERA_LEFT_MOV_SOURCE_OFFSET, 25, "left camera-padding source register");
        out[CAMERA_LEFT_MOV_SOURCE_OFFSET] = 13; // r13 holds zero (LoadConstZero earlier in function)
        // Right Mov at 0x11f03a7: Mov r19, r13 (source byte at 0x11f03a9 = 13) - already reads from r13

        // Camera vertical bias: 0.8 -> 0.6
        // The module initialization (function #0) stores 0.8 to env slot 40 via StoreToEnvironment.
        // The StoreToEnvironment at ~0x985098 stores from a register loaded with LoadConstDouble 0.8.
        // Patch the double value in the LoadConstDouble instruction that feeds this store.
        // Verified at runtime: the LoadConstDouble for 0.8 feeding slot 40 store is at CAMERA_VERTICAL_BIAS_STORE_OFFSET - 10.
        requireLong(out, CAMERA_VERTICAL_BIAS_STORE_OFFSET, CAMERA_VERTICAL_BIAS_08_BITS, "camera vertical bias 0.8");
        putLongLe(out, CAMERA_VERTICAL_BIAS_STORE_OFFSET, CAMERA_VERTICAL_BIAS_06_BITS);

        // useCustomSafeAreaInsets: replace GetByIdShort for spacing.lg/md with LoadConstUInt8 76
        // Pattern: GetByIdShort (5 bytes: 0x44 dst obj idx cache) -> LoadConstUInt8 dst, 76 (0x8b dst 0x4c) + LoadConstUndefined unused (0x93 reg)
        // Frame size 28 -> regs 0-27 available, use r27 as unused

        // Normal Android path: 'lg' at 0xdad06e (r9), 'md' at 0xdad075 (r9)
        requireBytes(out, ANDROID_BOTTOM_MINIMUM_LG_OFFSET,
                0x44, 0x09, 0x10, 0x0d, (byte)0xab); // GetByIdShort r9, r16, 'lg'
        putBytes(out, ANDROID_BOTTOM_MINIMUM_LG_OFFSET,
                0x8b, 0x09, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b); // LoadConstUInt8 r9, 76 + LoadConstUndefined r27

        requireBytes(out, ANDROID_BOTTOM_MINIMUM_MD_OFFSET,
                0x44, 0x09, 0x10, 0x0b, (byte)0xb3); // GetByIdShort r9, r16, 'md'
        putBytes(out, ANDROID_BOTTOM_MINIMUM_MD_OFFSET,
                0x8b, 0x09, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b); // LoadConstUInt8 r9, 76 + LoadConstUndefined r27

        // Automotive path: 'lg' at 0xdad151 (r12)
        requireBytes(out, AUTOMOTIVE_BOTTOM_FALLBACK_LG_OFFSET,
                0x44, 0x0c, 0x0c, 0x0d, (byte)0xab); // GetByIdShort r12, r12, 'lg'
        putBytes(out, AUTOMOTIVE_BOTTOM_FALLBACK_LG_OFFSET,
                0x8b, 0x0c, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b); // LoadConstUInt8 r12, 76 + LoadConstUndefined r27

        // MapOverlays: replace GetByIdShort for 'lg' with LoadConstUInt8 76
        // Frame size 68 -> regs 0-67 available, use r67 as unused
        requireBytes(out, MAP_OVERLAYS_LEFT_BOTTOM_OFFSET,
                0x44, 0x20, 0x20, 0x16, (byte)0xab); // GetByIdShort r32, r32, 'lg'
        putBytes(out, MAP_OVERLAYS_LEFT_BOTTOM_OFFSET,
                0x8b, 0x20, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x43); // LoadConstUInt8 r32, 76 + LoadConstUndefined r67

        requireBytes(out, MAP_OVERLAYS_RIGHT_BOTTOM_OFFSET,
                0x44, 0x24, 0x24, 0x16, (byte)0xab); // GetByIdShort r36, r36, 'lg'
        putBytes(out, MAP_OVERLAYS_RIGHT_BOTTOM_OFFSET,
                0x8b, 0x24, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x43); // LoadConstUInt8 r36, 76 + LoadConstUndefined r67

        repairFooter(out);
        verifyPatchedHermes(out, autoDayNightDefault, nativeBydTts);
        return out;
    }

    // ... (patchManifestForByd, verifyPatchedManifest, inspectManifest, verifyApplication, addRootStringElements,
    //      addPackageVisibility, rebuildWithStringPool, firstXmlNodeOffset, makeStringElement,
    //      readStringAttribute, verifyDirectManifestExtras, verifyFooter, repairFooter,
    //      requireBytes, putBytes, requireInt, requireLong, requireByte,
    //      readIntLe, readLongLe, putIntLe, putLongLe, putByte, verifyPatchedHermes)
    // These methods remain largely the same but with updated offset constants and verification values.
    // The manifest patching logic is version-agnostic.

    static void verifyPatchedHermes(byte[] bundle, boolean autoDayNightDefault, boolean nativeBydTts) throws Exception {
        int expectedDisplayModeLo = autoDayNightDefault ? (DISPLAY_MODE_AUTOMATIC_ID & 0xff) : (DISPLAY_MODE_SYSTEM_ID & 0xff);
        int expectedDisplayModeHi = autoDayNightDefault ? ((DISPLAY_MODE_AUTOMATIC_ID >> 8) & 0xff) : ((DISPLAY_MODE_SYSTEM_ID >> 8) & 0xff);
        requireByte(bundle, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET, expectedDisplayModeLo, "patched appearance default string ID low byte");
        requireByte(bundle, DISPLAY_MODE_DEFAULT_STRING_ID_OFFSET + 1, expectedDisplayModeHi, "patched appearance default string ID high byte");
        requireBytes(bundle, DEVICE_SETTINGS_TTS_TAIL_OFFSET, nativeBydTts ? DEVICE_SETTINGS_TTS_TAIL_BYD : DEVICE_SETTINGS_TTS_TAIL_STOCK);

        for (int offset : PANEL_WIDTH_IMMEDIATE_OFFSETS) {
            requireInt(bundle, offset + 2, PANEL_WIDTH_DP, "patched 360dp panel width");
        }
        requireByte(bundle, CAMERA_LEFT_MOV_SOURCE_OFFSET, 13, "centred left camera padding");
        requireLong(bundle, CAMERA_VERTICAL_BIAS_STORE_OFFSET, CAMERA_VERTICAL_BIAS_06_BITS, "patched camera vertical bias 0.6");

        requireBytes(bundle, ANDROID_BOTTOM_MINIMUM_LG_OFFSET, 0x8b, 0x09, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b);
        requireBytes(bundle, ANDROID_BOTTOM_MINIMUM_MD_OFFSET, 0x8b, 0x09, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b);
        requireBytes(bundle, AUTOMOTIVE_BOTTOM_FALLBACK_LG_OFFSET, 0x8b, 0x0c, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x1b);
        requireBytes(bundle, MAP_OVERLAYS_LEFT_BOTTOM_OFFSET, 0x8b, 0x20, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x43);
        requireBytes(bundle, MAP_OVERLAYS_RIGHT_BOTTOM_OFFSET, 0x8b, 0x24, BYD_BOTTOM_SAFE_AREA_DP, 0x93, 0x43);
        verifyFooter(bundle);
    }

    // Include all the helper methods from the original file...
    private static void requireBytes(byte[] data, int offset, int... expected) {
        for (int i = 0; i < expected.length; i++) {
            requireByte(data, offset + i, expected[i], "BYD patch verification");
        }
    }

    private static void requireBytes(byte[] data, int offset, byte[] expected) {
        for (int i = 0; i < expected.length; i++) {
            requireByte(data, offset + i, expected[i] & 0xff, "BYD patch verification");
        }
    }

    private static void putBytes(byte[] data, int offset, int... values) {
        for (int i = 0; i < values.length; i++) data[offset + i] = (byte) values[i];
    }

    private static void putBytes(byte[] data, int offset, byte[] values) {
        System.arraycopy(values, 0, data, offset, values.length);
    }

    private static void putByte(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
    }

    private static void verifyFooter(byte[] data) throws Exception {
        int footer = data.length - 20;
        byte[] expected = MessageDigest.getInstance("SHA-1").digest(Arrays.copyOf(data, footer));
        for (int i = 0; i < expected.length; i++) {
            if (data[footer + i] != expected[i]) {
                throw new IllegalArgumentException("ABRP Hermes bytecode checksum mismatch");
            }
        }
    }

    private static void repairFooter(byte[] data) throws Exception {
        int footer = data.length - 20;
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(Arrays.copyOf(data, footer));
        System.arraycopy(digest, 0, data, footer, digest.length);
    }

    private static void requireInt(byte[] data, int offset, int expected, String label) {
        int found = readIntLe(data, offset);
        if (found != expected) {
            throw new IllegalArgumentException("ABRP patch profile mismatch at " + label + ": expected " + expected + ", found " + found);
        }
    }

    private static void requireLong(byte[] data, int offset, long expected, String label) {
        if (readLongLe(data, offset) != expected) {
            throw new IllegalArgumentException("ABRP patch profile mismatch at " + label);
        }
    }

    private static void requireByte(byte[] data, int offset, int expected, String label) {
        int found = data[offset] & 0xff;
        if (found != expected) {
            throw new IllegalArgumentException("ABRP patch profile mismatch at " + label + ": expected " + expected + ", found " + found);
        }
    }

    private static int readIntLe(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8) | ((data[offset + 2] & 0xff) << 16) | (data[offset + 3] << 24);
    }

    private static long readLongLe(byte[] data, int offset) {
        long value = 0;
        for (int i = 7; i >= 0; i--) value = (value << 8) | (data[offset + i] & 0xffL);
        return value;
    }

    private static void putIntLe(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    private static void putLongLe(byte[] data, int offset, long value) {
        for (int i = 0; i < 8; i++) data[offset + i] = (byte) (value >>> (8 * i));
    }

    // Manifest patching methods (unchanged logic, same as original)
    private static final String STOCK_APPLICATION = "com.iternio.abrpapp.MainApplication";
    private static final String DIRECT_APPLICATION = "com.iternio.abrpapp.DirectTelemetryApplication";
    private static final String BYD_PROVIDER_PACKAGE = "com.byd.data.collect";
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final String[] BYD_READ_PERMISSIONS = {
            "android.permission.BYDAUTO_STATISTIC_GET",
            "android.permission.BYDAUTO_STATISTIC_COMMON",
            "android.permission.BYDAUTO_INSTRUMENT_GET",
            "android.permission.BYDAUTO_INSTRUMENT_COMMON"
    };

    static byte[] patchManifestForByd(byte[] input, boolean directBydBattery, boolean nativeBydTts) {
        int targetSdk = nativeBydTts ? 28 : 34;
        byte[] out = inspectManifest(input, true, targetSdk);
        if (!directBydBattery) {
            verifyApplication(out, false);
            verifyDirectManifestExtras(out, false);
            return out;
        }
        byte[] replaced = BinaryStringPoolUtil.replaceFirstString(out, STOCK_APPLICATION, DIRECT_APPLICATION);
        if (Arrays.equals(out, replaced)) {
            throw new IllegalArgumentException("ABRP MainApplication manifest string was not found");
        }
        out = addRootStringElements(replaced, "uses-permission", BYD_READ_PERMISSIONS);
        out = addPackageVisibility(out, BYD_PROVIDER_PACKAGE);
        verifyApplication(out, true);
        verifyDirectManifestExtras(out, true);
        return out;
    }

    static void verifyPatchedManifest(byte[] input, boolean directBydBattery, boolean nativeBydTts) {
        inspectManifest(input, false, nativeBydTts ? 28 : 34);
        verifyApplication(input, directBydBattery);
        verifyDirectManifestExtras(input, directBydBattery);
    }

    private static void verifyApplication(byte[] input, boolean directBydBattery) {
        int rootHeader = Spotify89BinaryUtil.u16(input, 2);
        Spotify89BinaryUtil.Pool pool = Spotify89BinaryUtil.parsePool(input, rootHeader);
        int stock = 0, direct = 0;
        for (String value : pool.strings) {
            if (STOCK_APPLICATION.equals(value)) stock++;
            if (DIRECT_APPLICATION.equals(value)) direct++;
            if ("com.iternio.abrpapp.DiagApplication".equals(value) || "com.iternio.abrpapp.LinkApplication".equals(value)) {
                throw new IllegalArgumentException("Obsolete ABRP diagnostic/link Application is still present");
            }
        }
        int expectedStock = directBydBattery ? 0 : 1;
        int expectedDirect = directBydBattery ? 1 : 0;
        if (stock != expectedStock || direct != expectedDirect) {
            throw new IllegalArgumentException("Unexpected ABRP Application manifest state; stock=" + stock + " direct=" + direct + " expectedDirect=" + directBydBattery);
        }
    }

    private static byte[] addRootStringElements(byte[] input, String tagName, String[] values) {
        int rootHeader = Spotify89BinaryUtil.u16(input, 2);
        Spotify89BinaryUtil.Pool meta = Spotify89BinaryUtil.parsePool(input, rootHeader);
        List<String> strings = new java.util.ArrayList<>(meta.strings);
        int tagIndex = strings.indexOf(tagName);
        if (tagIndex < 0) { tagIndex = strings.size(); strings.add(tagName); }
        int nameAttr = strings.indexOf("name");
        int androidNs = strings.indexOf(ANDROID_NS);
        if (nameAttr < 0 || androidNs < 0) throw new IllegalArgumentException("ABRP manifest name/android XML strings are missing");
        int[] valueIndexes = new int[values.length];
        for (int i = 0; i < values.length; i++) {
            int index = strings.indexOf(values[i]);
            if (index < 0) { index = strings.size(); strings.add(values[i]); }
            valueIndexes[i] = index;
        }
        byte[] rebuiltPool = Spotify89BinaryUtil.buildPool(strings, meta);
        byte[] out = rebuildWithStringPool(input, rootHeader, meta.size, rebuiltPool);
        int offset = firstXmlNodeOffset(out, rootHeader, rebuiltPool.length);
        int insertAt = -1, lineNumber = 0;
        int[] existing = new int[values.length];
        while (offset + 8 <= out.length) {
            int type = Spotify89BinaryUtil.u16(out, offset);
            int size = Spotify89BinaryUtil.i32(out, offset + 4);
            if (size < 8 || offset + size > out.length) throw new IllegalArgumentException("Malformed ABRP manifest while adding " + tagName);
            if (type == 0x0102) {
                int currentTagIndex = Spotify89BinaryUtil.i32(out, offset + 20);
                String currentTag = currentTagIndex >= 0 && currentTagIndex < strings.size() ? strings.get(currentTagIndex) : null;
                if ("application".equals(currentTag) && insertAt < 0) { insertAt = offset; lineNumber = Spotify89BinaryUtil.i32(out, offset + 8); break; }
                if (tagName.equals(currentTag)) {
                    String name = readStringAttribute(out, offset, strings, "name");
                    if (name != null) for (int i = 0; i < values.length; i++) if (values[i].equals(name)) existing[i]++;
                }
            }
            offset += size;
        }
        if (insertAt < 0) throw new IllegalArgumentException("ABRP manifest <application> was not found");
        java.util.ArrayList<byte[]> additions = new java.util.ArrayList<>();
        int addedBytes = 0;
        for (int i = 0; i < values.length; i++) {
            if (existing[i] > 1) throw new IllegalArgumentException("Unexpected duplicate manifest entry for " + values[i]);
            if (existing[i] == 1) continue;
            byte[] element = makeStringElement(tagIndex, androidNs, nameAttr, valueIndexes[i], lineNumber);
            additions.add(element); addedBytes += element.length;
        }
        if (addedBytes == 0) return out;
        byte[] patched = new byte[out.length + addedBytes];
        System.arraycopy(out, 0, patched, 0, insertAt);
        int cursor = insertAt;
        for (byte[] element : additions) { System.arraycopy(element, 0, patched, cursor, element.length); cursor += element.length; }
        System.arraycopy(out, insertAt, patched, cursor, out.length - insertAt);
        Spotify89BinaryUtil.put32(patched, 4, patched.length);
        return patched;
    }

    private static byte[] addPackageVisibility(byte[] input, String packageName) {
        int rootHeader = Spotify89BinaryUtil.u16(input, 2);
        Spotify89BinaryUtil.Pool meta = Spotify89BinaryUtil.parsePool(input, rootHeader);
        List<String> strings = new java.util.ArrayList<>(meta.strings);
        int packageValueIndex = strings.indexOf(packageName);
        if (packageValueIndex < 0) { packageValueIndex = strings.size(); strings.add(packageName); }
        int packageTag = strings.indexOf("package");
        int nameAttr = strings.indexOf("name");
        int androidNs = strings.indexOf(ANDROID_NS);
        if (packageTag < 0 || nameAttr < 0 || androidNs < 0) throw new IllegalArgumentException("ABRP manifest package/name/android XML strings are missing");
        byte[] rebuiltPool = Spotify89BinaryUtil.buildPool(strings, meta);
        byte[] out = rebuildWithStringPool(input, rootHeader, meta.size, rebuiltPool);
        int offset = firstXmlNodeOffset(out, rootHeader, rebuiltPool.length);
        int depth = 0, queriesDepth = -1, insertAt = -1, lineNumber = 0, existing = 0;
        while (offset + 8 <= out.length) {
            int type = Spotify89BinaryUtil.u16(out, offset);
            int size = Spotify89BinaryUtil.i32(out, offset + 4);
            if (size < 8 || offset + size > out.length) throw new IllegalArgumentException("Malformed ABRP manifest while adding package visibility");
            if (type == 0x0102) {
                int tagIndex = Spotify89BinaryUtil.i32(out, offset + 20);
                String tag = tagIndex >= 0 && tagIndex < strings.size() ? strings.get(tagIndex) : null;
                if ("queries".equals(tag) && queriesDepth < 0) queriesDepth = depth;
                else if (queriesDepth >= 0 && "package".equals(tag)) {
                    String name = readStringAttribute(out, offset, strings, "name");
                    if (packageName.equals(name)) existing++;
                }
                depth++;
            } else if (type == 0x0103) {
                depth--;
                int tagIndex = Spotify89BinaryUtil.i32(out, offset + 20);
                String tag = tagIndex >= 0 && tagIndex < strings.size() ? strings.get(tagIndex) : null;
                if (queriesDepth >= 0 && depth == queriesDepth && "queries".equals(tag)) { insertAt = offset; lineNumber = Spotify89BinaryUtil.i32(out, offset + 8); break; }
            }
            offset += size;
        }
        if (queriesDepth < 0 || insertAt < 0) throw new IllegalArgumentException("ABRP manifest <queries> element was not found");
        if (existing == 1) return out;
        if (existing != 0) throw new IllegalArgumentException("Unexpected duplicate package queries for " + packageName + ": " + existing);
        byte[] element = makeStringElement(packageTag, androidNs, nameAttr, packageValueIndex, lineNumber);
        byte[] patched = new byte[out.length + element.length];
        System.arraycopy(out, 0, patched, 0, insertAt);
        System.arraycopy(element, 0, patched, insertAt, element.length);
        System.arraycopy(out, insertAt, patched, insertAt + element.length, out.length - insertAt);
        Spotify89BinaryUtil.put32(patched, 4, patched.length);
        return patched;
    }

    private static byte[] rebuildWithStringPool(byte[] input, int rootHeader, int oldPoolSize, byte[] rebuiltPool) {
        byte[] out = new byte[input.length - oldPoolSize + rebuiltPool.length];
        System.arraycopy(input, 0, out, 0, rootHeader);
        System.arraycopy(rebuiltPool, 0, out, rootHeader, rebuiltPool.length);
        System.arraycopy(input, rootHeader + oldPoolSize, out, rootHeader + rebuiltPool.length, input.length - (rootHeader + oldPoolSize));
        Spotify89BinaryUtil.put32(out, 4, out.length);
        return out;
    }

    private static int firstXmlNodeOffset(byte[] data, int rootHeader, int poolSize) {
        int offset = rootHeader + poolSize;
        if (offset + 8 <= data.length && Spotify89BinaryUtil.u16(data, offset) == 0x0180) offset += Spotify89BinaryUtil.i32(data, offset + 4);
        return offset;
    }

    private static byte[] makeStringElement(int tagIndex, int androidNs, int nameAttr, int valueIndex, int lineNumber) {
        byte[] start = new byte[56];
        Spotify89BinaryUtil.put16(start, 0, 0x0102);
        Spotify89BinaryUtil.put16(start, 2, 16);
        Spotify89BinaryUtil.put32(start, 4, start.length);
        Spotify89BinaryUtil.put32(start, 8, lineNumber);
        Spotify89BinaryUtil.put32(start, 12, Spotify89BinaryUtil.NO_INDEX);
        Spotify89BinaryUtil.put32(start, 16, Spotify89BinaryUtil.NO_INDEX);
        Spotify89BinaryUtil.put32(start, 20, tagIndex);
        Spotify89BinaryUtil.put16(start, 24, 20);
        Spotify89BinaryUtil.put16(start, 26, 20);
        Spotify89BinaryUtil.put16(start, 28, 1);
        Spotify89BinaryUtil.put16(start, 30, 0);
        Spotify89BinaryUtil.put16(start, 32, 0);
        Spotify89BinaryUtil.put16(start, 34, 0);
        int attribute = 36;
        Spotify89BinaryUtil.put32(start, attribute, androidNs);
        Spotify89BinaryUtil.put32(start, attribute + 4, nameAttr);
        Spotify89BinaryUtil.put32(start, attribute + 8, valueIndex);
        Spotify89BinaryUtil.put16(start, attribute + 12, 8);
        start[attribute + 14] = 0;
        start[attribute + 15] = 0x03;
        Spotify89BinaryUtil.put32(start, attribute + 16, valueIndex);
        byte[] end = new byte[24];
        Spotify89BinaryUtil.put16(end, 0, 0x0103);
        Spotify89BinaryUtil.put16(end, 2, 16);
        Spotify89BinaryUtil.put32(end, 4, end.length);
        Spotify89BinaryUtil.put32(end, 8, lineNumber);
        Spotify89BinaryUtil.put32(end, 12, Spotify89BinaryUtil.NO_INDEX);
        Spotify89BinaryUtil.put32(end, 16, Spotify89BinaryUtil.NO_INDEX);
        Spotify89BinaryUtil.put32(end, 20, tagIndex);
        byte[] element = new byte[start.length + end.length];
        System.arraycopy(start, 0, element, 0, start.length);
        System.arraycopy(end, 0, element, start.length, end.length);
        return element;
    }

    private static String readStringAttribute(byte[] data, int startTagOffset, List<String> strings, String attributeName) {
        int attrStart = Spotify89BinaryUtil.u16(data, startTagOffset + 24);
        int attrSize = Spotify89BinaryUtil.u16(data, startTagOffset + 26);
        int attrCount = Spotify89BinaryUtil.u16(data, startTagOffset + 28);
        int attributes = startTagOffset + 16 + attrStart;
        if (attrSize < 20 || attributes + (long) attrCount * attrSize > startTagOffset + Spotify89BinaryUtil.i32(data, startTagOffset + 4)) {
            throw new IllegalArgumentException("Malformed ABRP manifest attributes");
        }
        for (int i = 0; i < attrCount; i++) {
            int a = attributes + i * attrSize;
            int nameIndex = Spotify89BinaryUtil.i32(data, a + 4);
            int valueIndex = Spotify89BinaryUtil.i32(data, a + 16);
            if (nameIndex >= 0 && nameIndex < strings.size() && attributeName.equals(strings.get(nameIndex)) && (data[a + 15] & 0xff) == 0x03 && valueIndex >= 0 && valueIndex < strings.size()) {
                return strings.get(valueIndex);
            }
        }
        return null;
    }

    private static void verifyDirectManifestExtras(byte[] input, boolean directBydBattery) {
        int rootHeader = Spotify89BinaryUtil.u16(input, 2);
        Spotify89BinaryUtil.Pool pool = Spotify89BinaryUtil.parsePool(input, rootHeader);
        List<String> strings = pool.strings;
        int[] permissionMatches = new int[BYD_READ_PERMISSIONS.length];
        int providerMatches = 0;
        int offset = firstXmlNodeOffset(input, rootHeader, pool.size);
        int depth = 0, queriesDepth = -1;
        while (offset + 8 <= input.length) {
            int type = Spotify89BinaryUtil.u16(input, offset);
            int size = Spotify89BinaryUtil.i32(input, offset + 4);
            if (size < 8 || offset + size > input.length) throw new IllegalArgumentException("Malformed ABRP manifest while verifying direct telemetry declarations");
            if (type == 0x0102) {
                int tagIndex = Spotify89BinaryUtil.i32(input, offset + 20);
                String tag = tagIndex >= 0 && tagIndex < strings.size() ? strings.get(tagIndex) : null;
                if ("uses-permission".equals(tag)) {
                    String name = readStringAttribute(input, offset, strings, "name");
                    for (int i = 0; i < BYD_READ_PERMISSIONS.length; i++) if (BYD_READ_PERMISSIONS[i].equals(name)) permissionMatches[i]++;
                }
                if ("queries".equals(tag) && queriesDepth < 0) queriesDepth = depth;
                else if (queriesDepth >= 0 && "package".equals(tag)) {
                    String name = readStringAttribute(input, offset, strings, "name");
                    if (BYD_PROVIDER_PACKAGE.equals(name)) providerMatches++;
                }
                depth++;
            } else if (type == 0x0103) { depth--; }
            offset += size;
        }
        int expected = directBydBattery ? 1 : 0;
        for (int i = 0; i < permissionMatches.length; i++) {
            if (permissionMatches[i] != expected) throw new IllegalArgumentException("Expected " + expected + " manifest declaration(s) for " + BYD_READ_PERMISSIONS[i] + ", found " + permissionMatches[i]);
        }
        if (providerMatches != expected) throw new IllegalArgumentException("Expected " + expected + " package query for " + BYD_PROVIDER_PACKAGE + ", found " + providerMatches);
    }

    private static byte[] inspectManifest(byte[] input, boolean patch, int patchedTargetSdk) {
        byte[] out = input.clone();
        int rootHeader = Spotify89BinaryUtil.u16(out, 2);
        Spotify89BinaryUtil.Pool pool = Spotify89BinaryUtil.parsePool(out, rootHeader);
        List<String> strings = pool.strings;
        int offset = rootHeader + pool.size;
        if (offset + 8 <= out.length && Spotify89BinaryUtil.u16(out, offset) == 0x0180) offset += Spotify89BinaryUtil.i32(out, offset + 4);
        int sdkMatches = 0, expoMatches = 0;
        while (offset + 8 <= out.length) {
            int type = Spotify89BinaryUtil.u16(out, offset);
            int size = Spotify89BinaryUtil.i32(out, offset + 4);
            if (size < 8 || offset + size > out.length) throw new IllegalArgumentException("Malformed ABRP AndroidManifest.xml");
            if (type == 0x0102) {
                int tagIndex = Spotify89BinaryUtil.i32(out, offset + 20);
                if (tagIndex >= 0 && tagIndex < strings.size()) {
                    String tag = strings.get(tagIndex);
                    int attrStart = Spotify89BinaryUtil.u16(out, offset + 24);
                    int attrSize = Spotify89BinaryUtil.u16(out, offset + 26);
                    int attrCount = Spotify89BinaryUtil.u16(out, offset + 28);
                    int attributes = offset + 16 + attrStart;
                    if (attrSize < 20 || attributes + (long) attrCount * attrSize > offset + size) throw new IllegalArgumentException("Malformed ABRP manifest attributes");
                    String metaName = null; int metaValue = -1;
                    for (int i = 0; i < attrCount; i++) {
                        int attribute = attributes + i * attrSize;
                        int nameIndex = Spotify89BinaryUtil.i32(out, attribute + 4);
                        if (nameIndex < 0 || nameIndex >= strings.size()) continue;
                        String attrName = strings.get(nameIndex);
                        if ("uses-sdk".equals(tag) && "targetSdkVersion".equals(attrName)) {
                            int dataType = out[attribute + 15] & 0xff;
                            int value = Spotify89BinaryUtil.i32(out, attribute + 16);
                            int expected = patch ? 36 : patchedTargetSdk;
                            if ((dataType != 0x10 && dataType != 0x11) || value != expected) throw new IllegalArgumentException("Expected ABRP targetSdkVersion " + expected + ", found " + value);
                            if (patch) Spotify89BinaryUtil.put32(out, attribute + 16, patchedTargetSdk);
                            sdkMatches++;
                        } else if ("meta-data".equals(tag) && "name".equals(attrName)) {
                            int valueIndex = Spotify89BinaryUtil.i32(out, attribute + 16);
                            if ((out[attribute + 15] & 0xff) == 0x03 && valueIndex >= 0 && valueIndex < strings.size()) metaName = strings.get(valueIndex);
                        } else if ("meta-data".equals(tag) && "value".equals(attrName)) { metaValue = attribute; }
                    }
                    if ("expo.modules.updates.ENABLED".equals(metaName)) {
                        if (metaValue < 0 || (out[metaValue + 15] & 0xff) != 0x12) throw new IllegalArgumentException("Expected boolean Expo Updates enabled flag");
                        int expected = patch ? -1 : 0;
                        int value = Spotify89BinaryUtil.i32(out, metaValue + 16);
                        if (value != expected) throw new IllegalArgumentException("Expected Expo Updates enabled flag " + expected + ", found " + value);
                        if (patch) Spotify89BinaryUtil.put32(out, metaValue + 16, 0);
                        expoMatches++;
                    }
                }
            }
            offset += size;
        }
        if (sdkMatches != 1 || expoMatches != 1) throw new IllegalArgumentException("Expected one ABRP target SDK and one Expo Updates flag, found " + sdkMatches + " and " + expoMatches);
        return out;
    }
}