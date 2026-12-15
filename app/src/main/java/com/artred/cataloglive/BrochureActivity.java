package com.artred.cataloglive;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfRenderer;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class BrochureActivity extends Activity {
    private final ExecutorService renderer = Executors.newSingleThreadExecutor();
    private String url;
    private File document;
    private LinearLayout pageControls;
    private TextView status;
    private Button retry;
    private Button previous;
    private Button next;
    private ScrollView scroll;
    private ImageView image;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        RequestLimits.init(this);
        url = getIntent().getStringExtra("brochure");
        if (url == null) { finish(); return; }

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(0xFFE6EFFF);
        MainActivity.applyInsets(layout);
        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(0xFFF4F8FF);
        Button back = button("Back");
        back.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams backSize = new LinearLayout.LayoutParams(-2, dp(44));
        backSize.setMargins(dp(12), dp(8), dp(12), dp(8));
        toolbar.addView(back, backSize);
        TextView title = new TextView(this);
        title.setText("Product brochure");
        title.setTextColor(0xFF102B50);
        title.setTextSize(18);
        toolbar.addView(title);
        layout.addView(toolbar);

        pageControls = new LinearLayout(this);
        pageControls.setPadding(dp(12), dp(6), dp(12), dp(6));
        pageControls.setGravity(Gravity.CENTER_VERTICAL);
        previous = button("Previous");
        next = button("Next");
        retry = button("Retry");
        retry.setVisibility(View.GONE);
        status = new TextView(this);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(8), dp(4), dp(8), dp(4));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pageControls.addView(previous);
        pageControls.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        pageControls.addView(next);
        pageControls.addView(retry);
        layout.addView(pageControls);

        scroll = new ScrollView(this);
        image = new ImageView(this);
        image.setAdjustViewBounds(true);
        int inset = dp(12);
        scroll.setPadding(inset, inset, inset, inset);
        scroll.addView(image, new ScrollView.LayoutParams(-1, -2));
        layout.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        openPage(state == null ? 0 : state.getInt("page", 0));
    }

    private void openPage(int requested) {
        previous.setEnabled(false);
        next.setEnabled(false);
        retry.setVisibility(View.GONE);
        status.setText("Opening PDF…");
        renderer.execute(() -> {
            try {
                if (document == null) document = new MediaCache(getCacheDir()).get(url, true);
                render(requested);
            } catch (IOException | IllegalArgumentException | SecurityException failed) {
                Log.w(PublicSite.LOG, "PDF could not open " + url + " " + failed.getMessage());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    boolean invalid = failed instanceof IllegalArgumentException || failed instanceof SecurityException;
                    if (invalid && document != null) {
                        document.delete();
                        document = null;
                    }
                    status.setText("Could not open PDF");
                    previous.setVisibility(View.GONE);
                    next.setVisibility(View.GONE);
                    retry.setVisibility(View.VISIBLE);
                    retry.setOnClickListener(v -> openPage(requested));
                });
            }
        });
    }

    private int currentPage = 0;

    private void render(int requested) throws IOException {
        try (ParcelFileDescriptor file = ParcelFileDescriptor.open(document, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer pdf = new PdfRenderer(file)) {
            int total = pdf.getPageCount();
            if (total <= 0) throw new IllegalArgumentException("Empty PDF");
            int number = Math.min(requested, total - 1);
            try (PdfRenderer.Page page = pdf.openPage(number)) {
                int width = Math.min(getResources().getDisplayMetrics().widthPixels * 2, 1600);
                int height = Math.max(1, Math.round(width * (float) page.getHeight() / page.getWidth()));
                if (height > 3200) {
                    width = Math.max(1, Math.round(width * 3200f / height));
                    height = 3200;
                }
                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                Log.i(PublicSite.LOG, "PDF rendered page " + (number + 1) + "/" + total);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) { bitmap.recycle(); return; }
                    currentPage = number;
                    image.setImageBitmap(bitmap);
                    image.setContentDescription("Brochure page " + (number + 1));
                    scroll.scrollTo(0, 0);
                    status.setText("Page " + (number + 1) + " of " + total);
                    previous.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
                    next.setVisibility(total > 1 ? View.VISIBLE : View.GONE);
                    previous.setEnabled(number > 0);
                    next.setEnabled(number + 1 < total);
                    previous.setOnClickListener(v -> openPage(number - 1));
                    next.setOnClickListener(v -> openPage(number + 1));
                });
            }
        }
    }

    private Button button(String label) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextColor(0xFF102B50);
        button.setPadding(dp(10), 0, dp(10), 0);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.WHITE);
        background.setStroke(dp(1), 0xFFBFCEE5);
        button.setBackground(background);
        return button;
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", currentPage);
        super.onSaveInstanceState(state);
    }

    @Override protected void onDestroy() {
        renderer.shutdownNow();
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
