package dev.joyel.attach.activity;

public record ActivityStatus(boolean recording, int entries, long dropped, long version) {
}
