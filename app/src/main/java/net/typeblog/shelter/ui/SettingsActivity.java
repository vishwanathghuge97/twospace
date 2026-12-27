package net.typeblog.shelter.ui;

import android.os.Bundle;
import android.os.IBinder;

import androidx.activity.EdgeToEdge;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;

import net.typeblog.shelter.R;

public class SettingsActivity extends AppCompatActivity {
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);

        // The profile service binder is handed over from MainActivity. It is
        // dead if Android recreated this activity in a new process (e.g. after
        // the app was updated or killed in the background). Close Settings and
        // let MainActivity rebind the services instead of crashing or showing
        // switches that silently do nothing.
        Bundle extras = getIntent() != null ? getIntent().getBundleExtra("extras") : null;
        IBinder service = extras != null ? extras.getBinder("profile_service") : null;
        if (service == null || !service.pingBinder()) {
            finish();
            return;
        }

        setContentView(R.layout.activity_settings);
        MaterialToolbar toolbar = findViewById(R.id.settings_toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }
}
