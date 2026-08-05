package com.sec.vault.ui;

import android.os.Bundle;
import android.view.WindowManager;

import com.journeyapps.barcodescanner.CaptureActivity;

/** QR capture with screenshot / recents protection. */
public class SecureCaptureActivity extends CaptureActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        super.onCreate(savedInstanceState);
    }
}
