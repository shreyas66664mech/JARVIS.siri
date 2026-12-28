package com.shreyas.jarvis;

/** NAMES_V1: the chosen names are ready before anything else of the app starts */
public class App extends android.app.Application {
    @Override public void onCreate() { super.onCreate(); Names.load(this); }
}
