package com.teamnifty.nuxbe;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.teamnifty.nuxbe.ShareTargetApi.Action;
import com.teamnifty.nuxbe.ShareTargetApi.Failure;
import com.teamnifty.nuxbe.ShareTargetApi.Reason;
import com.teamnifty.nuxbe.ShareTargetApi.SharedFile;
import com.teamnifty.nuxbe.ShareTargetApi.Targets;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Card over the sharing app: shows the shared files and what the connected server can do
 * with them, and uploads them without switching to the app. Where that is not possible
 * the files go to the share target page of the app.
 */
public class ShareActivity extends AppCompatActivity {

    /** The server takes no more in one go, see ShareTargetUploadRequest in flux-core. */
    private static final int MAX_FILES = 10;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<SharedFile> files = new ArrayList<>();
    private List<ShareCredentials> servers = new ArrayList<>();
    /** The chosen server. */
    @Nullable private ShareCredentials credentials;
    @Nullable private ShareTargetApi upload;
    /** The server has everything, closing the card does not stop it anymore. */
    private boolean sent;
    /** The app gets the files even when the card is closed now. */
    private boolean keepFiles;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_share);

        View sheet = findViewById(R.id.shareSheet);
        int maxWidth = dp(560);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.shareRoot), (root, windowInsets) -> {
            Insets insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            root.setPadding(insets.left, insets.top + dp(24), insets.right, 0);
            sheet.setPadding(0, 0, 0, insets.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        findViewById(R.id.shareRoot).addOnLayoutChangeListener((root, l, t, r, b, ol, ot, or, ob) -> {
            int width = r - l > maxWidth ? maxWidth : LayoutParams.MATCH_PARENT;
            if (sheet.getLayoutParams().width != width) {
                sheet.getLayoutParams().width = width;
                sheet.post(sheet::requestLayout);
            }
        });

        findViewById(R.id.shareRoot).setOnClickListener(view -> dismiss());
        findViewById(R.id.shareClose).setOnClickListener(view -> dismiss());
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                dismiss();
            }
        });

        showProgress(R.string.share_loading);
        Intent intent = getIntent();
        worker.execute(() -> {
            List<ShareCredentials> known = ShareCredentials.all(this);
            List<SharedFile> collected = ShareIntentHandler.collect(this, intent);
            post(() -> {
                files = collected;
                servers = known;
                credentials = known.isEmpty() ? null : known.get(0);
                start();
            });
        });
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }

    private void start() {
        if (files.isEmpty()) {
            showMessage(R.drawable.ic_share_warning, R.string.share_unreadable, getString(R.string.share_unreadable_text));
            closeLabel(R.string.share_close);
        } else if (files.size() > MAX_FILES
                || (servers.size() < 2 && (credentials == null || credentials.token == null))) {
            // Signed out or a server without this API, the app knows which it is
            openApp();
        } else {
            showFiles();
            loadActions();
        }
    }

    private void loadActions() {
        ShareCredentials chosen = credentials;
        TextView server = findViewById(R.id.shareServer);
        server.setText(chosen.host());
        showServer();

        if (chosen.token == null) {
            // With several servers the user may want another one, so the card stays
            keepFiles = true;
            ShareIntentHandler.handOver(this, files, chosen);
            closeLabel(R.string.share_close);
            showMessage(R.drawable.ic_share_file, R.string.share_continue_in_app, getString(R.string.share_open_app))
                    .addView(button(R.string.share_continue_in_app, true, this::openApp));
            return;
        }

        showProgress(R.string.share_loading);
        closeLabel(R.string.share_cancel);

        worker.execute(() -> {
            try {
                Targets targets = new ShareTargetApi(chosen).targets(files);
                post(() -> {
                    if (chosen == credentials) {
                        server.setText(targets.user + " · " + chosen.host());
                        showActions(targets.actions);
                    }
                });
            } catch (Failure failure) {
                post(() -> {
                    if (chosen == credentials) {
                        showFailure(failure, null);
                    }
                });
            }
        });
    }

    private void showServer() {
        LinearLayout container = findViewById(R.id.shareServers);
        container.removeAllViews();
        if (servers.size() < 2) {
            return;
        }

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_share_server);
        LinearLayout row = row(icon, 28, credentials.name, getString(R.string.share_server));
        ImageView arrow = new ImageView(this);
        arrow.setImageResource(R.drawable.ic_share_expand);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));

        row.setOnClickListener(view -> {
            PopupMenu menu = new PopupMenu(this, view);
            for (int i = 0; i < servers.size(); i++) {
                ShareCredentials server = servers.get(i);
                // Several servers can carry the same name, the address tells them apart
                String title = server.name.equals(server.host()) ? server.name : server.name + " · " + server.host();
                menu.getMenu().add(0, i, i, title).setChecked(server == credentials);
            }
            menu.getMenu().setGroupCheckable(0, true, true);
            menu.setOnMenuItemClickListener(item -> {
                select(servers.get(item.getItemId()));
                return true;
            });
            menu.show();
        });
        container.addView(row, params(LayoutParams.WRAP_CONTENT, 16));
    }

    private void select(ShareCredentials server) {
        if (server == credentials) {
            return;
        }

        ShareIntentHandler.withdraw(this);
        keepFiles = false;
        credentials = server;
        loadActions();
    }

    private void run(Action action) {
        ShareIntentHandler.withdraw(this);
        keepFiles = false;
        sent = false;
        closeLabel(R.string.share_cancel);
        // No other server while the files are on their way
        ((LinearLayout) findViewById(R.id.shareServers)).removeAllViews();

        LinearLayout content = clearContent();
        content.addView(text(action.label, 17, R.color.shareText, true));
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        content.addView(bar, params(LayoutParams.WRAP_CONTENT, 12));
        TextView status = text(getString(R.string.share_sending, 0), 15, R.color.shareMuted, false);
        // Every percent read aloud would drown everything else
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        content.addView(status);

        ShareTargetApi api = new ShareTargetApi(credentials);
        upload = api;
        worker.execute(() -> {
            try {
                api.run(action, files, percent -> post(() -> {
                    bar.setProgress(percent);
                    // Everything sent does not mean finished, the server still works on it
                    bar.setIndeterminate(percent >= 100);
                    if (percent >= 100) {
                        sent = true;
                        closeLabel(R.string.share_close);
                    }
                    status.setText(percent >= 100
                            ? getString(R.string.share_processing)
                            : getString(R.string.share_sending, percent));
                }));
                // Only these, another share may have left its files by now
                for (SharedFile file : files) {
                    file.file.delete();
                }
                post(() -> {
                    upload = null;
                    showMessage(R.drawable.ic_share_done, R.string.share_sent, action.label);
                    closeLabel(R.string.share_close);
                    main.postDelayed(this::finish, 1800);
                });
            } catch (Failure failure) {
                main.post(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showFailure(failure, action);
                    } else if (sent && files.get(0).file.exists()) {
                        // Nobody saw it fail, so the app offers the files again
                        ShareIntentHandler.handOver(this, files, credentials);
                    }
                });
            }
        });
    }

    private void showFailure(Failure failure, @Nullable Action retry) {
        if (failure.reason == Reason.UNSUPPORTED) {
            openApp();
            return;
        }

        upload = null;
        closeLabel(R.string.share_close);
        showServer();

        // The server said no for good, for example because it already has the file
        if (failure.reason == Reason.TOO_LARGE || (failure.reason == Reason.REFUSED && failure.getMessage() != null)) {
            showMessage(R.drawable.ic_share_warning, R.string.share_failed, message(failure));
            return;
        }

        keepFiles = true;
        ShareIntentHandler.handOver(this, files, credentials);

        boolean signedOut = failure.reason == Reason.SIGNED_OUT;
        if (signedOut) {
            try {
                ShareCredentials.removeToken(this, credentials.serverUrl);
            } catch (Exception e) {
                // The server refuses the token anyway, the next try ends up here again
                Log.w("ShareActivity", "Could not remove the token", e);
            }
        }

        LinearLayout content = showMessage(
                R.drawable.ic_share_warning,
                signedOut ? R.string.share_continue_in_app : R.string.share_failed,
                message(failure)
        );

        if (signedOut) {
            content.addView(button(R.string.share_continue_in_app, true, this::openApp));
            return;
        }

        content.addView(button(R.string.share_try_again, true, () -> {
            if (retry != null) {
                run(retry);
            } else {
                loadActions();
            }
        }));
        content.addView(button(R.string.share_continue_in_app, false, this::openApp));
    }

    private String message(Failure failure) {
        if (failure.getMessage() != null) {
            return failure.getMessage();
        }

        switch (failure.reason) {
            case SIGNED_OUT: return getString(R.string.share_signed_out);
            case OFFLINE: return getString(R.string.share_offline);
            case TOO_LARGE: return getString(R.string.share_too_large);
            default: return getString(R.string.share_refused);
        }
    }

    private void openApp() {
        ShareIntentHandler.handOver(this, files, credentials);
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("nuxbe://share-target"), this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    /** Closing after a failure keeps the files for the app, everything else drops them. */
    private void dismiss() {
        if (upload != null && sent) {
            finish();
            return;
        }
        if (upload != null) {
            new Thread(upload::cancel).start();
        }
        if (!keepFiles) {
            ShareIntentHandler.discard(this);
        }
        finish();
    }

    private void showFiles() {
        LinearLayout list = findViewById(R.id.shareFiles);
        list.removeAllViews();

        for (SharedFile file : files) {
            ImageView image = new ImageView(this);
            image.setImageResource(R.drawable.ic_share_file);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            worker.execute(() -> {
                Bitmap thumbnail = thumbnail(file);
                if (thumbnail != null) {
                    post(() -> {
                        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        image.setImageBitmap(thumbnail);
                    });
                }
            });

            LinearLayout row = row(image, 52, file.name, Formatter.formatShortFileSize(this, file.size));
            row.setFocusable(true);
            list.addView(row, params(LayoutParams.WRAP_CONTENT, 8));
        }
    }

    private void showActions(List<Action> actions) {
        boolean any = false;
        for (Action action : actions) {
            any |= action.enabled;
        }

        if (!any) {
            showMessage(R.drawable.ic_share_warning, R.string.share_no_action, getString(R.string.share_no_action_text));
            closeLabel(R.string.share_close);
            return;
        }

        LinearLayout content = clearContent();
        TextView title = text(getString(R.string.share_choose), 17, R.color.shareText, true);
        ViewCompat.setAccessibilityHeading(title, true);
        content.addView(title);

        for (Action action : actions) {
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_share_send);
            LinearLayout row = row(icon, 28, action.label,
                    action.enabled ? null : getString(R.string.share_action_disabled));
            row.setEnabled(action.enabled);
            row.setAlpha(action.enabled ? 1f : 0.7f);
            if (action.enabled) {
                row.setOnClickListener(view -> run(action));
            }
            content.addView(row, params(LayoutParams.WRAP_CONTENT, 10));
        }
    }

    private void showProgress(int label) {
        LinearLayout content = clearContent();
        content.addView(new ProgressBar(this), params(LayoutParams.WRAP_CONTENT, 8));
        TextView text = text(getString(label), 15, R.color.shareMuted, false);
        text.setGravity(Gravity.CENTER);
        content.addView(text);
    }

    private LinearLayout showMessage(int icon, int title, String message) {
        LinearLayout content = clearContent();
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        content.addView(image, params(dp(48), 0));

        TextView heading = text(getString(title), 20, R.color.shareText, true);
        heading.setGravity(Gravity.CENTER);
        content.addView(heading);
        TextView body = text(message, 16, R.color.shareMuted, false);
        body.setGravity(Gravity.CENTER);
        content.addView(body);

        return content;
    }

    private LinearLayout clearContent() {
        LinearLayout content = findViewById(R.id.shareContent);
        content.removeAllViews();
        return content;
    }

    private void closeLabel(int label) {
        ((Button) findViewById(R.id.shareClose)).setText(label);
    }

    private LinearLayout row(ImageView image, int imageSize, String title, @Nullable String subtitle) {
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView name = text(title, 16, R.color.shareText, true);
        name.setPadding(0, 0, 0, 0);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        if (subtitle != null) {
            texts.addView(text(subtitle, 14, R.color.shareMuted, false));
        }

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(60));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.setBackgroundResource(R.drawable.share_row);
        LinearLayout.LayoutParams imageParams = new LinearLayout.LayoutParams(dp(imageSize), dp(imageSize));
        imageParams.setMarginEnd(dp(14));
        row.addView(image, imageParams);
        row.addView(texts, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

        return row;
    }

    private Button button(int label, boolean primary, Runnable onClick) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setMinHeight(dp(50));
        button.setTextColor(primary ? Color.WHITE : getColor(R.color.shareBrand));
        if (primary) {
            button.setTypeface(Typeface.DEFAULT_BOLD);
            button.setBackgroundResource(R.drawable.share_button);
        }
        button.setOnClickListener(view -> onClick.run());
        button.setLayoutParams(params(LayoutParams.WRAP_CONTENT, 12));

        return button;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(getColor(color));
        text.setPadding(0, dp(4), 0, dp(4));
        if (bold) {
            text.setTypeface(Typeface.DEFAULT_BOLD);
        }

        return text;
    }

    private LinearLayout.LayoutParams params(int height, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, height);
        params.topMargin = dp(topMargin);

        return params;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void post(Runnable update) {
        main.post(() -> {
            if (!isFinishing() && !isDestroyed()) {
                update.run();
            }
        });
    }

    @Nullable
    private Bitmap thumbnail(SharedFile file) {
        int size = dp(52);
        try {
            if ("application/pdf".equals(file.mimeType)) {
                try (ParcelFileDescriptor descriptor =
                             ParcelFileDescriptor.open(file.file, ParcelFileDescriptor.MODE_READ_ONLY);
                     PdfRenderer renderer = new PdfRenderer(descriptor);
                     PdfRenderer.Page page = renderer.openPage(0)) {
                    Bitmap bitmap = Bitmap.createBitmap(
                            size, size * page.getHeight() / page.getWidth(), Bitmap.Config.ARGB_8888);
                    bitmap.eraseColor(Color.WHITE);
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    return bitmap;
                }
            }

            if (file.mimeType.startsWith("image/")) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(file.file.getPath(), options);
                options.inJustDecodeBounds = false;
                options.inSampleSize = Math.max(1, Math.min(options.outWidth, options.outHeight) / size);
                return BitmapFactory.decodeFile(file.file.getPath(), options);
            }
        } catch (Exception | OutOfMemoryError e) {
            // Encrypted or damaged, the symbol stays
            return null;
        }

        return null;
    }
}
