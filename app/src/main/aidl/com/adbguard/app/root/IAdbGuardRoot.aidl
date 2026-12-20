package com.adbguard.app.root;

import com.adbguard.app.root.IAdbGuardCallback;

interface IAdbGuardRoot {
    void registerCallback(IAdbGuardCallback callback);
    void unregisterCallback(IAdbGuardCallback callback);

    String getSnapshotJson();
    String getLogsJson();

    String startGateway(String configJson);
    String stopGateway(String configJson);
    String restartGateway(String configJson);
    String stopUnmanagedTcpAdb();

    void updateConfig(String configJson);
    boolean kickSession(long sessionId);
    int kickByFingerprint(String md5Fingerprint);

    String reloadKeys();
    String importKeys(String rawText, String optionalAlias);
    String deleteKey(String md5Fingerprint);
    String clearAllKeys();
    void setKeyDisabled(String md5Fingerprint, boolean disabled);
    void setKeyAlias(String md5Fingerprint, String alias);
    String setKeyTimeoutDisabled(boolean disabled);

    void clearLogs();
    void requestRefresh();
    void notifyUiClosed();
}
