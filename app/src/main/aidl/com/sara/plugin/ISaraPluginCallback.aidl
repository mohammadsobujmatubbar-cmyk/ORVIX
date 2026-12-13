package com.sara.plugin;

oneway interface ISaraPluginCallback {
    void onResult(String requestId, boolean success, String message);
}
