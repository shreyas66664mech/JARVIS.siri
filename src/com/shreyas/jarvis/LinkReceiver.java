package com.shreyas.jarvis;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** CALL_V1: keeps the line to the laptop open (after a restart, an update, and every 10 minutes), and the Decline button */
public class LinkReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (i.getBooleanExtra("decline", false)) { LinkService.decline(c); return; }
        if (i.getStringExtra("answer") != null) { LinkJoin.answer(c.getApplicationContext(), i.getStringExtra("answer"), i.getStringExtra("id")); return; }        // OWNERLINK_V1
        LinkService.check(c.getApplicationContext());
    }
}
