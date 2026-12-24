package com.gyeongjung.collector.application;

import java.time.Instant;

public record CollectResult(int fetched, int stored, int skipped, Instant fetchedAt) {}
