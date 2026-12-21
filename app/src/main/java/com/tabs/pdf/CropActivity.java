package com.tabs.pdf;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.*;
import java.util.Locale;

public class CropActivity extends Activity {
    public static final String EXTRA_URI="uri", EXTRA_TIME="time", EXTRA_X0="x0", EXTRA_Y0="y0", EXTRA_W="w", EXTRA_H="h", EXTRA_START_OUT="start_out", EXTRA_END_OUT="end_out";
    private CropView cropView;
    private TextView tvInfo, tvTimeline;
    private EditText etTime;
    private SeekBar sbTimeline;
    private Uri videoUri;
    private float curX0, curY0, curW, curH;
    private long durationSec = 0;
    private Double chosenStartSec = null, chosenEndSec = null;
    private volatile int loadGen = 0;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#121212"));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setPadding(dp(10), dp(8), dp(10), dp(4));
        top.setGravity(Gravity.CENTER_VERTICAL);

        etTime = new EditText(this);
        etTime.setTextColor(Color.WHITE);
        etTime.setTextSize(14);
        etTime.setSingleLine(true);
        etTime.setPadding(dp(8), dp(6), dp(8), dp(6));
        LinearLayout.LayoutParams lpTime = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lpTime.rightMargin = dp(6);
        top.addView(etTime, lpTime);

        Button btnGo = new Button(this); btnGo.setText("Кадр"); btnGo.setAllCaps(false);
        btnGo.setOnClickListener(v -> loadFrame()); top.addView(btnGo);

        Button btnStart = new Button(this); btnStart.setText("В «От»"); btnStart.setAllCaps(false);
        btnStart.setOnClickListener(v -> markTime(true)); top.addView(btnStart);

        Button btnEnd = new Button(this); btnEnd.setText("В «До»"); btnEnd.setAllCaps(false);
        btnEnd.setOnClickListener(v -> markTime(false)); top.addView(btnEnd);
        root.addView(top);

        LinearLayout seekRow = new LinearLayout(this);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setPadding(dp(12), 0, dp(12), dp(4));
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        sbTimeline = new SeekBar(this); sbTimeline.setEnabled(false);
        seekRow.addView(sbTimeline, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tvTimeline = new TextView(this); tvTimeline.setText("0:00 / --:--");
        tvTimeline.setTextColor(Color.parseColor("#CCCCCC")); tvTimeline.setTextSize(12);
        tvTimeline.setPadding(dp(8), 0, 0, 0);
        seekRow.addView(tvTimeline);
        root.addView(seekRow);

        tvInfo = new TextView(this);
        tvInfo.setTextColor(Color.parseColor("#A5A5A5"));
        tvInfo.setTextSize(12);
        tvInfo.setPadding(dp(12), dp(2), dp(12), dp(6));
        root.addView(tvInfo);

        cropView = new CropView(this);
        root.addView(cropView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setPadding(dp(10), dp(8), dp(10), dp(10));

        Button btnAuto = new Button(this); btnAuto.setText("✨ Авто"); btnAuto.setAllCaps(false);
        btnAuto.setTextColor(Color.WHITE); btnAuto.setBackgroundColor(Color.parseColor("#6A1B9A"));
        btnAuto.setOnClickListener(v -> runAutoCrop());
        bottom.addView(btnAuto, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnWhole = new Button(this); btnWhole.setText("Весь"); btnWhole.setAllCaps(false);
        btnWhole.setOnClickListener(v -> cropView.selectWholeFrame());
        LinearLayout.LayoutParams lpW = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lpW.leftMargin = dp(6);
        bottom.addView(btnWhole, lpW);

        Button btnCancel = new Button(this); btnCancel.setText("Отмена"); btnCancel.setAllCaps(false);
        btnCancel.setOnClickListener(v -> { setResult(RESULT_CANCELED); finish(); });
        LinearLayout.LayoutParams lpC = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lpC.leftMargin = dp(6);
        bottom.addView(btnCancel, lpC);

        Button btnOk = new Button(this); btnOk.setText("Готово"); btnOk.setAllCaps(false);
        btnOk.setTextColor(Color.WHITE); btnOk.setBackgroundColor(Color.parseColor("#2E7D32"));
        btnOk.setOnClickListener(v -> applySelection());
        LinearLayout.LayoutParams lpO = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lpO.leftMargin = dp(6);
        bottom.addView(btnOk, lpO);

        root.addView(bottom);
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                Insets sb = ins.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
                v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            } else {
                v.setPadding(ins.getSystemWindowInsetLeft(), ins.getSystemWindowInsetTop(),
                        ins.getSystemWindowInsetRight(), ins.getSystemWindowInsetBottom());
            }
            return ins;
        });
        setContentView(root);

        videoUri = getIntent().getParcelableExtra(EXTRA_URI);
        double timeSec = getIntent().getDoubleExtra(EXTRA_TIME, 0);
        if (videoUri == null) { finish(); return; }
        etTime.setText(formatTime(timeSec));

        curX0 = getIntent().getFloatExtra(EXTRA_X0, 0.02f);
        curY0 = getIntent().getFloatExtra(EXTRA_Y0, 0.62f);
        curW  = getIntent().getFloatExtra(EXTRA_W,  0.96f);
        curH  = getIntent().getFloatExtra(EXTRA_H,  0.38f);

        cropView.setOnCropChangedListener((ax, ay, aw, ah) -> {
            curX0 = ax; curY0 = ay; curW = aw; curH = ah;
            updateInfo();
        });

        sbTimeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean u) {
                if (u) {
                    etTime.setText(formatTime(p));
                    tvTimeline.setText(formatTime(p) + " / " + formatTime(durationSec));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { loadFrameWith(s.getProgress()); }
        });

        new Thread(() -> {
            long dSec = TabsProcessor.getVideoInfo(this, videoUri)[0] / 1000L;
            runOnUiThread(() -> {
                durationSec = dSec;
                if (dSec > 0) {
                    sbTimeline.setMax((int) dSec);
                    sbTimeline.setProgress((int) Math.min(dSec, Math.max(0, Math.round(timeSec))));
                    sbTimeline.setEnabled(true);
                    tvTimeline.setText(formatTime(timeSec) + " / " + formatTime(dSec));
                }
            });
        }).start();

        loadFrameWith(timeSec);
    }

    private void runAutoCrop() {
        tvInfo.setText("Ищу рамку табов по видео...");
        new Thread(() -> {
            float[] r = TabsProcessor.autoDetectCrop(this, videoUri);
            runOnUiThread(() -> {
                curX0 = r[0]; curY0 = r[1]; curW = r[2]; curH = r[3];
                if (cropView.hasBitmap()) cropView.setCropNormalized(curX0, curY0, curW, curH);
                updateInfo();
                Toast.makeText(this, "Рамка найдена автоматически", Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    private void markTime(boolean isStart) {
        double t;
        try { t = parseTime(etTime.getText().toString(), 0); } catch (Exception e) { return; }
        if (isStart) { chosenStartSec = t; Toast.makeText(this, "От: " + formatTime(t), Toast.LENGTH_SHORT).show(); }
        else { chosenEndSec = t; Toast.makeText(this, "До: " + formatTime(t), Toast.LENGTH_SHORT).show(); }
        updateInfo();
    }

    private void updateInfo() {
        String s = String.format(Locale.US, "X0=%.3f Y0=%.3f W=%.3f H=%.3f", curX0, curY0, curW, curH);
        if (chosenStartSec != null) s += " | От=" + formatTime(chosenStartSec);
        if (chosenEndSec != null) s += " | До=" + formatTime(chosenEndSec);
        tvInfo.setText(s);
    }

    private void loadFrame() {
        double t;
        try { t = parseTime(etTime.getText().toString(), 0); } catch (Exception e) { return; }
        if (durationSec > 0) {
            sbTimeline.setProgress((int) Math.min(durationSec, Math.max(0, Math.round(t))));
            tvTimeline.setText(formatTime(t) + " / " + formatTime(durationSec));
        }
        loadFrameWith(t);
    }

    private void loadFrameWith(double timeSec) {
        if (cropView.hasBitmap()) {
            float[] r = cropView.getCropNormalized();
            curX0 = r[0]; curY0 = r[1]; curW = r[2]; curH = r[3];
        }
        final int gen = ++loadGen;
        tvInfo.setText("Загрузка кадра...");
        new Thread(() -> {
            try {
                Bitmap bmp = TabsProcessor.extractFrame(this, videoUri, timeSec);
                runOnUiThread(() -> {
                    if (gen != loadGen) return;
                    cropView.setBitmap(bmp);
                    cropView.setCropNormalized(curX0, curY0, curW, curH);
                    float[] r = cropView.getCropNormalized();
                    curX0 = r[0]; curY0 = r[1]; curW = r[2]; curH = r[3];
                    updateInfo();
                });
            } catch (Exception e) {
                runOnUiThread(() -> { if (gen == loadGen) tvInfo.setText("Ошибка: " + e.getMessage()); });
            }
        }).start();
    }

    private void applySelection() {
        float[] r = cropView.hasBitmap() ? cropView.getCropNormalized() : new float[]{curX0, curY0, curW, curH};
        Intent d = new Intent();
        d.putExtra(EXTRA_X0, r[0]); d.putExtra(EXTRA_Y0, r[1]); d.putExtra(EXTRA_W, r[2]); d.putExtra(EXTRA_H, r[3]);
        if (chosenStartSec != null) d.putExtra(EXTRA_START_OUT, chosenStartSec);
        if (chosenEndSec != null) d.putExtra(EXTRA_END_OUT, chosenEndSec);
        setResult(RESULT_OK, d);
        finish();
    }

    private String formatTime(double sec) {
        int t = Math.max(0, (int) Math.round(sec));
        return String.format(Locale.US, "%d:%02d", t / 60, t % 60);
    }

    private double parseTime(String s, double def) {
        s = s == null ? "" : s.trim();
        if (s.isEmpty()) return def;
        String[] p = s.split(":");
        if (p.length == 1) return Double.parseDouble(p[0]);
        if (p.length == 2) return Double.parseDouble(p[0]) * 60 + Double.parseDouble(p[1]);
        return Double.parseDouble(p[0]) * 3600 + Double.parseDouble(p[1]) * 60 + Double.parseDouble(p[2]);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
