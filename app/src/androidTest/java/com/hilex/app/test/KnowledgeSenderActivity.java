package com.hilex.app.test;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** Runs in the test APK UID, emulating another app sharing only synthetic data. */
public class KnowledgeSenderActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String target = getIntent().getStringExtra("target");
        Uri uri = getIntent().getData();
        if (getIntent().getBooleanExtra("revokeOnly", false)) {
            revokeUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else if (getIntent().getBooleanExtra("grantOnly", false)) {
            grantUriPermission(target, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } else {
            boolean awaitReturn = getIntent().getBooleanExtra("awaitReturn", false);
            if (awaitReturn) {
                android.widget.TextView page = new android.widget.TextView(this);
                page.setText(getIntent().getStringExtra("text"));
                setContentView(page);
                if (savedInstanceState != null) return;
            }
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain");
            if (!getIntent().getBooleanExtra("chooser", false)) {
                send.setClassName(target, "com.hilex.app.knowledge.KnowledgeCaptureActivity");
            }
            send.putExtra(Intent.EXTRA_TEXT, getIntent().getStringExtra("text"));
            if (uri != null) {
                send.putExtra(Intent.EXTRA_STREAM, uri);
                send.setClipData(ClipData.newRawUri("Synthetic fixture", uri));
                send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            send.putExtra(Intent.EXTRA_REFERRER, Uri.parse("android-app://com.android.settings"));
            startActivity(getIntent().getBooleanExtra("chooser", false)
                ? Intent.createChooser(send, "Synthetic Helix collection test") : send);
            if (awaitReturn) return;
        }
        finish();
    }
}
