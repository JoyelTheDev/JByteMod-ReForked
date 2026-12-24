package dev.joyel.attach;

import java.util.List;

public record ArgLog(boolean running, long dropped, List<Entry> entries) {

    public record Entry(long time, String thread, String method, String event, String values) {
    }
}
