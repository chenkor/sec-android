package com.sec.vault.ui;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

/**
 * Innocent launcher alias ("Notes"). Forwards into {@link MainActivity}.
 */
public class StealthAliasActivity extends AppCompatActivity {
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        startActivity(i);
        finish();
    }

    public static void apply(Context context, boolean stealthOn) {
        PackageManager pm = context.getPackageManager();
        ComponentName main = new ComponentName(context, MainActivity.class);
        ComponentName alias = new ComponentName(context, StealthAliasActivity.class);
        int enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        int disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        // Stealth: hide branded launcher, show Notes alias.
        pm.setComponentEnabledSetting(main, stealthOn ? disable : enable,
                PackageManager.DONT_KILL_APP);
        pm.setComponentEnabledSetting(alias, stealthOn ? enable : disable,
                PackageManager.DONT_KILL_APP);
    }
}
