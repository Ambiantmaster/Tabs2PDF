package com.tabs.pdf;

import android.content.Context;
import android.graphics.*;
import android.media.*;
import android.net.Uri;
import android.os.Build;
import com.googlecode.tesseract.android.TessBaseAPI;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.Deflater;

public class TabsProcessor {

    public static final int FPS = 4;
    public static final double EMPTY = 0.004;
    public static final int MIN_FRAMES = 3;

    private static final int TOP_W = 128, TOP_H = 24;
    private static final int TAB_W = 128, TAB_H = 40;
    private static final int STRUM_W = 128, STRUM_H = 40;

    public interface ProgressCallback {
        void onProgress(int pct, int linesFound, String text);
    }

    public static class Result {
        public final List<byte[]> lines;
        public final int cw, ch;
        public final boolean isLightTheme;
        public final int trimmedTail;
        public Result(List<byte[]> lines, int cw, int ch, boolean isLightTheme, int trimmedTail) {
            this.lines = lines; this.cw = cw; this.ch = ch;
            this.isLightTheme = isLightTheme; this.trimmedTail = trimmedTail;
        }
    }

    private static class FrameMasks {
        final int bgLum;
        final boolean[] fg, ink;
        final int fgCount, bgCount;
        FrameMasks(int bgLum, boolean[] fg, boolean[] ink, int fgCount, int bgCount) {
            this.bgLum = bgLum;
            this.fg = fg; this.ink = ink;
            this.fgCount = fgCount; this.bgCount = bgCount;
        }
    }

    private static class StaffLayout {
        final boolean hasTab;
        final int staffTopY, staffBotY, staffStartX, staffEndX, lyrEndX;
        StaffLayout(boolean hasTab, int staffTopY, int staffBotY, int staffStartX, int staffEndX, int lyrEndX) {
            this.hasTab = hasTab;
            this.staffTopY = staffTopY;
            this.staffBotY = staffBotY;
            this.staffStartX = staffStartX;
            this.staffEndX = staffEndX;
            this.lyrEndX = lyrEndX;
        }
    }

    private static class OcrAnalysis {
        final boolean hasLyrics;
        final boolean isTutorial;
        final String lyricNorm;
        OcrAnalysis(boolean hasLyrics, boolean isTutorial, String lyricNorm) {
            this.hasLyrics = hasLyrics;
            this.isTutorial = isTutorial;
            this.lyricNorm = lyricNorm;
        }
    }

    private static class LineEntry {
        byte[] frame;
        long startPtsUs, endPtsUs, gapBeforeUs;
        boolean hasLyr, hasTopStrip, isTutorialMarker, hasTab, isStrum;
        byte[] topThumb, tabThumb, strumThumb;
        double strumFillRatio;
        String ocrLyricNorm;

        LineEntry(byte[] frame, long startPtsUs, long endPtsUs, long gapBeforeUs,
                  boolean hasLyr, boolean hasTopStrip, boolean isTutorialMarker, boolean hasTab, boolean isStrum,
                  byte[] topThumb, byte[] tabThumb, byte[] strumThumb, double strumFillRatio, String ocrLyricNorm) {
            this.frame = frame;
            this.startPtsUs = startPtsUs;
            this.endPtsUs = endPtsUs;
            this.gapBeforeUs = gapBeforeUs;
            this.hasLyr = hasLyr;
            this.hasTopStrip = hasTopStrip;
            this.isTutorialMarker = isTutorialMarker;
            this.hasTab = hasTab;
            this.isStrum = isStrum;
            this.topThumb = topThumb;
            this.tabThumb = tabThumb;
            this.strumThumb = strumThumb;
            this.strumFillRatio = strumFillRatio;
            this.ocrLyricNorm = ocrLyricNorm;
        }

        void copyFrom(LineEntry o) {
            this.frame = o.frame;
            this.endPtsUs = o.endPtsUs;
            this.hasLyr = o.hasLyr;
            this.hasTopStrip = o.hasTopStrip;
            this.isTutorialMarker = o.isTutorialMarker;
            this.hasTab = o.hasTab;
            this.isStrum = o.isStrum;
            this.topThumb = o.topThumb;
            this.tabThumb = o.tabThumb;
            this.strumThumb = o.strumThumb;
            this.strumFillRatio = o.strumFillRatio;
            this.ocrLyricNorm = o.ocrLyricNorm;
        }
    }

    private static final byte[] Y_LUT = new byte[256];
    static {
        for (int i = 0; i < 256; i++) {
            int v = ((i - 16) * 255) / 219;
            Y_LUT[i] = (byte) Math.max(0, Math.min(255, v));
        }
    }

    public static long[] getVideoInfo(Context ctx, Uri uri) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        long durMs = 0; int rot = 0;
        try {
            r.setDataSource(ctx, uri);
            String ds = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (ds != null) durMs = Long.parseLong(ds.trim());
            String rs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if (rs != null) rot = ((Integer.parseInt(rs.trim()) % 360) + 360) % 360;
        } catch (Exception ignored) {
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
        return new long[]{durMs, rot};
    }

    public static Bitmap extractFrame(Context ctx, Uri uri, double timeSec) throws Exception {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(ctx, uri);
            long timeUs = (long) (Math.max(0, timeSec) * 1_000_000.0);
            Bitmap bmp = null;
            if (Build.VERSION.SDK_INT >= 27) {
                try { bmp = r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, 1280, 1280); } catch (Exception ignored) {}
                if (bmp == null) try { bmp = r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1280, 1280); } catch (Exception ignored) {}
            }
            if (bmp == null) try { bmp = r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST); } catch (Exception ignored) {}
            if (bmp == null) try { bmp = r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC); } catch (Exception ignored) {}
            if (bmp == null) bmp = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (bmp == null) throw new Exception("Не удалось получить кадр из видео");
            return bmp;
        } finally {
            try { r.release(); } catch (Exception ignored) {}
        }
    }

    public static float[] autoDetectCrop(Context ctx, Uri uri) {
        long durMs = getVideoInfo(ctx, uri)[0];
        double[] fracs = {0.10, 0.24, 0.38, 0.52, 0.66, 0.80};
        List<int[]> frames = new ArrayList<>();
        int sw = 0, sh = 0;
        for (double f : fracs) {
            double t = durMs > 2000 ? (durMs / 1000.0) * f : (f * 10.0);
            try {
                Bitmap bmp = extractFrame(ctx, uri, t);
                int bw = bmp.getWidth(), bh = bmp.getHeight();
                if (sw == 0) { sw = 320; sh = Math.max(90, Math.round(320f * bh / Math.max(1, bw))); }
                Bitmap sm = Bitmap.createScaledBitmap(bmp, sw, sh, true);
                if (sm != bmp) bmp.recycle();
                int[] px = new int[sw * sh];
                sm.getPixels(px, 0, sw, 0, 0, sw, sh);
                sm.recycle();
                int[] y = new int[sw * sh];
                for (int i = 0; i < px.length; i++) {
                    int c = px[i];
                    y[i] = (77 * ((c >> 16) & 0xFF) + 150 * ((c >> 8) & 0xFF) + 29 * (c & 0xFF)) >> 8;
                }
                frames.add(y);
            } catch (Exception ignored) {}
        }
        if (frames.isEmpty() || sw == 0 || sh == 0) return new float[]{0.02f, 0.62f, 0.96f, 0.38f};

        int darkCnt = 0, lightCnt = 0, yHalf = sh * 55 / 100;
        for (int[] y : frames) {
            for (int r = yHalf; r < sh; r++) {
                int row = r * sw;
                for (int c = 0; c < sw; c++) {
                    int v = y[row + c];
                    if (v < 55) darkCnt++; else if (v > 200) lightCnt++;
                }
            }
        }
        boolean isDark = darkCnt >= lightCnt;

        int[] rowVotes = new int[sh], rowTxt = new int[sh];
        @SuppressWarnings("unchecked") List<Integer>[] rowS = new List[sh], rowE = new List[sh];
        for (int r = 0; r < sh; r++) { rowS[r] = new ArrayList<>(); rowE[r] = new ArrayList<>(); }

        for (int[] y : frames) {
            for (int r = 0; r < sh; r++) {
                int row = r * sw, bgCnt = 0, flatBg = 0, strokeCnt = 0, blobCnt = 0;
                int firstFg = sw, lastFg = -1, firstBg = sw, lastBg = -1;
                for (int c = 0; c < sw; c++) {
                    int v = y[row + c];
                    boolean bg = isDark ? (v < 60) : (v > 195);
                    if (bg) {
                        bgCnt++;
                        if (c == 0 || Math.abs(v - y[row + c - 1]) <= 10) flatBg++;
                        if (c < firstBg) firstBg = c;
                        lastBg = c;
                    } else {
                        boolean thin = false;
                        for (int d = -3; d <= 3 && !thin; d++) {
                            int cc = c + d;
                            if (cc >= 0 && cc < sw) {
                                int vv = y[row + cc];
                                if (isDark ? (vv < 60) : (vv > 195)) thin = true;
                            }
                        }
                        for (int d = -3; d <= 3 && !thin; d++) {
                            int rr = r + d;
                            if (rr >= 0 && rr < sh) {
                                int vv = y[rr * sw + c];
                                if (isDark ? (vv < 60) : (vv > 195)) thin = true;
                            }
                        }
                        if (thin) {
                            strokeCnt++;
                            if (c < firstFg) firstFg = c;
                            lastFg = c;
                        } else {
                            blobCnt++;
                        }
                    }
                }
                boolean noPhoto = (blobCnt <= sw * 5 / 100);
                boolean hasPanel = (flatBg >= sw * 35 / 100) && (bgCnt >= sw * 40 / 100 || strokeCnt >= sw * 18 / 100);
                if (noPhoto && hasPanel) {
                    rowVotes[r]++;
                    rowTxt[r] += strokeCnt;
                    int s = Math.min(firstBg, firstFg), e = Math.max(lastBg, lastFg);
                    if (e > s + sw * 30 / 100) {
                        rowS[r].add(Math.max(0, s));
                        rowE[r].add(Math.min(sw - 1, e));
                    }
                }
            }
        }

        int minVotes = Math.max(2, frames.size() / 3);
        int bestYA = -1, bestYB = -1; long bestScore = -1; int curA = -1;
        for (int r = 0; r <= sh; r++) {
            boolean ok = r < sh && rowVotes[r] >= minVotes;
            if (ok) { if (curA < 0) curA = r; }
            else if (curA >= 0) {
                int yB = r - 1;
                if (yB - curA + 1 >= sh * 10 / 100) {
                    long sumTxt = 0; for (int k = curA; k <= yB; k++) sumTxt += rowTxt[k];
                    if (sumTxt >= 10) {
                        long sc = sumTxt * (yB > sh * 60 / 100 ? 3 : 1);
                        if (sc > bestScore) { bestScore = sc; bestYA = curA; bestYB = yB; }
                    }
                }
                curA = -1;
            }
        }
        if (bestYA < 0) return new float[]{0.02f, 0.62f, 0.96f, 0.38f};

        int minRowTxt = Math.max(2, frames.size());
        while (bestYA < bestYB && rowTxt[bestYA] < minRowTxt) bestYA++;
        while (bestYB > bestYA && rowTxt[bestYB] < minRowTxt) bestYB--;

        List<Integer> ss = new ArrayList<>(), ee = new ArrayList<>();
        for (int r = bestYA; r <= bestYB; r++) { ss.addAll(rowS[r]); ee.addAll(rowE[r]); }
        int x0 = 0, x1 = sw;
        if (!ss.isEmpty() && !ee.isEmpty()) {
            Collections.sort(ss); Collections.sort(ee);
            x0 = ss.get(Math.min(ss.size() - 1, ss.size() * 15 / 100));
            x1 = ee.get(Math.min(ee.size() - 1, ee.size() * 85 / 100)) + 1;
        }
        x0 = Math.max(0, x0 - 2); x1 = Math.min(sw, x1 + 2);
        if (x0 <= 4) x0 = 0; if (x1 >= sw - 4) x1 = sw;
        int y0 = Math.max(0, bestYA - 2), y1 = Math.min(sh, bestYB + 3);
        if (y1 >= sh - 4) y1 = sh;

        float x0f = x0 / (float) sw, y0f = y0 / (float) sh;
        float wf = Math.max(0.25f, (x1 - x0) / (float) sw), hf = Math.max(0.12f, (y1 - y0) / (float) sh);
        return new float[]{x0f, y0f, Math.min(1f - x0f, wf), Math.min(1f - y0f, hf)};
    }

    private static TessBaseAPI initTesseract(Context ctx) {
        try {
            File tessRoot = new File(ctx.getFilesDir(), "tess_v1");
            File tessData = new File(tessRoot, "tessdata");
            if (!tessData.exists() && !tessData.mkdirs()) return null;

            String[] langs = {"rus", "eng"};
            for (String lang : langs) {
                String fname = lang + ".traineddata";
                File out = new File(tessData, fname);
                if (!out.exists() || out.length() < 100_000L) {
                    try (InputStream is = ctx.getAssets().open("tessdata/" + fname);
                         OutputStream os = new FileOutputStream(out)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                    }
                }
            }

            TessBaseAPI tess = new TessBaseAPI();
            if (!tess.init(tessRoot.getAbsolutePath(), "rus+eng", TessBaseAPI.OEM_LSTM_ONLY)) {
                tess.recycle();
                return null;
            }
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
            return tess;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Result processVideo(
            Context ctx, Uri uri, double startSec, double endSec,
            double x0f, double y0f, double cwf, double chf,
            double changeThr, double topChangeThr, boolean autoTrim,
            ProgressCallback cb, AtomicBoolean cancelled
    ) throws Exception {
        if (cb != null) cb.onProgress(0, 0, "Загрузка OCR словарей...");
        TessBaseAPI tess = initTesseract(ctx);

        long[] vinfo = getVideoInfo(ctx, uri);
        int rot = (int) vinfo[1];

        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(ctx, uri, null);
            int track = -1; MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("video/")) { track = i; format = f; break; }
            }
            if (track < 0 || format == null) throw new Exception("В файле не найдена видеодорожка");
            extractor.selectTrack(track);
            if (rot == 0 && format.containsKey(MediaFormat.KEY_ROTATION)) {
                rot = ((format.getInteger(MediaFormat.KEY_ROTATION) % 360) + 360) % 360;
            }

            long durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : (vinfo[0] * 1000L);
            long startUs = startSec > 0 ? (long) (startSec * 1_000_000.0) : 0L;
            long endUs = endSec > 0 ? (long) (endSec * 1_000_000.0) : -1L;
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            try {
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                codec.configure(format, null, null, 0);
            } catch (Exception e) {
                codec.release(); codec = MediaCodec.createDecoderByType(mime);
                codec.configure(extractor.getTrackFormat(track), null, null, 0);
            }
            codec.start();

            boolean fullRange = isFullRange(format);
            long stepUs = 1_000_000L / FPS, nextSampleUs = startUs;
            List<LineEntry> entries = new ArrayList<>();
            List<byte[]> seg = new ArrayList<>();
            List<Boolean> segTopStrip = new ArrayList<>();

            boolean[] prevInk = null;
            boolean[] prevStrumFilled = null;
            boolean prevHasLyr = false, prevHasTab = false;
            int prevLyrY1 = 0, prevLyrEndX = 0;

            long segStartPts = -1L, segEndPts = -1L, segGapBefore = 0L;
            long lastTabPts = -1L, lastLyricPts = -1L;
            int lyricSegCount = 0;

            int darkVotes = 0, lightVotes = 0;
            boolean themeLocked = false, isLightTheme = false;
            int x0 = 0, y0 = 0, cw = 0, ch = 0, size = 0, lyrY0 = 0;
            byte[] rowTmp = null;

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, outputDone = false, pendingEos = false;
            int lastPct = -1;

            while (!outputDone) {
                if (cancelled != null && cancelled.get()) throw new Exception("Отменено");
                if (!inputDone) {
                    int inIdx = codec.dequeueInputBuffer(10_000);
                    if (inIdx >= 0) {
                        if (pendingEos) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                            int sz = extractor.readSampleData(inBuf, 0);
                            if (sz < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inputDone = true;
                            } else {
                                long pts = extractor.getSampleTime();
                                codec.queueInputBuffer(inIdx, 0, sz, pts, 0);
                                extractor.advance();
                                if (endUs > 0 && pts > endUs + 2_000_000L) pendingEos = true;
                            }
                        }
                    }
                }

                int outIdx = codec.dequeueOutputBuffer(info, 10_000);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    fullRange = isFullRange(codec.getOutputFormat());
                } else if (outIdx >= 0) {
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    long pts = info.presentationTimeUs;
                    if (endUs > 0 && pts > endUs) { codec.releaseOutputBuffer(outIdx, false); outputDone = true; continue; }

                    if (info.size > 0 && pts >= nextSampleUs) {
                        Image img = codec.getOutputImage(outIdx);
                        if (img != null) {
                            try {
                                Rect crop = img.getCropRect();
                                int W = crop.width(), H = crop.height();
                                int dispW = (rot == 90 || rot == 270) ? H : W;
                                int dispH = (rot == 90 || rot == 270) ? W : H;
                                if (cw == 0) {
                                    x0 = Math.max(0, Math.min((int) (dispW * x0f), dispW - 4));
                                    y0 = Math.max(0, Math.min((int) (dispH * y0f), dispH - 8));
                                    cw = Math.min(((int) (dispW * cwf)) / 2 * 2, (dispW - x0) / 2 * 2);
                                    ch = Math.min(((int) (dispH * chf)) / 2 * 2, (dispH - y0) / 2 * 2);
                                    if (cw < 16 || ch < 16) throw new Exception("Слишком маленькая область обрезки");
                                    size = cw * ch;
                                    lyrY0 = (int) (ch * 0.015);
                                    rowTmp = new byte[cw];
                                }

                                byte[] frame = extractCrop(img, crop, rot, x0, y0, cw, ch, fullRange, rowTmp);
                                boolean frameLight;
                                if (!themeLocked) {
                                    int cntD = 0, cntB = 0;
                                    for (int k = 0; k < size; k++) { int v = frame[k] & 0xFF; if (v < 55) cntD++; if (v > 100) cntB++; }
                                    frameLight = cntB > cntD;
                                    if ((cntD >= 0.005 * size && cntB >= 0.005 * size) && (cntD >= 0.55 * size || cntB >= 0.55 * size)) {
                                        if (frameLight) lightVotes++; else darkVotes++;
                                        isLightTheme = lightVotes > darkVotes;
                                        if (Math.abs(lightVotes - darkVotes) >= 5) themeLocked = true;
                                    }
                                } else frameLight = isLightTheme;

                                int wiped = cleanTopVideoStrip(frame, cw, ch, frameLight);
                                boolean topStrip = wiped >= Math.max(10, (int) (ch * 0.045));

                                FrameMasks masks = buildMasks(frame, size, frameLight);
                                boolean hasTabs = (masks.fgCount >= EMPTY * size) && (masks.bgCount >= 0.55 * size);
                                if (!hasTabs) {
                                    if (!seg.isEmpty()) {
                                        LineEntry saved = saveSegment(tess, seg, segTopStrip, entries, segStartPts, segEndPts, segGapBefore,
                                                cw, ch, lyrY0, changeThr, topChangeThr, isLightTheme);
                                        if (saved != null && saved.hasLyr && !saved.isTutorialMarker) {
                                            lyricSegCount++;
                                            lastLyricPts = saved.endPtsUs;
                                        }
                                        seg.clear(); segTopStrip.clear();
                                    }
                                    prevInk = null;
                                    prevStrumFilled = null;
                                } else {
                                    StaffLayout layout = detectStaffLayout(masks.fg, cw, ch);
                                    int lyrY1 = layout.hasTab ? layout.staffTopY : (int) (ch * 0.215);
                                    boolean hasLyr = hasRealLyrics(masks.ink, cw, 0, layout.lyrEndX, lyrY0, lyrY1);
                                    boolean[] curStrumFilled = layout.hasTab ? null : fillEnclosedHoles(masks.fg, cw, ch);

                                    if (prevInk != null) {
                                        boolean split;
                                        if (hasLyr && prevHasLyr) {
                                            int cmpY1 = Math.min(lyrY1, prevLyrY1);
                                            int cmpX1 = Math.min(layout.lyrEndX, prevLyrEndX);
                                            double lyrDiff = diffRatioRect(masks.ink, prevInk, cw, 0, cmpX1, 0, cmpY1);
                                            double lyrThr = Math.min(topChangeThr, (tess != null) ? 0.12 : 0.18);
                                            if (lyrDiff > lyrThr || layout.hasTab != prevHasTab) {
                                                split = true;
                                            } else if (layout.hasTab) {
                                                double tabDiff = diffRatioRect(masks.ink, prevInk, cw, layout.staffStartX, layout.staffEndX, layout.staffTopY, layout.staffBotY);
                                                split = tabDiff > Math.max(0.32, Math.min(0.45, changeThr));
                                            } else {
                                                double strumDiff = diffRatioRect(curStrumFilled, prevStrumFilled, cw, 0, cmpX1, cmpY1, ch);
                                                split = strumDiff > Math.min(changeThr, 0.28);
                                            }
                                        } else if (!hasLyr && !prevHasLyr && !layout.hasTab && !prevHasTab && prevStrumFilled != null) {
                                            double strumDiff = diffRatio(curStrumFilled, prevStrumFilled, size);
                                            split = strumDiff > Math.min(changeThr, 0.28);
                                        } else {
                                            double thr = Math.min(changeThr, 0.26);
                                            split = diffRatio(masks.ink, prevInk, size) > thr;
                                        }

                                        if (split) {
                                            LineEntry saved = saveSegment(tess, seg, segTopStrip, entries, segStartPts, segEndPts, segGapBefore,
                                                    cw, ch, lyrY0, changeThr, topChangeThr, isLightTheme);
                                            if (saved != null && saved.hasLyr && !saved.isTutorialMarker) {
                                                lyricSegCount++;
                                                lastLyricPts = saved.endPtsUs;
                                            }
                                            seg.clear(); segTopStrip.clear();
                                        }
                                    }

                                    if (seg.isEmpty()) {
                                        segStartPts = pts;
                                        segGapBefore = (lastTabPts >= 0) ? Math.max(0L, pts - lastTabPts) : 0L;
                                    }
                                    segEndPts = pts;
                                    lastTabPts = pts;
                                    if (tess == null && hasLyr && !topStrip && seg.size() >= 2) lastLyricPts = pts;

                                    if (seg.size() < 60) { seg.add(frame); segTopStrip.add(topStrip); }
                                    prevInk = masks.ink;
                                    prevStrumFilled = curStrumFilled;
                                    prevHasLyr = hasLyr;
                                    prevHasTab = layout.hasTab;
                                    prevLyrY1 = lyrY1;
                                    prevLyrEndX = layout.lyrEndX;
                                }
                            } finally { img.close(); }
                        }
                        while (nextSampleUs <= pts) nextSampleUs += stepUs;
                        if (cb != null) {
                            long span = (endUs > 0 ? endUs : durationUs) - startUs;
                            int pct = span > 0 ? (int) Math.min(99, Math.max(0, (pts - startUs) * 100 / span)) : 0;
                            if (pct != lastPct) { lastPct = pct; cb.onProgress(pct, entries.size(), "Анализ" + (tess != null ? " (OCR)" : "") + ": " + pct + "%"); }
                        }

                        if (autoTrim && endUs <= 0 && lyricSegCount >= 4 && lastLyricPts >= 0) {
                            long sinceLyr = pts - lastLyricPts;
                            if ((pts - startUs >= 150_000_000L && sinceLyr >= 50_000_000L)
                                    || (pts - startUs >= 330_000_000L && sinceLyr >= 20_000_000L)
                                    || (pts - startUs >= 450_000_000L)) {
                                codec.releaseOutputBuffer(outIdx, false);
                                outputDone = true;
                                continue;
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if (eos) outputDone = true;
                }
            }

            if (!seg.isEmpty()) {
                saveSegment(tess, seg, segTopStrip, entries, segStartPts, segEndPts, segGapBefore, cw, ch, lyrY0, changeThr, topChangeThr, isLightTheme);
            }
            if (entries.isEmpty()) throw new Exception("Табов в кадре не нашёл. Проверь область обрезки или время.");

            int trimmedTail = 0;
            if (autoTrim && entries.size() > 2) {
                int cutAt = findTutorialCut(entries);
                if (cutAt < entries.size()) {
                    trimmedTail = entries.size() - cutAt;
                    entries = new ArrayList<>(entries.subList(0, cutAt));
                }
            }
            pruneDesyncDuplicates(entries);

            List<byte[]> lines = new ArrayList<>(entries.size());
            for (LineEntry e : entries) lines.add(e.frame);
            if (cb != null) cb.onProgress(100, lines.size(), "Сборка PDF (" + lines.size() + " строк)");
            return new Result(lines, cw, ch, isLightTheme, trimmedTail);
        } finally {
            if (tess != null) { try { tess.recycle(); } catch (Exception ignored) {} }
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} try { codec.release(); } catch (Exception ignored) {} }
            try { extractor.release(); } catch (Exception ignored) {}
        }
    }

    private static OcrAnalysis runAndAnalyzeOcr(
            TessBaseAPI tess, byte[] frame, int cw, int x1, int y1, int bgLum, boolean isLightTheme
    ) {
        if (tess == null || x1 < 16 || y1 < 8) return null;
        Bitmap raw = null, scaled = null, padded = null;
        try {
            int[] px = new int[x1 * y1];
            for (int y = 0; y < y1; y++) {
                int srcOff = y * cw;
                int dstOff = y * x1;
                for (int x = 0; x < x1; x++) {
                    int orig = frame[srcOff + x] & 0xFF;
                    int dist = isLightTheme ? (bgLum - orig) : (orig - bgLum);
                    int g;
                    if (dist < 35) {
                        g = 255;
                    } else {
                        int val = 255 - Math.min(255, (dist - 35) * 255 / 135);
                        g = Math.max(0, val);
                    }
                    px[dstOff + x] = Color.rgb(g, g, g);
                }
            }
            raw = Bitmap.createBitmap(px, x1, y1, Bitmap.Config.ARGB_8888);
            int scale = y1 < 110 ? 2 : 1;
            scaled = (scale > 1) ? Bitmap.createScaledBitmap(raw, x1 * scale, y1 * scale, true) : raw;
            padded = Bitmap.createBitmap(scaled.getWidth() + 32, scaled.getHeight() + 32, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(padded);
            canvas.drawColor(Color.WHITE);
            canvas.drawBitmap(scaled, 16, 16, null);

            tess.setImage(padded);
            String rawTxt = tess.getUTF8Text();
            String confTxt = tess.getConfidentText(38, TessBaseAPI.PageIteratorLevel.RIL_WORD);
            tess.clear();

            return parseOcrText(rawTxt != null ? rawTxt : "", confTxt != null ? confTxt : "");
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (padded != null) padded.recycle();
            if (scaled != null && scaled != raw) scaled.recycle();
            if (raw != null) raw.recycle();
        }
    }

    private static OcrAnalysis parseOcrText(String rawTxt, String confTxt) {
        String source = !confTxt.trim().isEmpty() ? confTxt : rawTxt;
        List<String> words = extractWords(source);
        int cyrLetters = 0, lyricWords = 0;
        StringBuilder norm = new StringBuilder();

        for (String w : words) {
            if (isChordToken(w)) continue;
            int cyr = 0, lat = 0;
            for (int i = 0; i < w.length(); i++) {
                char c = w.charAt(i);
                if (c >= '\u0400' && c <= '\u04FF') cyr++;
                else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) lat++;
            }
            cyrLetters += cyr;
            if (cyr >= 2 || lat >= 2) {
                lyricWords++;
                if (norm.length() > 0) norm.append(' ');
                norm.append(normalizeCyrWord(w));
            } else if (cyr == 1 && w.length() == 1) {
                if (norm.length() > 0) norm.append(' ');
                norm.append(normalizeCyrWord(w));
            }
        }

        String normAll = (rawTxt + " " + confTxt).toLowerCase(Locale.ROOT).replace('ё', 'е');
        boolean hardTutorial = normAll.contains("номер лада")
                || normAll.contains("открытая струна")
                || normAll.contains("открытые струны")
                || normAll.contains("детальный разбор")
                || normAll.contains("подробный разбор")
                || normAll.contains("схема боя")
                || normAll.contains("как играть")
                || normAll.contains("подписывай")
                || normAll.contains("подпишись")
                || normAll.contains("спасибо за просмотр");

        boolean headerTutorial = (lyricWords <= 3 && cyrLetters <= 22) && (
                normAll.contains("вступление")
                || normAll.contains("разбор")
                || normAll.contains("аккорды")
                || normAll.contains("обучение")
                || normAll.contains("перебор")
        );

        boolean hasLyrics = (cyrLetters >= 4) || (lyricWords >= 2);
        return new OcrAnalysis(hasLyrics, hardTutorial || headerTutorial, norm.toString());
    }

    private static List<String> extractWords(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '#' || c == '/' || c == '+') {
                cur.append(c);
            } else if (cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static boolean isChordToken(String t) {
        int n = t.length();
        if (n < 1 || n > 9) return false;
        char c0 = t.charAt(0);
        if (!((c0 >= 'A' && c0 <= 'H') || (c0 >= 'a' && c0 <= 'h'))) return false;
        if (n == 1) return c0 >= 'A' && c0 <= 'H';
        for (int i = 0; i < n; i++) {
            char c = t.charAt(i);
            if (c >= '\u0400' && c <= '\u04FF') return false;
        }
        String lo = t.toLowerCase(Locale.US);
        return lo.matches("[a-h][#b]?(m|maj|min|sus|dim|aug|add)?[0-9]{0,2}(/[a-h][#b]?)?");
    }

    private static String normalizeCyrWord(String w) {
        String lo = w.toLowerCase(Locale.ROOT).replace('ё', 'е');
        int cyr = 0, lat = 0;
        for (int i = 0; i < lo.length(); i++) {
            char c = lo.charAt(i);
            if (c >= '\u0400' && c <= '\u04FF') cyr++;
            else if (c >= 'a' && c <= 'z') lat++;
        }
        if (cyr > 0 && lat > 0) {
            StringBuilder sb = new StringBuilder(lo.length());
            for (int i = 0; i < lo.length(); i++) {
                char c = lo.charAt(i);
                if (c == 'a') sb.append('а');
                else if (c == 'c') sb.append('с');
                else if (c == 'e') sb.append('е');
                else if (c == 'o') sb.append('о');
                else if (c == 'p') sb.append('р');
                else if (c == 'x') sb.append('х');
                else if (c == 'k') sb.append('к');
                else if (c == 'm') sb.append('м');
                else if (c == 't') sb.append('т');
                else sb.append(c);
            }
            return sb.toString();
        }
        return lo;
    }

    private static double textSimilarity(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        if (a.equals(b)) return 1.0;
        int n = a.length(), m = b.length();
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = (ca == b.charAt(j - 1)) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev; prev = cur; cur = tmp;
        }
        return 1.0 - prev[m] / (double) Math.max(n, m);
    }

    private static long frameDist(byte[] a, byte[] b, int size, int step) {
        long sum = 0;
        for (int k = 0; k < size; k += step) {
            sum += Math.abs((a[k] & 0xFF) - (b[k] & 0xFF));
        }
        return sum;
    }

    private static int selectBestFrame(List<byte[]> seg, List<Boolean> segTopStrip, int cw, int ch) {
        int n = seg.size();
        if (n <= 1) return 0;
        int size = cw * ch;
        int step = Math.max(1, size / 4096);
        int samples = (size + step - 1) / step;

        long[] dAdj = new long[n - 1];
        for (int i = 0; i < n - 1; i++) {
            dAdj[i] = frameDist(seg.get(i), seg.get(i + 1), size, step);
        }

        long[] instab = new long[n];
        long minInstab = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            long dL = (i > 0) ? dAdj[i - 1] : dAdj[0];
            long dR = (i + 1 < n) ? dAdj[i] : dAdj[n - 2];
            instab[i] = dL + dR;
            if (instab[i] < minInstab) minInstab = instab[i];
        }

        long tieTol = minInstab + Math.max(minInstab / 5L, samples * 2L);
        int bestIdx = n / 2;
        boolean bestClean = false, found = false;
        long bestSharp = -1;

        for (int i = 0; i < n; i++) {
            if (instab[i] > tieTol) continue;
            boolean clean = !segTopStrip.get(i);
            long sh = sharpness(seg.get(i), cw, ch);
            if (!found || (clean && !bestClean) || (clean == bestClean && sh > bestSharp)) {
                found = true;
                bestClean = clean;
                bestSharp = sh;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    private static boolean sameLyric(LineEntry a, LineEntry b) {
        if (!a.hasLyr || !b.hasLyr) return false;
        if (a.ocrLyricNorm != null && b.ocrLyricNorm != null
                && !a.ocrLyricNorm.isEmpty() && !b.ocrLyricNorm.isEmpty()
                && Math.min(a.ocrLyricNorm.length(), b.ocrLyricNorm.length()) >= 6) {
            return textSimilarity(a.ocrLyricNorm, b.ocrLyricNorm) >= 0.84;
        }
        return a.topThumb != null && b.topThumb != null
                && diffThumbsAligned(a.topThumb, b.topThumb, TOP_W, TOP_H, 2, 2, 1)[0] < 0.16;
    }

    private static boolean sameContentStrict(LineEntry a, LineEntry b) {
        if (a.hasTab != b.hasTab) return false;
        if (a.hasTab) {
            if (a.tabThumb == null || b.tabThumb == null) return false;
            double[] td = diffThumbsAligned(a.tabThumb, b.tabThumb, TAB_W, TAB_H, 2, 2, 4);
            return td[0] < 0.14 && td[1] < 0.24;
        }
        if (a.strumThumb == null || b.strumThumb == null) return false;
        return diffThumbsAligned(a.strumThumb, b.strumThumb, STRUM_W, STRUM_H, 2, 2, 1)[0] < 0.12;
    }

    private static boolean sameContentLoose(LineEntry a, LineEntry b) {
        if (a.hasTab != b.hasTab) return false;
        if (a.hasTab) {
            if (a.tabThumb == null || b.tabThumb == null) return false;
            double[] td = diffThumbsAligned(a.tabThumb, b.tabThumb, TAB_W, TAB_H, 2, 2, 4);
            return td[0] < 0.24 && td[1] < 0.36;
        }
        if (a.strumThumb == null || b.strumThumb == null) return false;
        return diffThumbsAligned(a.strumThumb, b.strumThumb, STRUM_W, STRUM_H, 2, 2, 1)[0] < 0.24;
    }

    private static int pruneDesyncDuplicates(List<LineEntry> entries) {
        int removed = 0, i = 1;
        while (i + 1 < entries.size()) {
            LineEntry prev = entries.get(i - 1);
            LineEntry cur = entries.get(i);
            LineEntry next = entries.get(i + 1);
            boolean dupLyrEarly = sameContentStrict(prev, cur) && sameLyric(cur, next);
            boolean dupTabEarly = sameLyric(prev, cur) && sameContentStrict(cur, next);
            if (dupLyrEarly || dupTabEarly) {
                prev.endPtsUs = Math.max(prev.endPtsUs, cur.endPtsUs);
                entries.remove(i);
                removed++;
            } else {
                i++;
            }
        }
        return removed;
    }

    private static int matchOpeningAt(List<LineEntry> entries, List<LineEntry> opening, int startIdx) {
        if (!sameLyric(entries.get(startIdx), opening.get(0))
                || !sameContentLoose(entries.get(startIdx), opening.get(0))) {
            return -1;
        }
        int k = startIdx + 1, oi = 1, limit = Math.min(entries.size(), startIdx + 8);
        while (k < limit && oi < opening.size()) {
            LineEntry cur = entries.get(k);
            if (cur.hasLyr) {
                if (sameLyric(cur, opening.get(oi)) && sameContentLoose(cur, opening.get(oi))) {
                    oi++;
                    if (oi == opening.size()) return k;
                } else if (!sameLyric(cur, opening.get(oi - 1))) {
                    return -1;
                }
            }
            k++;
        }
        return -1;
    }

    private static int findOpeningReplayCut(List<LineEntry> entries, int firstLyricIdx) {
        int n = entries.size();
        if (firstLyricIdx < 0 || n < 12) return -1;

        List<LineEntry> opening = new ArrayList<>(3);
        int lastOpenIdx = firstLyricIdx;
        for (int k = firstLyricIdx; k < Math.min(n, firstLyricIdx + 8) && opening.size() < 3; k++) {
            LineEntry e = entries.get(k);
            if (!e.hasLyr) continue;
            if (opening.isEmpty() || !sameLyric(opening.get(opening.size() - 1), e)) {
                opening.add(e);
                lastOpenIdx = k;
            }
        }
        if (opening.size() < 3) return -1;

        int minStart = Math.max(lastOpenIdx + 4, n * 6 / 10);
        for (int i = minStart; i < n - 2; i++) {
            LineEntry e = entries.get(i);
            if (!e.hasLyr) continue;
            boolean hasBreak = !entries.get(i - 1).hasLyr || e.gapBeforeUs >= 1_500_000L;
            if (!hasBreak) continue;

            int endMatch = matchOpeningAt(entries, opening, i);
            if (endMatch < 0) continue;

            boolean repeatedMid = false;
            for (int m = lastOpenIdx + 1; m < i; m++) {
                if (matchOpeningAt(entries, opening, m) >= 0) {
                    repeatedMid = true;
                    break;
                }
            }
            if (repeatedMid) continue;

            int cardsAfter = n - (endMatch + 1);
            if (cardsAfter <= 6 || hasNonLyricBlockAhead(entries, endMatch + 1, 60_000_000L)) {
                return i;
            }
        }
        return -1;
    }

    private static int findTutorialCut(List<LineEntry> entries) {
        int n = entries.size();
        int tabCount = 0, lyricCount = 0, firstLyricIdx = -1, cleanPrefix = 0;
        for (int i = 0; i < n; i++) {
            LineEntry e = entries.get(i);
            if (e.hasTab) tabCount++;
            if (e.hasLyr) {
                lyricCount++;
                if (firstLyricIdx < 0) firstLyricIdx = i;
            }
            if (!e.hasTopStrip && cleanPrefix == i) cleanPrefix++;
        }

        boolean allowTopStripCut = cleanPrefix >= 4;

        if (lyricCount >= 3 && firstLyricIdx >= 0) {
            int lyricsSeen = 1;
            for (int i = firstLyricIdx + 1; i < n; i++) {
                LineEntry e = entries.get(i);

                // 0) OCR увидел учебную надпись ("номер лада", "открытая струна", "вступление", "разбор")
                if (lyricsSeen >= 4 && e.isTutorialMarker) {
                    return i;
                }

                // 1) Полезла верхняя полоса видео после чистой песни
                if (allowTopStripCut && lyricsSeen >= 4 && e.hasTopStrip) {
                    int stripHits = 0, checkEnd = Math.min(n, i + 5);
                    for (int k = i; k < checkEnd; k++) {
                        if (entries.get(k).hasTopStrip) stripHits++;
                    }
                    if (stripHits >= 3 || (i >= n - 2 && stripHits == n - i)) return i;
                }

                // 2) Пауза/затемнение (>= 2.8 сек) после 1.5 мин песни
                if (lyricsSeen >= 5 && e.startPtsUs >= 90_000_000L && e.gapBeforeUs >= 2_800_000L) {
                    if (!e.hasLyr) return i;
                    int postLyr = countClusterLyrics(entries, i, 40_000_000L);
                    if (postLyr <= 3 || matchesAnyOpening(e, entries, i) || hasNonLyricBlockAhead(entries, i, 60_000_000L)) {
                        return i;
                    }
                }

                if (e.hasLyr) {
                    lyricsSeen++;
                    continue;
                }
                if (lyricsSeen < 3) continue;

                // 3) Текст вверху пропал на длинный блок
                int j = i;
                while (j + 1 < n && !entries.get(j + 1).hasLyr) j++;

                int runLen = j - i + 1;
                long runDurUs = Math.max(0L, entries.get(j).endPtsUs - e.startPtsUs);
                boolean hasPauseGap = e.gapBeforeUs >= 2_500_000L;
                boolean isTitleOrTalking = (!e.hasTab && !e.isStrum) || e.hasTopStrip || e.isTutorialMarker;
                int postLyrics = (j + 1 < n) ? countClusterLyrics(entries, j + 1, 45_000_000L) : 0;

                if (j == n - 1) {
                    if (hasPauseGap || isTitleOrTalking || runLen >= 3 || runDurUs >= 18_000_000L || !e.hasTab) {
                        return i;
                    }
                } else {
                    if ((hasPauseGap && (runLen >= 2 || isTitleOrTalking || postLyrics <= 2))
                            || (runLen >= 4 && runDurUs >= 22_000_000L)
                            || (runDurUs >= 35_000_000L)
                            || (runLen >= 3 && postLyrics <= 2)) {
                        return i;
                    }
                }
                i = j;
            }
        }

        int replayCut = findOpeningReplayCut(entries, firstLyricIdx);
        if (replayCut >= 0) return replayCut;

        int cutAt = n;
        if (tabCount >= 3) {
            while (cutAt > 1 && !entries.get(cutAt - 1).hasTab && !entries.get(cutAt - 1).isStrum) cutAt--;
        }
        return cutAt;
    }

    private static boolean matchesAnyOpening(LineEntry e, List<LineEntry> entries, int maxIdx) {
        if (!e.hasLyr) return false;
        int checked = 0;
        for (int k = 0; k < maxIdx && checked < 4; k++) {
            LineEntry op = entries.get(k);
            if (op.hasLyr) {
                checked++;
                if (!e.ocrLyricNorm.isEmpty() && !op.ocrLyricNorm.isEmpty()) {
                    if (textSimilarity(e.ocrLyricNorm, op.ocrLyricNorm) >= 0.72) return true;
                } else if (e.topThumb != null && op.topThumb != null) {
                    if (diffThumbsAligned(e.topThumb, op.topThumb, TOP_W, TOP_H, 2, 2, 1)[0] < 0.22) return true;
                }
            }
        }
        return false;
    }

    private static boolean hasNonLyricBlockAhead(List<LineEntry> entries, int startIdx, long windowUs) {
        long t0 = entries.get(startIdx).startPtsUs;
        int nonLyrRun = 0;
        for (int k = startIdx; k < entries.size(); k++) {
            LineEntry e = entries.get(k);
            if (e.startPtsUs - t0 > windowUs) break;
            if (!e.hasLyr) {
                nonLyrRun++;
                if (nonLyrRun >= 4) return true;
            } else {
                nonLyrRun = 0;
            }
        }
        return false;
    }

    private static int countClusterLyrics(List<LineEntry> entries, int startIdx, long windowUs) {
        if (startIdx >= entries.size()) return 0;
        long t0 = entries.get(startIdx).startPtsUs;
        int cnt = 0;
        for (int k = startIdx; k < entries.size(); k++) {
            LineEntry e = entries.get(k);
            if (e.startPtsUs - t0 > windowUs) break;
            if (e.hasLyr) cnt++;
        }
        return cnt;
    }

    private static int computeBgLum(byte[] frame, int size, boolean isLightTheme) {
        int[] bins = new int[64];
        int step = size > 100_000 ? 2 : 1;
        for (int i = 0; i < size; i += step) {
            bins[(frame[i] & 0xFF) >> 2]++;
        }
        int lo = isLightTheme ? 44 : 0;
        int hi = isLightTheme ? 63 : 19;
        int bestBin = isLightTheme ? 62 : 2;
        int bestCnt = 0;
        for (int b = lo; b <= hi; b++) {
            if (bins[b] > bestCnt) {
                bestCnt = bins[b];
                bestBin = b;
            }
        }
        return bestBin * 4 + 2;
    }

    private static FrameMasks buildMasks(byte[] frame, int size, boolean isLightTheme) {
        int bgLum = computeBgLum(frame, size, isLightTheme);
        boolean[] fg = new boolean[size];
        boolean[] ink = new boolean[size];
        int fgCount = 0, bgCount = 0, strongCount = 0;

        for (int k = 0; k < size; k++) {
            int v = frame[k] & 0xFF;
            int dist = isLightTheme ? (bgLum - v) : (v - bgLum);
            if (dist > 34) {
                fg[k] = true;
                fgCount++;
                if (dist > 85) {
                    ink[k] = true;
                    strongCount++;
                }
            } else {
                bgCount++;
            }
        }

        if (strongCount < (int) (0.003 * size)) {
            for (int k = 0; k < size; k++) {
                if (fg[k]) {
                    int v = frame[k] & 0xFF;
                    int dist = isLightTheme ? (bgLum - v) : (v - bgLum);
                    ink[k] = dist > 40;
                }
            }
        }
        return new FrameMasks(bgLum, fg, ink, fgCount, bgCount);
    }

    private static StaffLayout detectStaffLayout(boolean[] fg, int cw, int ch) {
        if (cw < 32 || ch < 24) {
            return new StaffLayout(false, ch / 4, ch, 0, cw, cw);
        }
        int buckets = 24;
        int scanW = Math.max(buckets, cw * 72 / 100);
        int maxBandH = Math.max(6, ch / 18);
        boolean[] isLineRow = new boolean[ch];
        boolean[] bucketHit = new boolean[buckets];

        for (int r = 0; r < ch; r++) {
            Arrays.fill(bucketHit, false);
            int row = r * cw;
            for (int c = 0; c < scanW; c++) {
                if (fg[row + c]) bucketHit[c * buckets / scanW] = true;
            }
            int hits = 0;
            for (boolean h : bucketHit) if (h) hits++;
            if (hits >= 11) isLineRow[r] = true;
        }

        List<int[]> bands = new ArrayList<>();
        int runStart = -1;
        for (int r = 0; r <= ch; r++) {
            if (r < ch && isLineRow[r]) {
                if (runStart < 0) runStart = r;
            } else if (runStart >= 0) {
                if (r - runStart <= maxBandH) bands.add(new int[]{runStart, r - 1});
                runStart = -1;
            }
        }

        if (bands.size() >= 3) {
            List<int[]> cluster = new ArrayList<>();
            int idx = bands.size() - 1;
            cluster.add(bands.get(idx));
            int maxGap = Math.max(12, ch * 26 / 100);
            while (idx > 0 && cluster.size() < 6) {
                int[] prev = bands.get(idx - 1);
                int[] cur = bands.get(idx);
                if (cur[0] - prev[1] <= maxGap) {
                    cluster.add(0, prev);
                    idx--;
                } else break;
            }
            if (cluster.size() >= 3) {
                int staffTopY = Math.max(0, cluster.get(0)[0] - Math.max(3, ch / 35));
                int staffBotY = Math.min(ch, cluster.get(cluster.size() - 1)[1] + Math.max(3, ch / 35));
                int[] mids = new int[cluster.size()];
                for (int i = 0; i < cluster.size(); i++) mids[i] = (cluster.get(i)[0] + cluster.get(i)[1]) / 2;

                int staffEndX = cw;
                int gapMinW = Math.max(6, cw / 55);
                int emptyRun = 0;
                int startScanX = cw * 52 / 100;
                for (int c = startScanX; c < cw; c++) {
                    int hits = 0;
                    for (int mid : mids) {
                        boolean hit = false;
                        for (int dr = -1; dr <= 1; dr++) {
                            int rr = mid + dr;
                            if (rr >= 0 && rr < ch && fg[rr * cw + c]) { hit = true; break; }
                        }
                        if (hit) hits++;
                    }
                    if (hits <= 1) {
                        emptyRun++;
                        if (emptyRun >= gapMinW) {
                            staffEndX = Math.max(startScanX, c - emptyRun + 3);
                            break;
                        }
                    } else {
                        emptyRun = 0;
                    }
                }
                int staffStartX = (staffEndX < cw * 90 / 100) ? (cw * 48 / 1000) : 0;
                int lyrEndX = (staffEndX < cw * 90 / 100) ? Math.min(cw, staffEndX + cw / 45) : cw;
                return new StaffLayout(true, staffTopY, staffBotY, staffStartX, staffEndX, lyrEndX);
            }
        }

        int rx0 = cw * 70 / 100, ry0 = ch * 24 / 100, ry1 = ch * 95 / 100;
        int rightFg = countMaskRect(fg, cw, rx0, cw, ry0, ry1);
        int rightArea = Math.max(1, (cw - rx0) * (ry1 - ry0));
        int lyrEndX = (rightFg > rightArea * 0.015) ? rx0 : cw;
        return new StaffLayout(false, (int) (ch * 0.25), ch, 0, lyrEndX, lyrEndX);
    }

    private static boolean[] fillEnclosedHoles(boolean[] fg, int cw, int ch) {
        int n = cw * ch;
        boolean[] bg = new boolean[n];
        int[] q = new int[n];
        int head = 0, tail = 0;

        for (int c = 0; c < cw; c++) {
            if (!fg[c] && !bg[c]) { bg[c] = true; q[tail++] = c; }
            int bot = (ch - 1) * cw + c;
            if (!fg[bot] && !bg[bot]) { bg[bot] = true; q[tail++] = bot; }
        }
        for (int r = 1; r < ch - 1; r++) {
            int left = r * cw;
            if (!fg[left] && !bg[left]) { bg[left] = true; q[tail++] = left; }
            int right = left + cw - 1;
            if (!fg[right] && !bg[right]) { bg[right] = true; q[tail++] = right; }
        }

        while (head < tail) {
            int idx = q[head++];
            int r = idx / cw;
            int c = idx - r * cw;
            if (c > 0 && !bg[idx - 1] && !fg[idx - 1]) { bg[idx - 1] = true; q[tail++] = idx - 1; }
            if (c + 1 < cw && !bg[idx + 1] && !fg[idx + 1]) { bg[idx + 1] = true; q[tail++] = idx + 1; }
            if (r > 0 && !bg[idx - cw] && !fg[idx - cw]) { bg[idx - cw] = true; q[tail++] = idx - cw; }
            if (r + 1 < ch && !bg[idx + cw] && !fg[idx + cw]) { bg[idx + cw] = true; q[tail++] = idx + cw; }
        }

        boolean[] filled = new boolean[n];
        for (int i = 0; i < n; i++) filled[i] = !bg[i];
        return filled;
    }

    private static int cleanTopVideoStrip(byte[] frame, int cw, int ch, boolean isLightTheme) {
        int maxScan = Math.min((int) (ch * 0.38), ch - 16);
        if (maxScan < 10) return 0;

        boolean[] isVideoRow = new boolean[maxScan];
        boolean[] isCleanMargin = new boolean[maxScan];
        int wideRunThr = Math.max(18, cw / 36);
        int medRunThr = Math.max(10, cw / 55);

        for (int r = 0; r < maxScan; r++) {
            int row = r * cw, bgCnt = 0, midCnt = 0;
            int curRun = 0, maxRun = 0;
            for (int c = 0; c < cw; c++) {
                int v = frame[row + c] & 0xFF;
                boolean bg = isLightTheme ? (v > 210) : (v < 45);
                if (bg) {
                    bgCnt++;
                    curRun = 0;
                } else {
                    curRun++;
                    if (curRun > maxRun) maxRun = curRun;
                    if (isLightTheme ? (v >= 100) : (v <= 155)) midCnt++;
                }
            }
            isVideoRow[r] = (maxRun >= wideRunThr)
                    || (bgCnt < cw * 0.65 && maxRun >= medRunThr)
                    || (midCnt > cw * 0.18 && maxRun >= 8);
            isCleanMargin[r] = (bgCnt >= cw * 0.88) && (maxRun < medRunThr);
        }

        int topHits = 0;
        for (int r = 0; r < Math.min(6, maxScan); r++) {
            if (isVideoRow[r]) topHits++;
        }
        if (topHits < 2) return 0;

        int lastVideo = -1, videoRows = 0, cleanStreak = 0;
        for (int r = 0; r < maxScan - 5; r++) {
            if (isVideoRow[r]) {
                videoRows++;
                lastVideo = r;
                cleanStreak = 0;
            } else if (isCleanMargin[r]) {
                cleanStreak++;
                if (cleanStreak >= 5 && lastVideo >= 0) break;
            } else {
                cleanStreak = 0;
            }
        }

        if (lastVideo >= 2 && videoRows >= 3) {
            int cleanAfter = 0;
            for (int k = lastVideo + 1; k < Math.min(maxScan, lastVideo + 7); k++) {
                if (isCleanMargin[k]) cleanAfter++;
            }
            if (cleanAfter >= 4) {
                byte bgVal = (byte) (isLightTheme ? 252 : 12);
                Arrays.fill(frame, 0, (lastVideo + 1) * cw, bgVal);
                return lastVideo + 1;
            }
        }
        return 0;
    }

    private static boolean isFullRange(MediaFormat f) {
        return Build.VERSION.SDK_INT >= 24 && f != null && f.containsKey(MediaFormat.KEY_COLOR_RANGE)
                && f.getInteger(MediaFormat.KEY_COLOR_RANGE) == MediaFormat.COLOR_RANGE_FULL;
    }

    private static byte[] extractCrop(Image img, Rect crop, int rot, int x0, int y0, int cw, int ch, boolean fullRange, byte[] rowTmp) {
        int W = crop.width(), H = crop.height();
        Image.Plane p0 = img.getPlanes()[0]; ByteBuffer buf = p0.getBuffer();
        int rowStride = p0.getRowStride(), pixStride = p0.getPixelStride();
        byte[] out = new byte[cw * ch];
        if (rot == 0 && pixStride == 1) {
            int rx0 = crop.left + x0, ry0 = crop.top + y0;
            for (int r = 0; r < ch; r++) {
                buf.position((ry0 + r) * rowStride + rx0); buf.get(rowTmp, 0, cw);
                int dst = r * cw;
                if (fullRange) System.arraycopy(rowTmp, 0, out, dst, cw);
                else for (int c = 0; c < cw; c++) out[dst + c] = Y_LUT[rowTmp[c] & 0xFF];
            }
        } else {
            for (int r = 0; r < ch; r++) {
                int dst = r * cw, dy = y0 + r;
                for (int c = 0; c < cw; c++) {
                    int dx = x0 + c, lx, ly;
                    if (rot == 90) { lx = dy; ly = H - 1 - dx; }
                    else if (rot == 180) { lx = W - 1 - dx; ly = H - 1 - dy; }
                    else if (rot == 270) { lx = W - 1 - dy; ly = dx; }
                    else { lx = dx; ly = dy; }
                    int v = buf.get((crop.top + ly) * rowStride + (crop.left + lx) * pixStride) & 0xFF;
                    out[dst + c] = fullRange ? (byte) v : Y_LUT[v];
                }
            }
        }
        return out;
    }

    private static boolean hasRealLyrics(boolean[] ink, int cw, int x0, int x1, int y0, int y1) {
        int bandH = y1 - y0;
        int bandW = x1 - x0;
        if (bandH < 8 || bandW < 16) return false;
        int cnt = 0, activeRows = 0;
        int rowThr = Math.max(2, bandW / 90);
        int cols = 24;
        boolean[] colHit = new boolean[cols];
        for (int y = y0; y < y1; y++) {
            int row = y * cw, rCnt = 0;
            for (int x = x0; x < x1; x++) {
                if (ink[row + x]) {
                    cnt++; rCnt++;
                    colHit[(x - x0) * cols / bandW] = true;
                }
            }
            if (rCnt >= rowThr) activeRows++;
        }
        int activeCols = 0;
        for (boolean h : colHit) if (h) activeCols++;
        int bandArea = bandH * bandW;
        return (cnt > 0.004 * bandArea) && (activeRows >= Math.max(3, bandH * 12 / 100)) && (activeCols >= 3);
    }

    private static double diffRatio(boolean[] a, boolean[] b, int len) {
        int xorCnt = 0, orCnt = 0;
        for (int i = 0; i < len; i++) {
            if (a[i] != b[i]) xorCnt++;
            if (a[i] || b[i]) orCnt++;
        }
        return xorCnt / (double) Math.max(orCnt, 1);
    }

    private static double diffRatioRect(boolean[] a, boolean[] b, int cw, int x0, int x1, int y0, int y1) {
        int xorCnt = 0, orCnt = 0;
        for (int y = y0; y < y1; y++) {
            int row = y * cw;
            for (int x = x0; x < x1; x++) {
                boolean av = a[row + x], bv = b[row + x];
                if (av != bv) xorCnt++;
                if (av || bv) orCnt++;
            }
        }
        return xorCnt / (double) Math.max(orCnt, 1);
    }

    private static long sharpness(byte[] frame, int cw, int ch) {
        long sum = 0;
        for (int r = 1; r < ch - 1; r++) {
            int off = r * cw, offUp = off - cw;
            for (int c = 1; c < cw - 1; c++) {
                int v = frame[off + c] & 0xFF;
                sum += Math.abs(v - (frame[off + c - 1] & 0xFF)) + Math.abs(v - (frame[offUp + c] & 0xFF));
            }
        }
        return sum;
    }

    private static byte[] makeSmoothThumb(boolean[] mask, int cw, int x0, int x1, int y0, int y1, int gw, int gh) {
        int w = Math.max(1, x1 - x0), h = Math.max(1, y1 - y0);
        int[] raw = new int[gw * gh];
        for (int y = 0; y < gh; y++) {
            int yy0 = y0 + y * h / gh, yy1 = Math.max(yy0 + 1, y0 + (y + 1) * h / gh);
            for (int x = 0; x < gw; x++) {
                int xx0 = x0 + x * w / gw, xx1 = Math.max(xx0 + 1, x0 + (x + 1) * w / gw);
                int cnt = 0;
                for (int yy = yy0; yy < yy1; yy++) {
                    int row = yy * cw;
                    for (int xx = xx0; xx < xx1; xx++) if (mask[row + xx]) cnt++;
                }
                raw[y * gw + x] = Math.min(255, cnt * 255 / ((yy1 - yy0) * (xx1 - xx0)));
            }
        }
        int[] tmp = new int[gw * gh];
        for (int y = 0; y < gh; y++) {
            int row = y * gw;
            for (int x = 0; x < gw; x++) {
                int l = raw[row + Math.max(0, x - 1)];
                int c = raw[row + x];
                int r = raw[row + Math.min(gw - 1, x + 1)];
                tmp[row + x] = (l + 2 * c + r) >> 2;
            }
        }
        byte[] out = new byte[gw * gh];
        for (int y = 0; y < gh; y++) {
            int rowU = Math.max(0, y - 1) * gw, rowC = y * gw, rowD = Math.min(gh - 1, y + 1) * gw;
            for (int x = 0; x < gw; x++) {
                out[rowC + x] = (byte) ((tmp[rowU + x] + 2 * tmp[rowC + x] + tmp[rowD + x]) >> 2);
            }
        }
        return out;
    }

    private static double[] evalShift(byte[] a, byte[] b, int gw, int gh, int dx, int dy, int quarters) {
        long totalDiff = 0, totalMax = 0;
        long[] qDiff = quarters > 1 ? new long[quarters] : null;
        long[] qMax = quarters > 1 ? new long[quarters] : null;
        for (int y = 0; y < gh; y++) {
            int by = y + dy;
            if (by < 0) by = 0; else if (by >= gh) by = gh - 1;
            int rowA = y * gw, rowB = by * gw;
            for (int x = 0; x < gw; x++) {
                int bx = x + dx;
                if (bx < 0) bx = 0; else if (bx >= gw) bx = gw - 1;
                int av = a[rowA + x] & 0xFF;
                int bv = b[rowB + bx] & 0xFF;
                int d = Math.abs(av - bv);
                int m = Math.max(av, bv);
                totalDiff += d;
                totalMax += m;
                if (quarters > 1) {
                    int q = x * quarters / gw;
                    qDiff[q] += d;
                    qMax[q] += m;
                }
            }
        }
        double gDiff = totalDiff / (double) Math.max(1L, totalMax);
        double maxQ = gDiff;
        if (quarters > 1) {
            maxQ = 0.0;
            long activeThr = Math.max(800L, totalMax / (quarters * 3L));
            for (int q = 0; q < quarters; q++) {
                if (qMax[q] >= activeThr) {
                    double r = qDiff[q] / (double) qMax[q];
                    if (r > maxQ) maxQ = r;
                }
            }
        }
        return new double[]{gDiff, maxQ};
    }

    private static double[] diffThumbsAligned(byte[] a, byte[] b, int gw, int gh, int maxDx, int maxDy, int quarters) {
        double[] res0 = evalShift(a, b, gw, gh, 0, 0, quarters);
        if (res0[0] < 0.06 && (quarters <= 1 || res0[1] < 0.14)) return res0;
        double bestScore = res0[0] + (quarters > 1 ? 0.35 * res0[1] : 0.0);
        double[] best = res0;
        for (int dy = -maxDy; dy <= maxDy; dy++) {
            for (int dx = -maxDx; dx <= maxDx; dx++) {
                if (dx == 0 && dy == 0) continue;
                double[] r = evalShift(a, b, gw, gh, dx, dy, quarters);
                double sc = r[0] + (quarters > 1 ? 0.35 * r[1] : 0.0);
                if (sc < bestScore) { bestScore = sc; best = r; }
            }
        }
        return best;
    }

    private static int countMaskRect(boolean[] m, int cw, int x0, int x1, int y0, int y1) {
        int cnt = 0;
        for (int y = y0; y < y1; y++) {
            int row = y * cw;
            for (int x = x0; x < x1; x++) if (m[row + x]) cnt++;
        }
        return cnt;
    }

    private static boolean isCleanTallGraphic(boolean[] filled, int cw, int ch) {
        int maxRun = 0;
        int minH = Math.max(8, ch * 22 / 100);
        for (int c = 0; c < cw; c += 2) {
            int run = 0;
            for (int r = 0; r < ch; r++) {
                if (filled[r * cw + c]) {
                    run++;
                    if (run > maxRun) maxRun = run;
                } else {
                    run = 0;
                }
            }
        }
        return maxRun >= minH;
    }

    private static LineEntry saveSegment(
            TessBaseAPI tess, List<byte[]> seg, List<Boolean> segTopStrip, List<LineEntry> entries,
            long startPtsUs, long endPtsUs, long gapBeforeUs,
            int cw, int ch, int lyrY0, double changeThr, double topChangeThr, boolean isLightTheme
    ) {
        if (seg.size() < MIN_FRAMES) return null;
        int bestIdx = selectBestFrame(seg, segTopStrip, cw, ch);
        byte[] mid = seg.get(bestIdx);
        boolean topStrip = segTopStrip.get(bestIdx);
        int size = cw * ch;

        FrameMasks masks = buildMasks(mid, size, isLightTheme);
        StaffLayout layout = detectStaffLayout(masks.fg, cw, ch);
        int lyrY1 = layout.hasTab ? layout.staffTopY : (int) (ch * 0.215);
        boolean pixelHasLyr = hasRealLyrics(masks.ink, cw, 0, layout.lyrEndX, lyrY0, lyrY1);
        boolean midHasTab = layout.hasTab;

        String ocrLyricNorm = "";
        boolean isTutorialMarker = false;
        boolean midHasLyr = pixelHasLyr;

        if (tess != null) {
            int topInk = countMaskRect(masks.ink, cw, 0, layout.lyrEndX, 0, lyrY1);
            if (topInk >= 25) {
                OcrAnalysis ocr = runAndAnalyzeOcr(tess, mid, cw, layout.lyrEndX, lyrY1, masks.bgLum, isLightTheme);
                if (ocr != null) {
                    midHasLyr = ocr.hasLyrics;
                    isTutorialMarker = ocr.isTutorial;
                    ocrLyricNorm = ocr.lyricNorm;
                }
            } else {
                midHasLyr = false;
            }
        }

        byte[] topThumb = midHasLyr ? makeSmoothThumb(masks.ink, cw, 0, layout.lyrEndX, 0, lyrY1, TOP_W, TOP_H) : null;
        byte[] tabThumb = midHasTab ? makeSmoothThumb(masks.ink, cw, layout.staffStartX, layout.staffEndX, layout.staffTopY, layout.staffBotY, TAB_W, TAB_H) : null;

        byte[] strumThumb = null;
        double strumFillRatio = 1.0;
        boolean isStrum = false;
        if (!midHasTab) {
            boolean[] filled = fillEnclosedHoles(masks.fg, cw, ch);
            int sx1 = midHasLyr ? layout.lyrEndX : cw;
            int sy0 = midHasLyr ? lyrY1 : 0;
            strumThumb = makeSmoothThumb(filled, cw, 0, sx1, sy0, ch, STRUM_W, STRUM_H);
            if (!midHasLyr) {
                int filledCnt = countMaskRect(filled, cw, 0, cw, 0, ch);
                strumFillRatio = masks.fgCount / (double) Math.max(1, filledCnt);
                isStrum = !topStrip && !isTutorialMarker && masks.bgCount >= (int) (0.60 * size) && isCleanTallGraphic(filled, cw, ch);
            }
        }

        LineEntry cur = new LineEntry(mid, startPtsUs, endPtsUs, gapBeforeUs, midHasLyr, topStrip, isTutorialMarker,
                midHasTab, isStrum, topThumb, tabThumb, strumThumb, strumFillRatio, ocrLyricNorm);

        if (!entries.isEmpty()) {
            LineEntry last = entries.get(entries.size() - 1);
            double topThr = Math.max(0.14, Math.min(0.22, topChangeThr));
            double tabThr = Math.max(0.18, Math.min(0.28, changeThr));
            double strumThr = Math.max(0.16, Math.min(0.28, changeThr));

            if (midHasLyr && last.hasLyr && midHasTab == last.hasTab) {
                boolean textSame;
                if (!ocrLyricNorm.isEmpty() && !last.ocrLyricNorm.isEmpty() && Math.min(ocrLyricNorm.length(), last.ocrLyricNorm.length()) >= 6) {
                    textSame = textSimilarity(ocrLyricNorm, last.ocrLyricNorm) >= 0.84;
                } else {
                    textSame = diffThumbsAligned(topThumb, last.topThumb, TOP_W, TOP_H, 2, 2, 1)[0] < topThr;
                }

                if (textSame) {
                    if (midHasTab) {
                        double[] td = diffThumbsAligned(tabThumb, last.tabThumb, TAB_W, TAB_H, 2, 2, 4);
                        if (td[0] < tabThr && td[1] < 0.34) {
                            last.endPtsUs = endPtsUs;
                            return null;
                        }
                    } else {
                        double stDiff = diffThumbsAligned(strumThumb, last.strumThumb, STRUM_W, STRUM_H, 2, 2, 1)[0];
                        if (stDiff < strumThr) {
                            last.endPtsUs = endPtsUs;
                            return null;
                        }
                    }
                }
            } else if (!midHasLyr && !last.hasLyr) {
                if (midHasTab && last.hasTab) {
                    double[] td = diffThumbsAligned(tabThumb, last.tabThumb, TAB_W, TAB_H, 2, 2, 4);
                    if (td[0] < tabThr && td[1] < 0.34) {
                        last.endPtsUs = endPtsUs;
                        return null;
                    }
                } else if (!midHasTab && !last.hasTab) {
                    double stDiff = diffThumbsAligned(strumThumb, last.strumThumb, STRUM_W, STRUM_H, 2, 2, 1)[0];
                    if (stDiff < strumThr) {
                        if (!topStrip && strumFillRatio < last.strumFillRatio - 0.08) {
                            last.copyFrom(cur);
                        } else {
                            last.endPtsUs = endPtsUs;
                        }
                        return null;
                    }
                }
            }
        }

        entries.add(cur);
        return cur;
    }

    private static class CountOut {
        final OutputStream os; long pos = 0;
        CountOut(OutputStream os) { this.os = os; }
        void write(byte[] b) throws IOException { os.write(b); pos += b.length; }
        void writeAscii(String s) throws IOException { write(s.getBytes(StandardCharsets.US_ASCII)); }
    }

    private static byte[] deflate(byte[] raw) {
        Deflater def = new Deflater(6); def.setInput(raw); def.finish();
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 2);
        byte[] buf = new byte[8192];
        while (!def.finished()) { int n = def.deflate(buf); bos.write(buf, 0, n); }
        def.end(); return bos.toByteArray();
    }

    public static void writePdf(Result res, OutputStream os, int cols, int rows, boolean light) throws IOException {
        writePdf(res, os, cols, rows, light, false);
    }

    public static void writePdf(Result res, OutputStream os, int cols, int rows, boolean light, boolean lineNums) throws IOException {
        List<byte[]> lines = res.lines; int cw = res.cw, ch = res.ch;
        int basePad = 24, baseColGap = 28, rowGap = 12;
        int rawPw = basePad * 2 + cols * cw + (cols - 1) * baseColGap;
        int numGutter = lineNums ? Math.max(42, Math.round(rawPw * 0.030f)) : 0;
        int footerPx = Math.max(44, Math.round(rawPw * 0.036f));

        int padLeft = basePad + numGutter, padRight = basePad;
        int padTop = basePad, padBot = basePad + footerPx;
        int colGap = baseColGap + numGutter;
        int perPage = cols * rows, nPages = (lines.size() + perPage - 1) / perPage;

        int pwPx = padLeft + cols * cw + (cols - 1) * colGap + padRight;
        int phPx = padTop + rows * ch + (rows - 1) * rowGap + padBot;
        double pwPt = 595.0, phPt = Math.round(pwPt * phPx / pwPx * 100.0) / 100.0;
        double sx = pwPt / pwPx, sy = phPt / phPx;

        double lineFontPt = (cols == 2) ? 7.5 : 8.5;
        double pageFontPt = 9.5;
        double gapAfterNum = Math.max(2.0, numGutter * 0.14 * sx);
        double numGray = light ? 0.42 : 0.58;
        double pageGray = light ? 0.30 : 0.78;

        boolean invert = (light != res.isLightTheme);
        byte bg = (byte) (light ? 255 : 14), lineCol = (byte) (light ? 205 : 58);

        int fontId = 3 + nPages * 3;
        int infoId = fontId + 1;

        CountOut out = new CountOut(os);
        out.write(new byte[]{'%', 'P', 'D', 'F', '-', '1', '.', '4', '\n', '%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});
        List<Long> offsets = new ArrayList<>();
        offsets.add(out.pos); out.writeAscii("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        StringBuilder kids = new StringBuilder();
        for (int p = 0; p < nPages; p++) { if (p > 0) kids.append(' '); kids.append(3 + p * 3).append(" 0 R"); }
        offsets.add(out.pos); out.writeAscii("2 0 obj\n<< /Type /Pages /Kids [" + kids + "] /Count " + nPages + " >>\nendobj\n");

        byte[] canvas = new byte[pwPx * phPx];
        for (int p = 0; p < nPages; p++) {
            Arrays.fill(canvas, bg);
            int start = p * perPage, end = Math.min(lines.size(), start + perPage), count = end - start;
            for (int idx = 0; idx < count; idx++) {
                byte[] img = lines.get(start + idx);
                int c = idx / rows, r = idx % rows;
                int x = padLeft + c * (cw + colGap), y = padTop + r * (ch + rowGap);
                for (int rr = 0; rr < ch; rr++) {
                    int srcOff = rr * cw, dstOff = (y + rr) * pwPx + x;
                    if (!invert) {
                        if (light) {
                            for (int cc = 0; cc < cw; cc++) {
                                int v = img[srcOff + cc] & 0xFF;
                                canvas[dstOff + cc] = (byte) (v > 240 ? 255 : v);
                            }
                        } else {
                            System.arraycopy(img, srcOff, canvas, dstOff, cw);
                        }
                    } else {
                        for (int cc = 0; cc < cw; cc++) {
                            int v = img[srcOff + cc] & 0xFF;
                            if (light && v < 16) v = 0;
                            canvas[dstOff + cc] = (byte) (255 - v);
                        }
                    }
                }
                if (r + 1 < rows && idx + 1 < count && (idx + 1) % rows != 0) {
                    int gy = y + ch + rowGap / 2 - 1;
                    Arrays.fill(canvas, gy * pwPx + x, gy * pwPx + x + cw, lineCol);
                    Arrays.fill(canvas, (gy + 1) * pwPx + x, (gy + 1) * pwPx + x + cw, lineCol);
                }
            }
            if (cols == 2 && count > rows) {
                int gx = padLeft + cw + baseColGap / 2 - 1;
                for (int yy = padTop; yy < phPx - padBot; yy++) {
                    canvas[yy * pwPx + gx] = lineCol;
                    canvas[yy * pwPx + gx + 1] = lineCol;
                }
            }

            StringBuilder cs = new StringBuilder();
            cs.append(String.format(Locale.US, "q %.2f 0 0 %.2f 0 0 cm /Im0 Do Q\n", pwPt, phPt));

            if (lineNums) {
                cs.append(String.format(Locale.US, "BT /F1 %.2f Tf %.2f g\n", lineFontPt, numGray));
                for (int idx = 0; idx < count; idx++) {
                    int c = idx / rows, r = idx % rows;
                    int x = padLeft + c * (cw + colGap), y = padTop + r * (ch + rowGap);
                    String numStr = String.valueOf(start + idx + 1);
                    double textW = numStr.length() * 0.556 * lineFontPt;
                    double tx = x * sx - gapAfterNum - textW;
                    double yOffsetPt = Math.max(lineFontPt * 0.95, Math.min(ch * sy, ch * 0.18 * sy));
                    double ty = phPt - y * sy - yOffsetPt;
                    cs.append(String.format(Locale.US, "1 0 0 1 %.2f %.2f Tm (%s) Tj\n", tx, ty, numStr));
                }
                cs.append("ET\n");
            }

            String pageStr = (p + 1) + " / " + nPages;
            double pageTextW = 0.0;
            for (int k = 0; k < pageStr.length(); k++) {
                char ch0 = pageStr.charAt(k);
                pageTextW += ((ch0 == ' ' || ch0 == '/') ? 0.278 : 0.556) * pageFontPt;
            }
            double pxPage = (pwPt - pageTextW) / 2.0;
            double pyPage = Math.max(pageFontPt * 0.5, padBot * sy * 0.5 - pageFontPt * 0.35);
            cs.append(String.format(Locale.US, "BT /F1 %.2f Tf %.2f g 1 0 0 1 %.2f %.2f Tm (%s) Tj ET\n",
                    pageFontPt, pageGray, pxPage, pyPage, pageStr));

            byte[] comp = deflate(canvas);
            int pId = 3 + p * 3, cId = 4 + p * 3, iId = 5 + p * 3;
            offsets.add(out.pos);
            out.writeAscii(String.format(Locale.US,
                    "%d 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 %.2f %.2f] /Resources << /XObject << /Im0 %d 0 R >> /Font << /F1 %d 0 R >> >> /Contents %d 0 R >>\nendobj\n",
                    pId, pwPt, phPt, iId, fontId, cId));
            byte[] streamBytes = cs.toString().getBytes(StandardCharsets.US_ASCII);
            offsets.add(out.pos); out.writeAscii(cId + " 0 obj\n<< /Length " + streamBytes.length + " >>\nstream\n"); out.write(streamBytes); out.writeAscii("\nendstream\nendobj\n");
            offsets.add(out.pos); out.writeAscii(iId + " 0 obj\n<< /Type /XObject /Subtype /Image /Width " + pwPx + " /Height " + phPx + " /ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /FlateDecode /Length " + comp.length + " >>\nstream\n"); out.write(comp); out.writeAscii("\nendstream\nendobj\n");
        }
        offsets.add(out.pos); out.writeAscii(fontId + " 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");
        String date = new SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new Date());
        offsets.add(out.pos); out.writeAscii(infoId + " 0 obj\n<< /Title (Tabs2PDF) /Creator (Tabs2PDF) /CreationDate (D:" + date + ") >>\nendobj\n");
        long xrefOff = out.pos; int totalObjs = offsets.size() + 1;
        out.writeAscii("xref\n0 " + totalObjs + "\n0000000000 65535 f \n");
        for (long off : offsets) out.writeAscii(String.format(Locale.US, "%010d 00000 n \n", off));
        out.writeAscii("trailer\n<< /Size " + totalObjs + " /Root 1 0 R /Info " + infoId + " 0 R >>\nstartxref\n" + xrefOff + "\n%%EOF\n");
        os.flush();
    }
}
