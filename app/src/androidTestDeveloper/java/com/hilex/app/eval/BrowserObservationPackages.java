package com.hilex.app.eval;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

final class BrowserObservationPackages {
    private static final List<String> TASK_PACKAGES = Arrays.asList(
            "com.google.android.apps.nexuslauncher",
            "com.google.android.documentsui",
            "com.android.chrome",
            "com.dimowner.audiorecorder",
            "android");

    private BrowserObservationPackages() {}

    static boolean allows(String active, String host, Set<String> granted, boolean allApplications) {
        return !allApplications && active != null && granted.contains(active)
                && (active.equals(host) || TASK_PACKAGES.contains(active));
    }
}
