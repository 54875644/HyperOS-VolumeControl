package com.hyperos.volumecontrol;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

public final class AboutActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);

        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        TextView version = findViewById(R.id.tv_version);
        version.setText(getString(R.string.version_format,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        ((TextView) findViewById(R.id.tv_releases)).setText(BuildConfig.RELEASE_TAG);
        ((TextView) findViewById(R.id.tv_source)).setText(BuildConfig.GITHUB_REPO);
        String issues = BuildConfig.GITHUB_REPO + "/issues";
        ((TextView) findViewById(R.id.tv_issues)).setText(issues);
        ((TextView) findViewById(R.id.tv_license)).setText(R.string.license_desc);

        String base = "https://github.com/" + BuildConfig.GITHUB_REPO;
        findViewById(R.id.row_releases).setOnClickListener(v ->
                open(base + "/releases/latest"));
        findViewById(R.id.row_source).setOnClickListener(v -> open(base));
        findViewById(R.id.row_issues).setOnClickListener(v -> open(base + "/issues"));
        findViewById(R.id.row_license).setOnClickListener(v ->
                open("https://www.gnu.org/licenses/gpl-3.0.html"));
    }

    private void open(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.open_link_failed, Toast.LENGTH_SHORT).show();
        }
    }
}