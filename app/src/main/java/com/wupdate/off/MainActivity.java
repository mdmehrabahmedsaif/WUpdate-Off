package com.wupdate.off;

import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.switchmaterial.SwitchMaterial;

public class MainActivity extends AppCompatActivity {

    private View accessibilityStatusDot;
    private TextView accessibilityStatusText;
    private Button btnAccessibility;

    private View adminStatusDot;
    private TextView adminStatusText;
    private Button btnDeviceAdmin;

    private SwitchMaterial switchWhatsAppShield;
    private SwitchMaterial switchMetaAiShield;
    private SharedPreferences prefs;

    private DevicePolicyManager devicePolicyManager;
    private ComponentName adminComponent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        // Initialize managers
        devicePolicyManager = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        adminComponent = new ComponentName(this, WhatsAppDeviceAdminReceiver.class);
        prefs = getSharedPreferences("ShieldPrefs", MODE_PRIVATE);

        // Bind Views
        accessibilityStatusDot = findViewById(R.id.accessibility_status_dot);
        accessibilityStatusText = findViewById(R.id.accessibility_status_text);
        btnAccessibility = findViewById(R.id.btn_accessibility);

        adminStatusDot = findViewById(R.id.admin_status_dot);
        adminStatusText = findViewById(R.id.admin_status_text);
        btnDeviceAdmin = findViewById(R.id.btn_device_admin);

        switchWhatsAppShield = findViewById(R.id.switch_whatsapp_shield);
        switchMetaAiShield = findViewById(R.id.switch_meta_ai_shield);

        // Setup switch listener
        if (!prefs.contains("block_whatsapp_updates")) {
            prefs.edit().putBoolean("block_whatsapp_updates", true).apply();
        }
        if (!prefs.contains("block_updates_scrolling")) {
            prefs.edit().putBoolean("block_updates_scrolling", true).apply();
        }
        if (!prefs.contains("block_meta_ai")) {
            prefs.edit().putBoolean("block_meta_ai", true).apply();
        }

        boolean currentShieldState = prefs.getBoolean("block_whatsapp_updates", true);
        switchWhatsAppShield.setChecked(currentShieldState);
        WhatsAppShieldAccessibilityService.isBlockingEnabled = currentShieldState;
        WhatsAppShieldAccessibilityService.isScrollBlockingEnabled = currentShieldState;

        boolean currentMetaAiState = prefs.getBoolean("block_meta_ai", true);
        switchMetaAiShield.setChecked(currentMetaAiState);
        WhatsAppShieldAccessibilityService.isMetaAiBlockingEnabled = currentMetaAiState;

        switchWhatsAppShield.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit()
                .putBoolean("block_whatsapp_updates", isChecked)
                .putBoolean("block_updates_scrolling", isChecked)
                .apply();
            WhatsAppShieldAccessibilityService.isBlockingEnabled = isChecked;
            WhatsAppShieldAccessibilityService.isScrollBlockingEnabled = isChecked;
            if (WhatsAppShieldAccessibilityService.SharedInstance != null) {
                WhatsAppShieldAccessibilityService.SharedInstance.onBlockingStateChanged();
            }
            Toast.makeText(this, isChecked ? "WhatsApp Shield Enabled" : "WhatsApp Shield Disabled", Toast.LENGTH_SHORT).show();
        });

        switchMetaAiShield.setOnCheckedChangeListener((buttonView, isChecked) -> {
            prefs.edit()
                .putBoolean("block_meta_ai", isChecked)
                .apply();
            WhatsAppShieldAccessibilityService.isMetaAiBlockingEnabled = isChecked;
            if (WhatsAppShieldAccessibilityService.SharedInstance != null) {
                WhatsAppShieldAccessibilityService.SharedInstance.onBlockingStateChanged();
            }
            Toast.makeText(this, isChecked ? "Meta AI Block Enabled" : "Meta AI Block Disabled", Toast.LENGTH_SHORT).show();
        });

        // Setup accessibility button
        btnAccessibility.setOnClickListener(v -> {
            boolean isRunning = WhatsAppShieldAccessibilityService.SharedInstance != null;
            if (isRunning) {
                // Turn off programmatically inside the app as requested!
                WhatsAppShieldAccessibilityService.SharedInstance.disableService();
                updateUI();
                Toast.makeText(this, "Accessibility Service Disabled", Toast.LENGTH_SHORT).show();
            } else {
                // Open Accessibility Settings to turn on
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            }
        });

        // Setup device admin button
        btnDeviceAdmin.setOnClickListener(v -> {
            boolean isActive = devicePolicyManager.isAdminActive(adminComponent);
            if (isActive) {
                // Turn off programmatically inside the app as requested!
                devicePolicyManager.removeActiveAdmin(adminComponent);
                updateUI();
                Toast.makeText(this, "Device Admin Disabled", Toast.LENGTH_SHORT).show();
            } else {
                // Open Device Admin Settings to turn on
                Intent intent = new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN);
                intent.putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, adminComponent);
                intent.putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Protects WhatsApp updates shield operation.");
                startActivity(intent);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateUI();
    }

    private void updateUI() {
        // Update Accessibility Card UI
        boolean isAccessibilityRunning = WhatsAppShieldAccessibilityService.SharedInstance != null;
        if (isAccessibilityRunning) {
            accessibilityStatusDot.setBackgroundResource(R.drawable.status_active_dot);
            accessibilityStatusText.setText("Active");
            accessibilityStatusText.setTextColor(getResources().getColor(R.color.accent_green));
            btnAccessibility.setText("DISABLE");
        } else {
            accessibilityStatusDot.setBackgroundResource(R.drawable.status_inactive_dot);
            accessibilityStatusText.setText("Inactive");
            accessibilityStatusText.setTextColor(getResources().getColor(R.color.accent_red));
            btnAccessibility.setText("ENABLE");
        }

        // Update Device Admin Card UI
        boolean isAdminActive = devicePolicyManager.isAdminActive(adminComponent);
        if (isAdminActive) {
            adminStatusDot.setBackgroundResource(R.drawable.status_active_dot);
            adminStatusText.setText("Active");
            adminStatusText.setTextColor(getResources().getColor(R.color.accent_green));
            btnDeviceAdmin.setText("DISABLE");
        } else {
            adminStatusDot.setBackgroundResource(R.drawable.status_inactive_dot);
            adminStatusText.setText("Inactive");
            adminStatusText.setTextColor(getResources().getColor(R.color.accent_red));
            btnDeviceAdmin.setText("ENABLE");
        }
    }
}
