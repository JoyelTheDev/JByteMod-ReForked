package dev.joyel.attach.activity;

import java.util.List;

public record ActivityListing(ActivityStatus status, long cursor, List<ActivityEntry> entries) {
}
