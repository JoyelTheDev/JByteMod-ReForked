package me.grax.jbytemod;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

public final class ArchiveEntries {
    private ArchiveEntries() {}

    public static boolean isBaseClass(String path, String internalName) {
        return !path.startsWith("META-INF/versions/") && path.equals(internalName + ".class");
    }

    public static void checkTarget(String name, boolean apkSource) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".apk") || (apkSource && !lower.endsWith(".jar")))
            throw new IllegalArgumentException("APK rebuilding is unavailable. Export converted classes to a .jar file.");
    }

    public static Map<String, byte[]> export(Map<String, byte[]> resources, Map<String, byte[]> compiled) {
        Map<String, byte[]> result = new LinkedHashMap<>(resources);
        compiled.forEach((path, bytes) -> {
            if (result.putIfAbsent(path, bytes) != null)
                throw new IllegalArgumentException("Duplicate output entry: " + path);
        });
        return result;
    }
}
