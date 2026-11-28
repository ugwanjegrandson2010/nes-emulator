package emu;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Identifies Dreamcast images that MilliEmu opens in a separately installed Flycast app.
 *
 * <p>This is deliberately not an {@link EmulatorCore}. Flycast 2.7 is a GPL-2.0 native C++
 * engine; MilliEmu does not vendor its source, libraries, or APK. Its Android activity accepts
 * {@code ACTION_VIEW} and forwards the data URI to {@code setGameUri}, while its storage layer
 * recognizes {@code content://} URIs. MilliEmu uses an explicit component because the upstream
 * public {@code ACTION_VIEW} filter declares {@code file} URIs, but the system document picker
 * returns {@code content} URIs.</p>
 *
 * <p>Sources:</p>
 * <ul>
 *   <li>https://github.com/flyinghead/flycast/blob/v2.7/LICENSE</li>
 *   <li>https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/AndroidManifest.xml</li>
 *   <li>https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/java/com/flycast/emulator/BaseGLActivity.java</li>
 *   <li>https://github.com/flyinghead/flycast/blob/v2.7/shell/android-studio/flycast/src/main/jni/src/android_storage.h</li>
 *   <li>https://developer.android.com/reference/android/content/Intent#FLAG_GRANT_READ_URI_PERMISSION</li>
 *   <li>https://developer.android.com/guide/topics/manifest/queries-element</li>
 * </ul>
 */
public final class DreamcastHandoff {

    /** Package name of the upstream Flycast Android app. */
    public static final String PACKAGE_NAME = "com.flycast.emulator";

    /** Exported activity alias that handles {@code ACTION_VIEW} in Flycast 2.7. */
    public static final String ACTIVITY_CLASS = "com.flycast.emulator.MainActivity";

    /** Label used wherever the UI must distinguish the handoff from a built-in core. */
    public static final String DISPLAY_NAME = "Dreamcast (external Flycast)";

    private static final String[] SELF_CONTAINED = {"chd", "cdi", "zip", "7z"};
    private static final String[] MULTIPART = {"cue", "gdi"};

    private static final Set<String> SELF_CONTAINED_SET = immutableSet(SELF_CONTAINED);
    private static final Set<String> MULTIPART_SET = immutableSet(MULTIPART);

    private DreamcastHandoff() {
    }

    /** Checks whether a file name is a self-contained Dreamcast image that can be handed off. */
    public static boolean isSelfContainedImage(String fileName) {
        return SELF_CONTAINED_SET.contains(extensionOf(fileName));
    }

    /** Checks whether a file name is a Dreamcast cue or GDI that needs companion track files. */
    public static boolean isMultipartImage(String fileName) {
        return MULTIPART_SET.contains(extensionOf(fileName));
    }

    /** Checks whether a file name is any recognized Dreamcast disc image. */
    public static boolean isDreamcastImage(String fileName) {
        return isSelfContainedImage(fileName) || isMultipartImage(fileName);
    }

    /** Returns a copy of the supported self-contained image extensions. */
    public static String[] selfContainedExtensions() {
        return SELF_CONTAINED.clone();
    }

    /** Returns a copy of the recognized multipart image extensions. */
    public static String[] multipartExtensions() {
        return MULTIPART.clone();
    }

    private static String extensionOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(dot + 1).toLowerCase(Locale.US);
    }

    private static Set<String> immutableSet(String[] values) {
        Set<String> set = new HashSet<String>(Arrays.asList(values));
        return Collections.unmodifiableSet(set);
    }
}
