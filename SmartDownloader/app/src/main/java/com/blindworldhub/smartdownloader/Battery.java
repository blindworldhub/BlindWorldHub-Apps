package com.blindworldhub.smartdownloader;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * Some phones (Xiaomi, Vivo, Oppo, Tecno and others) stop an app's work when the screen is off, to save the battery,
 * and a download stops in the middle. Once, when the person starts their first download, the app asks Android to let
 * it keep running (Android shows its own Allow / Deny question). Kept in its own small settings file.
 */
final class Battery {
    private Battery() { }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("battery", Context.MODE_PRIVATE); }

    static boolean free(Context c) {
        if (Build.VERSION.SDK_INT < 23) return true;
        PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isIgnoringBatteryOptimizations(c.getPackageName());
    }

    /** Asks once (the person's answer is kept). */
    static void askOnce(final Activity a) {
        if (Build.VERSION.SDK_INT < 23 || free(a) || prefs(a).getBoolean("asked", false)) return;
        prefs(a).edit().putBoolean("asked", true).apply();
        new AlertDialog.Builder(a)
                .setTitle("Keep downloads going")
                .setMessage("Your download has started. Some phones stop downloads when the screen is off, to save the battery. "
                        + "Allow Smart Downloader to keep running in the background, so your downloads finish? "
                        + "Android will ask you once more: choose Allow there.")
                .setPositiveButton("Allow", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) { open(a); }
                })
                .setNegativeButton("No", null)
                .show();
    }

    @SuppressLint("BatteryLife")
    static void open(Activity a) {
        try {
            a.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.getPackageName())));
        } catch (Throwable t) {
            try {
                a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                // this is Android's whole list, not the question for this app: say what to do there
                android.widget.Toast.makeText(a, "Find Smart Downloader in the list, and choose the option that lets it run in the background.",
                        android.widget.Toast.LENGTH_LONG).show();
            } catch (Throwable ignored) { }
        }
    }
}
