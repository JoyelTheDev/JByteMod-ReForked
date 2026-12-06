package dev.joyel.attach.activity;

import java.util.List;

public record ActivityEntry(
        long id,
        String kind,
        String target,
        String detail,
        long firstTime,
        long lastTime,
        long bytes,
        int count,
        String thread,
        String site,
        List<String> frames) {
}
