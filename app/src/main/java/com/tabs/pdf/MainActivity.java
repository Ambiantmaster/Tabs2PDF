package com.tabs.pdf;

import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.*;
import android.text.InputType;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainActivity extends Activity {
    private static final int REQ_PICK_VIDEO = 101, REQ_SAVE_DOC = 102, REQ_CROP = 103;
    private static final String PREFS = "tabs2pdf";

    private Uri videoUri = null, lastPdfUri = null;
    private String videoBaseName = "tabs", lastPdfName = "";
    private TabsProcessor.Result lastRes = null;
    private int lastCols = 1, lastRows = 6;
    private boolean lastLight = false, lastLineNums = false;

    private TextView tvFile, tvStatus, tvChange, tvTopChange;
    private RadioButton rb1Col, rb2Col;
    private CheckBox cbLight, cbAutoTrim, cbAutoCrop, cbLineNums;
    private EditText etStart, etEnd, etX0, etY0, etW, etH;
    private SeekBar sbChange, sbTopChange;
    private Button btnPick, btnRun, btnOpen, btnSaveAs, btnCrop;
    private ProgressBar progressBar;
    private volatile boolean busy = false;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#121212"));
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setOnApplyWindowInsetsListener((v, ins) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets sb = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(sb.left, sb.top, sb.right, sb.bottom);
            } else {
                v.setPadding(ins.getSystemWindowInsetLeft(), ins.getSystemWindowInsetTop(),
                        ins.getSystemWindowInsetRight(), ins.getSystemWindowInsetBottom());
            }
            return ins;
        });

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = dp(18);
        root.setPadding(p, dp(16), p, p);
        scroll.addView(root);

        TextView title = new TextView(this);
        title.setText("Tabs2PDF v2.0 OCR");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Авто-рамка, чистка видео-полосы и обрезка концовки");
        sub.setTextColor(Color.parseColor("#A5A5A5"));
        sub.setTextSize(13);
        sub.setPadding(0, dp(4), 0, dp(14));
        root.addView(sub);

        btnPick = makeBtn("Выбрать видео (MP4)", "#2A2A2A");
        btnPick.setOnClickListener(v -> {
            if (busy) return;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("video/*");
            startActivityForResult(i, REQ_PICK_VIDEO);
        });
        root.addView(btnPick);

        tvFile = new TextView(this);
        tvFile.setText("Видео не выбрано (можно также через «Поделиться»)");
        tvFile.setTextColor(Color.parseColor("#CCCCCC"));
        tvFile.setTextSize(13);
        tvFile.setPadding(0, dp(8), 0, dp(12));
        root.addView(tvFile);

        TextView lblFmt = new TextView(this);
        lblFmt.setText("Формат PDF:");
        lblFmt.setTextColor(Color.WHITE);
        lblFmt.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(lblFmt);

        RadioGroup rg = new RadioGroup(this);
        rb1Col = new RadioButton(this); rb1Col.setText("1 колонка (6 строк / стр — под телефон)"); rb1Col.setTextColor(Color.WHITE);
        rb2Col = new RadioButton(this); rb2Col.setText("2 колонки (16 строк / стр — планшет / А4)"); rb2Col.setTextColor(Color.WHITE);
        rg.addView(rb1Col); rg.addView(rb2Col); rb1Col.setChecked(true);
        root.addView(rg);

        cbLight = new CheckBox(this); cbLight.setText("Белый фон (чёрным по белому для печати)"); cbLight.setTextColor(Color.WHITE); cbLight.setPadding(0, dp(6), 0, dp(2)); root.addView(cbLight);
        cbAutoCrop = new CheckBox(this); cbAutoCrop.setText("Авто-рамка (находить область табов самой)"); cbAutoCrop.setTextColor(Color.parseColor("#80CBC4")); cbAutoCrop.setPadding(0, dp(2), 0, dp(2)); root.addView(cbAutoCrop);
        cbAutoTrim = new CheckBox(this); cbAutoTrim.setText("Авто-обрезка концовки после текста песни"); cbAutoTrim.setTextColor(Color.WHITE); cbAutoTrim.setPadding(0, dp(2), 0, dp(2)); root.addView(cbAutoTrim);
        cbLineNums = new CheckBox(this); cbLineNums.setText("Номера строк (1, 2, ...)"); cbLineNums.setTextColor(Color.WHITE); cbLineNums.setPadding(0, dp(2), 0, dp(10)); root.addView(cbLineNums);

        TextView lblTime = new TextView(this); lblTime.setText("Интервал (необязательно):"); lblTime.setTextColor(Color.parseColor("#CCCCCC")); lblTime.setTextSize(13); root.addView(lblTime);
        LinearLayout rowTime = new LinearLayout(this); rowTime.setOrientation(LinearLayout.HORIZONTAL); rowTime.setPadding(0, dp(6), 0, dp(10));
        etStart = makeInput("От (0:00)", ""); etEnd = makeInput("До (3:40)", "");
        LinearLayout.LayoutParams lpHalf = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lpHalf.setMarginEnd(dp(8));
        rowTime.addView(etStart, lpHalf); rowTime.addView(etEnd, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(rowTime);

        TextView lblCrop = new TextView(this); lblCrop.setText("Область табов (X0, Y0, Ширина, Высота):"); lblCrop.setTextColor(Color.parseColor("#CCCCCC")); lblCrop.setTextSize(13); root.addView(lblCrop);
        LinearLayout rowCrop = new LinearLayout(this); rowCrop.setOrientation(LinearLayout.HORIZONTAL); rowCrop.setPadding(0, dp(6), 0, dp(6));
        etX0 = makeNumInput("0.02"); etY0 = makeNumInput("0.62"); etW = makeNumInput("0.96"); etH = makeNumInput("0.38");
        for (int i = 0; i < 4; i++) {
            EditText e = (i==0 ? etX0 : i==1 ? etY0 : i==2 ? etW : etH);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 3) lp.setMarginEnd(dp(6)); rowCrop.addView(e, lp);
        }
        root.addView(rowCrop);

        btnCrop = makeBtn("🎯 Предпросмотр и ручная рамка", "#6A1B9A");
        LinearLayout.LayoutParams lpCropBtn = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpCropBtn.topMargin = dp(4); lpCropBtn.bottomMargin = dp(12);
        btnCrop.setOnClickListener(v -> openCropSelector()); root.addView(btnCrop, lpCropBtn);

        TextView lblSens = new TextView(this); lblSens.setText("Чувствительность:"); lblSens.setTextColor(Color.parseColor("#CCCCCC")); lblSens.setTextSize(13); root.addView(lblSens);
        tvChange = new TextView(this); tvChange.setTextColor(Color.WHITE); tvChange.setTextSize(13); root.addView(tvChange);
        sbChange = new SeekBar(this); sbChange.setMax(100); root.addView(sbChange);
        tvTopChange = new TextView(this); tvTopChange.setTextColor(Color.WHITE); tvTopChange.setTextSize(13); root.addView(tvTopChange);
        sbTopChange = new SeekBar(this); sbTopChange.setMax(100); root.addView(sbTopChange);
        SeekBar.OnSeekBarChangeListener sbl = new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int pr, boolean u) { updateSensLabels(); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        };
        sbChange.setOnSeekBarChangeListener(sbl); sbTopChange.setOnSeekBarChangeListener(sbl);

        btnRun = makeBtn("Создать PDF", "#2E7D32");
        LinearLayout.LayoutParams lpRun = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lpRun.topMargin = dp(12);
        btnRun.setOnClickListener(v -> { if (busy) { cancelled.set(true); tvStatus.setText("Остановка..."); } else startConvert(); });
        root.addView(btnRun, lpRun);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); progressBar.setMax(100);
        LinearLayout.LayoutParams lpProg = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lpProg.topMargin = dp(12);
        root.addView(progressBar, lpProg);

        tvStatus = new TextView(this); tvStatus.setTextColor(Color.parseColor("#A5D6A7")); tvStatus.setTextSize(14); tvStatus.setPadding(0, dp(8), 0, dp(10)); root.addView(tvStatus);

        btnOpen = makeBtn("Открыть PDF", "#1565C0"); btnOpen.setVisibility(View.GONE);
        btnOpen.setOnClickListener(v -> openLastPdf()); root.addView(btnOpen);

        btnSaveAs = makeBtn("Сохранить в другую папку...", "#37474F"); btnSaveAs.setVisibility(View.GONE);
        LinearLayout.LayoutParams lpSaveAs = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT); lpSaveAs.topMargin = dp(8);
        btnSaveAs.setOnClickListener(v -> launchSaveAs()); root.addView(btnSaveAs, lpSaveAs);

        setContentView(scroll);
        loadPrefs();
        handleIntent(getIntent());
    }

    private void updateSensLabels() {
        tvChange.setText(String.format(Locale.US, "  Порог смены таба: %.2f", 0.10 + sbChange.getProgress() * 0.005));
        tvTopChange.setText(String.format(Locale.US, "  Порог смены припева: %.2f", 0.10 + sbTopChange.getProgress() * 0.004));
    }

    private void loadPrefs() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        etStart.setText(sp.getString("start", "")); etEnd.setText(sp.getString("end", ""));
        etX0.setText(sp.getString("x0", "0.02")); etY0.setText(sp.getString("y0", "0.62"));
        etW.setText(sp.getString("w", "0.96")); etH.setText(sp.getString("h", "0.38"));
        sbChange.setProgress(sp.getInt("change", 50)); sbTopChange.setProgress(sp.getInt("topChange", 37));
        cbLight.setChecked(sp.getBoolean("light", false));
        cbAutoCrop.setChecked(sp.getBoolean("autoCrop", true));
        cbAutoTrim.setChecked(sp.getBoolean("autoTrim", true));
        cbLineNums.setChecked(sp.getBoolean("lineNums", false));
        if (sp.getBoolean("twoCols", false)) rb2Col.setChecked(true); else rb1Col.setChecked(true);
        updateSensLabels();
    }

    private void savePrefs() {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("start", etStart.getText().toString()).putString("end", etEnd.getText().toString())
                .putString("x0", etX0.getText().toString()).putString("y0", etY0.getText().toString())
                .putString("w", etW.getText().toString()).putString("h", etH.getText().toString())
                .putInt("change", sbChange.getProgress()).putInt("topChange", sbTopChange.getProgress())
                .putBoolean("light", cbLight.isChecked()).putBoolean("autoCrop", cbAutoCrop.isChecked())
                .putBoolean("autoTrim", cbAutoTrim.isChecked()).putBoolean("lineNums", cbLineNums.isChecked()).putBoolean("twoCols", rb2Col.isChecked()).apply();
    }

    private void openCropSelector() {
        if (videoUri == null) { Toast.makeText(this, "Сначала выбери видео", Toast.LENGTH_SHORT).show(); return; }
        double previewTime = 0; try { previewTime = Math.max(0, parseTime(etStart.getText().toString(), 0)); } catch (Exception ignored) {}
        Intent intent = new Intent(this, CropActivity.class);
        intent.putExtra(CropActivity.EXTRA_URI, videoUri); intent.putExtra(CropActivity.EXTRA_TIME, previewTime);
        intent.putExtra(CropActivity.EXTRA_X0, parseFloatSafe(etX0.getText().toString(), 0.02f));
        intent.putExtra(CropActivity.EXTRA_Y0, parseFloatSafe(etY0.getText().toString(), 0.62f));
        intent.putExtra(CropActivity.EXTRA_W,  parseFloatSafe(etW.getText().toString(),  0.96f));
        intent.putExtra(CropActivity.EXTRA_H,  parseFloatSafe(etH.getText().toString(),  0.38f));
        startActivityForResult(intent, REQ_CROP);
    }

    private float parseFloatSafe(String s, float def) { try { return Float.parseFloat(s.trim().replace(',', '.')); } catch (Exception e) { return def; } }
    private String formatTime(double sec) { int t = Math.max(0, (int) Math.round(sec)); return String.format(Locale.US, "%d:%02d", t/60, t%60); }

    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent); handleIntent(intent); }
    private void handleIntent(Intent intent) {
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (uri != null) setSelectedVideo(uri);
        }
    }

    private void setSelectedVideo(Uri uri) {
        videoUri = uri; String name = getFileName(uri); int dot = name.lastIndexOf('.');
        videoBaseName = (dot > 0 ? name.substring(0, dot) : name).replaceAll("[\\\\/:*?\"<>|]", "_");
        tvFile.setText("Выбрано: " + name); btnOpen.setVisibility(View.GONE); btnSaveAs.setVisibility(View.GONE);
    }

    private String getFileName(Uri uri) {
        String name = "video.mp4";
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && c.getString(idx) != null && !c.getString(idx).isEmpty()) name = c.getString(idx);
            }
        } catch (Exception ignored) {}
        return name;
    }

    private double parseTime(String s, double defVal) {
        s = s.trim(); if (s.isEmpty()) return defVal; String[] parts = s.split(":");
        if (parts.length == 1) return Double.parseDouble(parts[0]);
        if (parts.length == 2) return Double.parseDouble(parts[0]) * 60 + Double.parseDouble(parts[1]);
        if (parts.length == 3) return Double.parseDouble(parts[0]) * 3600 + Double.parseDouble(parts[1]) * 60 + Double.parseDouble(parts[2]);
        throw new IllegalArgumentException("Неверное время: " + s);
    }

    private void startConvert() {
        if (videoUri == null) { Toast.makeText(this, "Сначала выбери видео", Toast.LENGTH_SHORT).show(); return; }
        final double startSec, endSec, manX0, manY0, manW, manH;
        try {
            startSec = parseTime(etStart.getText().toString(), 0); endSec = parseTime(etEnd.getText().toString(), -1);
            manX0 = Double.parseDouble(etX0.getText().toString().trim().replace(',', '.'));
            manY0 = Double.parseDouble(etY0.getText().toString().trim().replace(',', '.'));
            manW  = Double.parseDouble(etW.getText().toString().trim().replace(',', '.'));
            manH  = Double.parseDouble(etH.getText().toString().trim().replace(',', '.'));
        } catch (Exception e) { Toast.makeText(this, "Проверь числа/время: " + e.getMessage(), Toast.LENGTH_LONG).show(); return; }

        final double changeThr = 0.10 + sbChange.getProgress() * 0.005, topChangeThr = 0.10 + sbTopChange.getProgress() * 0.004;
        final int cols = rb2Col.isChecked() ? 2 : 1, rows = cols == 2 ? 8 : 6;
        final boolean light = cbLight.isChecked(), autoTrim = cbAutoTrim.isChecked(), autoCrop = cbAutoCrop.isChecked(), lineNums = cbLineNums.isChecked();
        final String outName = videoBaseName + (cols == 2 ? "_2col.pdf" : "_phone.pdf");

        savePrefs();
        busy = true; cancelled.set(false); btnPick.setEnabled(false); btnCrop.setEnabled(false);
        btnRun.setText("Остановить"); btnOpen.setVisibility(View.GONE); btnSaveAs.setVisibility(View.GONE);
        progressBar.setProgress(0); tvStatus.setText(autoCrop ? "Авто-поиск рамки табов..." : "Запуск декодера...");

        new Thread(() -> {
            try {
                double x0 = manX0, y0 = manY0, cw = manW, ch = manH;
                if (autoCrop) {
                    float[] ac = TabsProcessor.autoDetectCrop(this, videoUri);
                    x0 = ac[0]; y0 = ac[1]; cw = ac[2]; ch = ac[3];
                    final float fx0 = ac[0], fy0 = ac[1], fw = ac[2], fh = ac[3];
                    runOnUiThread(() -> {
                        etX0.setText(String.format(Locale.US, "%.4f", fx0));
                        etY0.setText(String.format(Locale.US, "%.4f", fy0));
                        etW.setText(String.format(Locale.US, "%.4f", fw));
                        etH.setText(String.format(Locale.US, "%.4f", fh));
                    });
                }

                TabsProcessor.Result res = TabsProcessor.processVideo(
                        this, videoUri, startSec, endSec, x0, y0, cw, ch, changeThr, topChangeThr, autoTrim,
                        (pct, count, text) -> runOnUiThread(() -> { progressBar.setProgress(pct); tvStatus.setText(text + " • строк: " + count); }),
                        cancelled
                );
                lastRes = res; lastCols = cols; lastRows = rows; lastLight = light; lastLineNums = lineNums; lastPdfName = outName;

                if (Build.VERSION.SDK_INT >= 29) {
                    String[] saved = saveToDownloadsQ(res, outName, cols, rows, light, lineNums);
                    runOnUiThread(() -> {
                        lastPdfUri = Uri.parse(saved[0]); lastPdfName = saved[1];
                        String trimInfo = res.trimmedTail > 0 ? " (отрезано аутро: " + res.trimmedTail + ")" : "";
                        tvStatus.setText("Готово! " + res.lines.size() + " строк" + trimInfo + "\nПапка Download/" + lastPdfName);
                        btnOpen.setVisibility(View.VISIBLE); btnSaveAs.setVisibility(View.VISIBLE);
                    });
                } else runOnUiThread(() -> launchSaveAs());
            } catch (Exception e) {
                runOnUiThread(() -> tvStatus.setText("Ошибка: " + e.getMessage()));
            } finally {
                runOnUiThread(() -> { busy = false; btnPick.setEnabled(true); btnCrop.setEnabled(true); btnRun.setText("Создать PDF"); });
            }
        }).start();
    }

    private String[] saveToDownloadsQ(TabsProcessor.Result res, String outName, int cols, int rows, boolean light, boolean lineNums) throws Exception {
        String safeName = outName.replaceAll("[\\\\/:*?\"<>|]", "_");
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
        cv.put(MediaStore.Downloads.MIME_TYPE, "application/pdf");
        cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

        ContentResolver cr = getContentResolver();
        Uri outUri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
        if (outUri == null) throw new Exception("Не удалось создать файл в Download");

        try (OutputStream os = cr.openOutputStream(outUri)) {
            if (os == null) throw new Exception("Нет потока записи PDF");
            TabsProcessor.writePdf(res, os, cols, rows, light, lineNums);
        }
        String realName = safeName;
        try (Cursor c = cr.query(outUri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null && !c.getString(0).isEmpty()) realName = c.getString(0);
        } catch (Exception ignored) {}
        return new String[]{outUri.toString(), realName};
    }

    private void launchSaveAs() {
        if (lastRes == null) return;
        Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        save.addCategory(Intent.CATEGORY_OPENABLE); save.setType("application/pdf");
        save.putExtra(Intent.EXTRA_TITLE, lastPdfName.isEmpty() ? "tabs.pdf" : lastPdfName);
        startActivityForResult(save, REQ_SAVE_DOC);
    }

    private void openLastPdf() {
        if (lastPdfUri == null) return;
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(lastPdfUri, "application/pdf");
        view.setClipData(ClipData.newRawUri("PDF", lastPdfUri));
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(Intent.createChooser(view, "Открыть PDF")); }
        catch (ActivityNotFoundException e) { Toast.makeText(this, "Сохранено в Download/" + lastPdfName, Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_VIDEO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            try { getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Exception ignored) {}
            setSelectedVideo(uri);
        } else if (requestCode == REQ_SAVE_DOC && resultCode == RESULT_OK && data != null && data.getData() != null) {
            Uri uri = data.getData();
            if (lastRes != null) {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    TabsProcessor.writePdf(lastRes, os, lastCols, lastRows, lastLight, lastLineNums);
                    lastPdfUri = uri; lastPdfName = getFileName(uri);
                    tvStatus.setText("Сохранено: " + lastPdfName + " (" + lastRes.lines.size() + " строк)");
                    btnOpen.setVisibility(View.VISIBLE); btnSaveAs.setVisibility(View.VISIBLE);
                } catch (Exception e) { tvStatus.setText("Ошибка сохранения: " + e.getMessage()); }
            }
        } else if (requestCode == REQ_CROP && resultCode == RESULT_OK && data != null) {
            etX0.setText(String.format(Locale.US, "%.4f", data.getFloatExtra(CropActivity.EXTRA_X0, 0.02f)));
            etY0.setText(String.format(Locale.US, "%.4f", data.getFloatExtra(CropActivity.EXTRA_Y0, 0.62f)));
            etW.setText(String.format(Locale.US, "%.4f", data.getFloatExtra(CropActivity.EXTRA_W, 0.96f)));
            etH.setText(String.format(Locale.US, "%.4f", data.getFloatExtra(CropActivity.EXTRA_H, 0.38f)));
            cbAutoCrop.setChecked(false);
            if (data.hasExtra(CropActivity.EXTRA_START_OUT)) etStart.setText(formatTime(data.getDoubleExtra(CropActivity.EXTRA_START_OUT, 0)));
            if (data.hasExtra(CropActivity.EXTRA_END_OUT)) etEnd.setText(formatTime(data.getDoubleExtra(CropActivity.EXTRA_END_OUT, 0)));
            tvStatus.setText("Рамка задана вручную (Авто-рамка выключена).");
        }
    }

    @Override protected void onDestroy() { super.onDestroy(); cancelled.set(true); }
    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
    private Button makeBtn(String text, String colorHex) {
        Button b = new Button(this); b.setText(text); b.setTextColor(Color.WHITE); b.setAllCaps(false); b.setTextSize(15); b.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable(); gd.setColor(Color.parseColor(colorHex)); gd.setCornerRadius(dp(10));
        b.setBackground(gd); b.setPadding(dp(14), dp(12), dp(14), dp(12)); return b;
    }
    private EditText makeInput(String hint, String val) {
        EditText e = new EditText(this); e.setHint(hint); e.setText(val); e.setTextColor(Color.WHITE); e.setHintTextColor(Color.parseColor("#777777"));
        e.setTextSize(14); e.setSingleLine(true);
        GradientDrawable gd = new GradientDrawable(); gd.setColor(Color.parseColor("#1E1E1E")); gd.setCornerRadius(dp(8)); gd.setStroke(dp(1), Color.parseColor("#333333"));
        e.setBackground(gd); e.setPadding(dp(10), dp(8), dp(10), dp(8)); return e;
    }
    private EditText makeNumInput(String val) {
        EditText e = makeInput("", val); e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL); e.setGravity(Gravity.CENTER); return e;
    }
}
