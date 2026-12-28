package com.example.aidl;

import com.example.aidl.IJarvisPlugin;

interface IJarvisHub {
    boolean registerPlugin(IJarvisPlugin plugin);
    void unregisterPlugin(IJarvisPlugin plugin);
}
