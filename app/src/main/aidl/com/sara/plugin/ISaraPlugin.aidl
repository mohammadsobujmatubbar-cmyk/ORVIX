package com.sara.plugin;

import com.sara.plugin.ISaraPluginCallback;

interface ISaraPlugin {
    String getInfo();
    String getCapabilities();
    void execute(String requestId, String command, String paramsJson, ISaraPluginCallback callback);
}
