package com.falcon.models;

public class PlanLimits {
    public static final int FREE_MAX_REPOSITORIES = 3;
    public static final int FREE_MAX_ACTIVITIES = 10;
    public static final int FREE_MAX_PREVIOUSLY_MONITORED = 3;
    public static final int FREE_MAX_CHECKPOINTS = 5;
    public static final int FREE_MAX_VERSIONS = 10;

    public static final int PREMIUM_MAX_REPOSITORIES = 7;
    public static final int PREMIUM_MAX_ACTIVITIES = 25;
    public static final int PREMIUM_MAX_PREVIOUSLY_MONITORED = 10;
    public static final int PREMIUM_MAX_CHECKPOINTS = 15;
    public static final int PREMIUM_MAX_VERSIONS = 20;
    public static final int PREMIUM_PRICE_INR = 49;
    public static final String PAYMENT_CURRENCY = "INR";
    public static final String PREMIUM_PRICE_TEXT = "₹49 (Lifetime)";

    public static int getMaxRepositories(boolean isPremium) {
        return isPremium ? PREMIUM_MAX_REPOSITORIES : FREE_MAX_REPOSITORIES;
    }

    public static int getMaxActivities(boolean isPremium) {
        return isPremium ? PREMIUM_MAX_ACTIVITIES : FREE_MAX_ACTIVITIES;
    }

    public static int getMaxPreviouslyMonitored(boolean isPremium) {
        return isPremium ? PREMIUM_MAX_PREVIOUSLY_MONITORED : FREE_MAX_PREVIOUSLY_MONITORED;
    }

    public static int getMaxCheckpoints(boolean isPremium) {
        return isPremium ? PREMIUM_MAX_CHECKPOINTS : FREE_MAX_CHECKPOINTS;
    }

    public static int getMaxVersions(boolean isPremium) {
        return isPremium ? PREMIUM_MAX_VERSIONS : FREE_MAX_VERSIONS;
    }
}
