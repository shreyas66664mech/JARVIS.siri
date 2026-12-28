package com.shreyas.jarvis;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

/** ROUTER_V1: is there real internet? (connected to Wi-Fi without internet counts as no) */
final class Net {
    static volatile boolean testOffline = false;      // tests only

    static boolean online(Context c) {
        if (testOffline) return false;
        try {
            ConnectivityManager m = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities n = m.getNetworkCapabilities(m.getActiveNetwork());
            return n != null && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) { return true; }        // unknown: try it
    }
}
