package dev.joyel.bridge;

import java.util.function.Consumer;

public final class HttpBridge {
    public static volatile Consumer<Object> sink;

    private HttpBridge() {
    }

    public static void accept(Object source) {
        Consumer<Object> current = sink;
        if (current != null) current.accept(source);
    }
}
