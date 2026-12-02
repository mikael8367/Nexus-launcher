package br.com.nexuslauncher.ui;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Routes a fresh installation through the one-time component setup screen. */
public final class LauncherBootstrapActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean complete = getSharedPreferences("nexus_launcher_preferences", MODE_PRIVATE)
                .getBoolean("first_run_setup_complete", false);
        Intent next = new Intent(this, complete ? LauncherActivity.class : FirstRunSetupActivity.class);
        next.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(next);
        finish();
    }
}
