package com.adbguard.app.root;

oneway interface IAdbGuardCallback {
    void onSnapshotChanged(String snapshotJson);
    void onLogsChanged(String logsJson);
}
