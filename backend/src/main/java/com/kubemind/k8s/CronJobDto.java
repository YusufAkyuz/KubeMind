package com.kubemind.k8s;

public record CronJobDto(
    String name,
    String namespace,
    String schedule,
    boolean suspended,
    int activeJobs,
    String image,
    String lastScheduleTime,
    String creationTimestamp,
    /** Which tool owns this object, from its own markers — see ManagedBy; null when none. */
    ManagedBy managedBy
) {}
