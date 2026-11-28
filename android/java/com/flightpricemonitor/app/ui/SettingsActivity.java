package com.flightpricemonitor.app.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.flightpricemonitor.app.MainActivity;

/** 兼容旧入口：转到主界面「航班设置」页。 */
public class SettingsActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent intent = new Intent(this, MainActivity.class);
        intent.putExtra("tab", 1);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }
}
