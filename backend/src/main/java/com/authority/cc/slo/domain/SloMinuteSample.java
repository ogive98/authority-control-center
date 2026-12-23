package com.authority.cc.slo.domain;

import java.time.Instant;

public record SloMinuteSample(Instant bucketStart, SloEndpoint endpoint, SloAggregate aggregate) {}
