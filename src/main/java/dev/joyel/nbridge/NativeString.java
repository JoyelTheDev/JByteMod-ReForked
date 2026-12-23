package dev.joyel.nbridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

record NativeString(NativeLibrary library, int offset, String value, List<LoadCall> loaders) {
    private static final int MINIMUM = 4;
    private static final int MAXIMUM = 500;
    private static final int LIMIT = 30000;

    static List<NativeString> scan(NativeScan scan, Map<String, byte[]> resources) {
        List<NativeString> found = new ArrayList<>();
        for (NativeLibrary library : scan.libraries()) {
            byte[] data = resources.get(library.path());
            if (data == null) continue;
            List<LoadCall> loaders = scan.loadCalls().stream()
                    .filter(call -> NativeScanner.isHinted(library, Set.of(call.library())))
                    .toList();
            int end = found.size() + LIMIT;
            collect(library, data, 0, 1, loaders, found, end);
            collect(library, data, 0, 2, loaders, found, end);
            collect(library, data, 1, 2, loaders, found, end);
        }
        return found;
    }

    private static void collect(NativeLibrary library, byte[] data, int from, int width, List<LoadCall> loaders,
                                List<NativeString> found, int end) {
        StringBuilder text = new StringBuilder();
        int start = from;
        for (int i = from; found.size() < end; i += width) {
            boolean inside = i + width <= data.length;
            if (inside && data[i] >= 32 && data[i] < 127 && (width == 1 || data[i + 1] == 0)) {
                if (text.isEmpty()) start = i;
                if (text.length() < MAXIMUM) text.append((char) data[i]);
            } else {
                if (text.length() >= MINIMUM) {
                    found.add(new NativeString(library, start, text.toString(), loaders));
                }
                text.setLength(0);
                if (!inside) return;
            }
        }
    }

    String loadedBy() {
        return String.join(", ", loaders.stream()
                .map(call -> call.owner().replace('/', '.') + "." + call.method())
                .distinct()
                .toList());
    }
}
