package com.shreyas.jarvis;

import android.content.Context;
import android.media.*;
import android.media.audiofx.AudioEffect;

import java.util.UUID;

/** On a WhatsApp call Android takes everything that comes from the loudspeaker out of the microphone, so JARVIS's voice never reached the other person. It also took the other person's voice out of JARVIS's own microphone. So it is off for the whole talk; the small ear speaker keeps the echo low. */
class Echo {
    final AudioManager am;
    final java.util.List<AudioEffect> held = new java.util.ArrayList<>();
    int session = 0;
    long looked = 0;
    volatile boolean off = false;
    String state = "not found";

    Echo(Context c) { am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE); }

    /** the call's microphone; it can change in the middle of a call */
    synchronized void look() {
        if (System.currentTimeMillis() - looked < 1000) return;
        looked = System.currentTimeMillis();
        for (AudioRecordingConfiguration r : am.getActiveRecordingConfigurations()) {
            if (r.getClientAudioSource() != MediaRecorder.AudioSource.VOICE_COMMUNICATION || r.getClientAudioSessionId() == session) continue;
            free();
            session = r.getClientAudioSessionId();
            boolean all = true;
            for (UUID t : new UUID[]{AudioEffect.EFFECT_TYPE_AEC, AudioEffect.EFFECT_TYPE_NS}) {
                try {
                    java.lang.reflect.Constructor<AudioEffect> k = AudioEffect.class.getDeclaredConstructor(UUID.class, UUID.class, int.class, int.class);
                    k.setAccessible(true);
                    AudioEffect e = k.newInstance(t, UUID.fromString("ec7178ec-e5e1-4432-a3f4-4657e6795210"), 1000, session);
                    held.add(e);
                    e.setEnabled(!off);
                    all &= e.hasControl();
                } catch (Throwable e) { all = false; }
            }
            state = all ? "under control" : "NOT under control";
            PhoneTalk.note("echo remover " + state);
            return;
        }
    }

    synchronized void speaking(boolean jarvis) {
        if (off == jarvis) return;
        off = jarvis;
        for (AudioEffect e : held) try { e.setEnabled(!jarvis); } catch (Exception x) { }
    }

    synchronized void free() { for (AudioEffect e : held) try { e.release(); } catch (Exception x) { } held.clear(); session = 0; }
}
