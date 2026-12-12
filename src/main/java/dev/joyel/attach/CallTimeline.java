package dev.joyel.attach;

import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public record CallTimeline(boolean running, long dropped, List<Call> calls) {

    public record Call(long start, long duration, String thread, String method) {
    }

    public static int[] depths(List<Call> calls) {
        calls.sort(Comparator.comparingLong(Call::start)
                .thenComparing(Comparator.comparingLong(Call::duration).reversed()));
        Map<String, Deque<Long>> openByThread = new HashMap<>();
        int[] depths = new int[calls.size()];
        for (int i = 0; i < depths.length; i++) {
            Call call = calls.get(i);
            Deque<Long> open = openByThread.computeIfAbsent(call.thread(), key -> new ArrayDeque<>());
            while (!open.isEmpty() && open.peek() <= call.start()) open.pop();
            depths[i] = open.size();
            open.push(call.start() + call.duration());
        }
        return depths;
    }
}
