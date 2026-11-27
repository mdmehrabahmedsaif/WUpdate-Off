package com.wupdate.off;

import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import androidx.appcompat.app.AppCompatActivity;

public class BlockOverlayActivity extends AppCompatActivity {

    private static final String TAG = "BlockOverlayActivity";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        overridePendingTransition(0, 0);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_block_overlay);
        Log.d(TAG, "onCreate: launched successfully");

        Button btnBack = findViewById(R.id.btn_back_to_chats);
        btnBack.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Log.d(TAG, "Return to Chats button clicked");
                goBackToWhatsAppHome();
            }
        });
    }

    @Override
    public boolean onKeyDown(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
            Log.d(TAG, "BACK key pressed");
            goBackToWhatsAppHome();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        WhatsAppShieldAccessibilityService.isOverlayVisible = false;
        Log.d(TAG, "onDestroy: overlay flag cleared");
    }

    private void goBackToWhatsAppHome() {
        Log.d(TAG, "goBackToWhatsAppHome: launching WhatsApp and finishing overlay");

        // 1. Clear overlay flag first
        WhatsAppShieldAccessibilityService.isOverlayVisible = false;

        // 2. Schedule redirect BEFORE finishing (so suppression kicks in)
        if (WhatsAppShieldAccessibilityService.SharedInstance != null) {
            WhatsAppShieldAccessibilityService.SharedInstance.postRedirectToChatsTab(200);
        }

        // 3. Bring WhatsApp back to front
        Intent whatsappIntent = getPackageManager().getLaunchIntentForPackage("com.whatsapp");
        if (whatsappIntent != null) {
            whatsappIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(whatsappIntent);
        }

        // 4. Finish overlay
        finish();
        overridePendingTransition(0, 0);
    }
}
