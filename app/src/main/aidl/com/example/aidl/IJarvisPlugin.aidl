package com.example.aidl;

interface IJarvisPlugin {
    String getAppName();
    String getCommandsJson();
    String executeCommand(String command, String argsJson);
}
