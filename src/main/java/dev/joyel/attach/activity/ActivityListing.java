package dev.joyel.attach;

import java.util.List;

public record ActivityListing(ActivityStatus status, long cursor, List<ActivityEntry> entries) {
}
