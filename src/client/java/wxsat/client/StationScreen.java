/*
 * Copyright 2026 BA3MCP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package wxsat.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.network.chat.Component;
import wxsat.Georef;
import wxsat.Images;
import wxsat.MapProjection;

/**
 * SatDump-style in-game weather satellite workbench (wxsat).
 * Tabs: Recorder / Decoder / Viewer (+Projection) / Scheduler / Satellites / Products / Settings.
 */
final class StationScreen extends Screen {
    // SatDump-inspired dark palette
    static final int C_BG = 0xFF0C1219, C_HDR = 0xFF101B26, C_SIDE = 0xFF0A1018, C_PANEL = 0xFF121C27,
            C_PANEL2 = 0xFF172531, C_BORDER = 0xFF1F3749, C_ACCENT = 0xFF35C5E8, C_ACCENT2 = 0xFF7FE3C0,
            C_TEXT = 0xFFDCE8F2, C_DIM = 0xFF7E94A6, C_AMBER = 0xFFFFC857, C_RED = 0xFFFF6B6B, C_GREEN = 0xFF5FE08A,
            C_MUTED = 0xFF9FB4C6;
    static final int MAX_CASCADE = 64;
    static final int[] RATES = {48000, 1024000, 2560000, 6000000};
    static final int[] GAINS = {0, 8, 16, 24, 32, 40, 48};

    private JsonObject state;
    private final boolean catalog;
    private final Screen back;
    private JsonArray sats = new JsonArray();
    private long satsUtc;
    private double satsLat, satsLon;
    private boolean satsOnline;
    private String satsSource = "";
    private JsonArray passes = new JsonArray();
    private int passesId = -1;
    private JsonArray gallery = new JsonArray();
    private int galleryPage, galleryPages = 1, galleryTotal, gallerySel;

    private Images.Product image;
    private int[] rgbAdjusted;
    private Images.Product rgbImage;
    private int rgbMode = -1;
    private ViewerMap.Adjust rgbAdj;
    private int[] overlayCache;
    private Images.Product overlayImage;
    private boolean overlayCoastCache, overlayGridCache;
    private int[] projectionRgb;
    private int projCw, projCh;
    private Images.Product projCachedImage;
    private boolean projDirty = true;

    // Dynamic GUI textures: images / projection / thumbnails / waterfall are uploaded once and drawn with a single blit,
    // instead of issuing tens of thousands of fill() calls per frame (which flooded GuiRenderState and stalled the client).
    static final Identifier TEX_VIEW = Identifier.fromNamespaceAndPath("hamradio_wxsat", "ui_view");
    static final Identifier TEX_PROJ = Identifier.fromNamespaceAndPath("hamradio_wxsat", "ui_proj");
    static final Identifier TEX_THUMB = Identifier.fromNamespaceAndPath("hamradio_wxsat", "ui_thumb");
    static final Identifier TEX_WF = Identifier.fromNamespaceAndPath("hamradio_wxsat", "ui_waterfall");
    private DynamicTexture viewTex, projTex, thumbTex, wfTex;
    private Images.Product viewUpImage;
    private int viewUpMode = -1;
    private ViewerMap.Adjust viewUpAdj;
    private boolean viewUpCoast, viewUpGrid;
    private boolean thumbDirty = true, wfDirty = true;

    private byte[] spec = new byte[64];
    private final Deque<byte[]> cascade = new ArrayDeque<>();
    private final double[] corrHist = new double[64], berHist = new double[64];
    private int histHead, histCount;
    private double liveSnr, liveDoppler, liveHz;
    private int liveRows, liveTotal, liveBad;
    private String liveStage = "", livePhase = "";
    private boolean lrptLock;
    private double liveBer, liveCorr;
    private int[] lrptRs = {-1, -1, -1, -1};
    private byte[] lrptConst = new byte[0];
    private int[] thumbRgb;
    private int thumbW, thumbH;

    private int x, y, w, h, mx, my;
    private int page;
    private int satSel, satScroll, satFilter;
    private String satQuery = "";
    private int schedSelId, schedScroll;
    private int chainScroll;
    private EditBox freqBox, searchBox, azBox, elBox;
    private boolean dragging;
    private double dragStartX, dragStartY, panStartX, panStartY;
    private double zoom = 1, panX, panY;
    private int viewerTab, viewerMode = 1;
    private boolean adjEq, adjInv;
    private double adjBright, adjContrast = 1, adjGamma = 1;
    private boolean ovCoast = true, ovGrid = true, ovCities = true;
    private MapProjection.Kind projKind = MapProjection.Kind.EQUIRECT;
    private boolean projBase = true, projImage = true, projGrid = true, projCoast = true;
    private int projBlend = 85;
    private String local = "";
    private long localUntil;
    private int viewX, viewY, viewW, viewH;
    private double viewScale = 1;
    private int lastPassReqId = -1;
    private long lastPassReqAt;

    private record Hot(int x, int y, int w, int h, Runnable action) {}
    private final List<Hot> hots = new ArrayList<>();

    StationScreen(JsonObject data, boolean catalog, Screen back) {
        super(Component.literal(catalog ? "SATDUMP · WXSAT 卫星目录" : "SATDUMP · WXSAT"));
        this.catalog = catalog;
        this.back = back;
        this.state = data;
        this.page = catalog ? 4 : 0;
        if (catalog || data.has("sats")) parseSats(data);
        updateSpectrumFromState();
        applyThumbFromState();
        updateLiveFromState();
        if (pc()) WxClient.send("sats", "");
    }

    /** True when this screen drives the SatDump weather terminal (station_pc), not a passive device block. */
    private boolean pc() { return !catalog && "station_pc".equals(str(state, "id")); }

    // ---------------------------------------------------------------- network/state plumbing

    void accept(String op, JsonObject data) {
        switch (op) {
            case "state" -> {
                this.state = data;
                updateSpectrumFromState();
                applyThumbFromState();
                updateLiveFromState();
            }
            case "catalog", "sats" -> parseSats(data);
            case "gallery" -> {
                this.gallery = arr(data, "images");
                this.galleryPage = num(data, "page");
                this.galleryPages = Math.max(1, num(data, "pages"));
                this.galleryTotal = num(data, "total");
                this.gallerySel = Math.clamp(gallerySel, 0, Math.max(0, gallery.size() - 1));
            }
            case "passes" -> {
                this.passes = arr(data, "passes");
                this.passesId = num(data, "id");
            }
            case "live" -> applyLive(data);
            case "notice" -> {
                local = str(data, "msg");
                localUntil = System.currentTimeMillis() + 3500;
            }
            default -> {}
        }
    }

    private void parseSats(JsonObject data) {
        sats = arr(data, "sats");
        satsUtc = lng(data, "utc");
        satsLat = dbl(data, "lat");
        satsLon = dbl(data, "lon");
        satsOnline = bool(data, "online");
        satsSource = str(data, "source");
        satSel = Math.clamp(satSel, 0, Math.max(0, sats.size() - 1));
    }

    void showImage(Images.Product p) {
        image = p;
        invalidateViewer();
        zoom = 1;
        panX = 0;
        panY = 0;
        if (page == 5 || page == 2) {
            page = 2;
            viewerTab = 0;
            init();
        }
    }

    private void invalidateViewer() {
        rgbAdjusted = null;
        rgbImage = null;
        rgbMode = -1;
        rgbAdj = null;
        overlayCache = null;
        overlayImage = null;
        projectionRgb = null;
        projCachedImage = null;
        projDirty = true;
    }

    private void updateSpectrumFromState() {
        if (state == null) return;
        if (state.has("spectrum")) {
            byte[] d = decode(str(state, "spectrum"));
            if (d.length == 64) {
                spec = d;
                if (cascade.size() >= MAX_CASCADE) cascade.removeLast();
                cascade.addFirst(d);
                wfDirty = true;
            }
        }
    }

    private void applyThumbFromState() {
        if (state == null) return;
        JsonObject th = obj(state, "thumb");
        if (th != null) {
            byte[] rgb = decode(str(th, "rgb"));
            int tw = num(th, "w"), thh = num(th, "h");
            if (tw > 0 && thh > 0 && rgb.length == tw * thh * 3) {
                thumbRgb = new int[tw * thh];
                for (int i = 0; i < tw * thh; i++) thumbRgb[i] = ((rgb[3 * i] & 255) << 16) | ((rgb[3 * i + 1] & 255) << 8) | (rgb[3 * i + 2] & 255);
                thumbW = tw;
                thumbH = thh;
                thumbDirty = true;
            }
        }
    }

    private void updateLiveFromState() {
        if (state == null) return;
        liveSnr = dbl(state, "snr");
        liveDoppler = dbl(state, "doppler");
        liveHz = lng(state, "hz");
        livePhase = str(state, "jobPhase");
        liveRows = num(state, "jobRows");
        liveTotal = num(state, "jobTotal");
        liveBad = num(state, "jobBad");
        liveStage = str(state, "scanStage");
        if (livePhase.isEmpty()) {
            if (thumbRgb != null) thumbDirty = true;
            thumbRgb = null;
            thumbW = thumbH = 0;
            lrptConst = new byte[0];
            lrptRs = new int[]{-1, -1, -1, -1};
            lrptLock = false;
            liveRows = liveTotal = liveBad = 0;
            liveStage = "";
        }
        if (state.has("lrptCorr")) {
            lrptLock = bool(state, "lrptLock");
            liveBer = dbl(state, "lrptBer");
            liveCorr = dbl(state, "lrptCorr");
            parseRs(state);
            if (state.has("lrptConst")) lrptConst = decode(str(state, "lrptConst"));
        }
    }

    private void parseRs(JsonObject data) {
        if (data.has("lrptRs") && data.get("lrptRs").isJsonArray()) {
            JsonArray a = data.getAsJsonArray("lrptRs");
            int[] rs = {-1, -1, -1, -1};
            for (int i = 0; i < 4 && i < a.size(); i++) rs[i] = a.get(i).getAsInt();
            lrptRs = rs;
        }
    }

    private void applyLive(JsonObject d) {
        if (d.has("spec")) {
            byte[] s = decode(str(d, "spec"));
            if (s.length == 64) {
                spec = s;
                if (cascade.size() >= MAX_CASCADE) cascade.removeLast();
                cascade.addFirst(s);
                wfDirty = true;
            }
        }
        if (d.has("snr")) liveSnr = dbl(d, "snr");
        if (d.has("doppler")) liveDoppler = dbl(d, "doppler");
        if (d.has("hz")) liveHz = lng(d, "hz");
        if (d.has("rows")) {
            liveRows = num(d, "rows");
            liveTotal = num(d, "total");
            liveBad = num(d, "bad");
            liveStage = str(d, "stage");
            livePhase = str(d, "phase");
        }
        if (d.has("lrptCorr")) {
            lrptLock = bool(d, "lrptLock");
            liveBer = dbl(d, "lrptBer");
            liveCorr = dbl(d, "lrptCorr");
            parseRs(d);
            if (d.has("lrptConst")) lrptConst = decode(str(d, "lrptConst"));
            corrHist[histHead] = liveCorr;
            berHist[histHead] = liveBer;
            histHead = (histHead + 1) % corrHist.length;
            histCount = Math.min(histCount + 1, corrHist.length);
        }
    }

    private void send(String op, Object value) {
        if (freqBox != null) freqBox.setFocused(false);
        if (searchBox != null) searchBox.setFocused(false);
        if (azBox != null) azBox.setFocused(false);
        if (elBox != null) elBox.setFocused(false);
        WxClient.send(op, String.valueOf(value));
    }

    private void enterPage(int p) {
        page = p;
        if (pc() || catalog) {
            if (p == 5) send("gallery", galleryPage);
            if ((p == 4 || p == 3) && sats.isEmpty()) send("sats", "");
            if (p == 2 && gallery.isEmpty()) send("gallery", galleryPage);
        }
        init();
    }

    // ---------------------------------------------------------------- json helpers

    private static byte[] decode(String x) {
        try {
            return Base64.getDecoder().decode(x);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    private static String str(JsonObject j, String k) {
        JsonElement e = j.get(k);
        return e != null && !e.isJsonNull() ? e.getAsString() : "";
    }

    private static int num(JsonObject j, String k) {
        return (int) lng(j, k);
    }

    private static long lng(JsonObject j, String k) {
        JsonElement e = j.get(k);
        return e != null && !e.isJsonNull() ? e.getAsLong() : 0L;
    }

    private static double dbl(JsonObject j, String k) {
        JsonElement e = j.get(k);
        return e != null && !e.isJsonNull() ? e.getAsDouble() : 0.0;
    }

    private static boolean bool(JsonObject j, String k) {
        JsonElement e = j.get(k);
        return e != null && !e.isJsonNull() && e.getAsBoolean();
    }

    private static JsonArray arr(JsonObject j, String k) {
        return j != null && j.has(k) && j.get(k).isJsonArray() ? j.getAsJsonArray(k) : new JsonArray();
    }

    private static JsonObject obj(JsonObject j, String k) {
        return j != null && j.has(k) && j.get(k).isJsonObject() ? j.getAsJsonObject(k) : null;
    }

    private static String utc(long t) {
        return t == 0 ? "—" : Instant.ofEpochSecond(t).toString().replace('T', ' ').replace("Z", " UTC");
    }

    private static String shortUtc(long t) {
        return t == 0 ? "—" : Instant.ofEpochSecond(t).toString().substring(5, 16).replace('T', ' ');
    }

    private static String fmt(String s, Object... p) {
        return String.format(Locale.ROOT, s, p);
    }

    // ---------------------------------------------------------------- layout helpers

    private int SB() { return w < 720 ? 104 : 124; }
    private boolean compact() { return w < 520 || h < 320; }
    private int MX() { return x + SB() + 6; }
    private int MY() { return y + 26; }
    private int MW() { return w - SB() - 12; }
    private int MH() { return h - 42; }
    private int recLeftW() { return Math.clamp(MW() / 3, 108, 152); }

    @Override
    protected void init() {
        clearWidgets();
        freqBox = null;
        searchBox = null;
        azBox = null;
        elBox = null;
        w = Math.min(900, width - 16);
        h = Math.min(520, height - 16);
        x = (width - w) / 2;
        y = (height - h) / 2;
        if (!catalog && !pc() && !state.has("antenna") && !"rotator".equals(str(state, "id"))) {
            // non-pointing device: no text fields needed
        } else if (!catalog && !pc()) {
            int cw = (MW() - 8) / 3;
            azBox = new EditBox(font, MX() + 2, MY() + 54, cw - 4, 15, Component.literal("方位 0–360"));
            azBox.setMaxLength(8);
            azBox.setValue(Math.round(dbl(state, "az")) + "");
            addRenderableWidget(azBox);
            elBox = new EditBox(font, MX() + 2 + cw, MY() + 54, cw - 4, 15, Component.literal("仰角 0–90"));
            elBox.setMaxLength(8);
            elBox.setValue(Math.round(dbl(state, "el")) + "");
            addRenderableWidget(elBox);
        }
        if (page == 0 && pc()) {
            freqBox = new EditBox(font, MX() + 2, MY() + 42, recLeftW() - 4, 15, Component.literal("频率 Hz"));
            freqBox.setMaxLength(12);
            freqBox.setValue(lng(state, "hz") + "");
            addRenderableWidget(freqBox);
        }
        if (page == 4) {
            searchBox = new EditBox(font, MX() + MW() - 166, MY() + 4, 160, 15, Component.literal("搜索卫星 / 运营方"));
            searchBox.setMaxLength(32);
            searchBox.setValue(satQuery);
            addRenderableWidget(searchBox);
        }
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void onClose() {
        send("close", "");
        releaseTextures();
        if (catalog && back != null) MinecraftAccess.screen(back);
        else super.onClose();
    }

    @Override
    public void removed() {
        releaseTextures();
        super.removed();
    }

    private void releaseTextures() {
        releaseTex(TEX_VIEW); viewTex = null;
        releaseTex(TEX_PROJ); projTex = null;
        releaseTex(TEX_THUMB); thumbTex = null;
        releaseTex(TEX_WF); wfTex = null;
        viewUpImage = null;
        viewUpMode = -1;
        projCachedImage = null;
        projDirty = true;
        thumbDirty = true;
        wfDirty = true;
    }

    private static void releaseTex(Identifier id) {
        try {
            var tm = Minecraft.getInstance().getTextureManager();
            if (tm.getTexture(id) != null) tm.release(id);
        } catch (RuntimeException ignored) {}
    }

    private static DynamicTexture ensureTex(Identifier id, DynamicTexture old, int w, int h) {
        if (old != null && old.getPixels() != null && old.getPixels().getWidth() == w && old.getPixels().getHeight() == h) return old;
        releaseTex(id);
        var tm = Minecraft.getInstance().getTextureManager();
        var t = new DynamicTexture("wxsat_" + id.getPath(), w, h, false);
        tm.register(id, t);
        return t;
    }

    private static void blitTexture(GuiGraphicsExtractor g, Identifier id, int x, int y, int w, int h, int tw, int th) {
        g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0f, 0f, w, h, tw, th, tw, th, -1);
    }

    // ---------------------------------------------------------------- drawing primitives

    private void txt(GuiGraphicsExtractor g, String s, int ax, int ay, int color, int maxW) {
        if (maxW <= 0 || s == null || s.isEmpty()) return;
        g.text(font, font.plainSubstrByWidth(s, maxW), ax, ay, color, false);
    }

    private void border(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah, int color) {
        g.fill(ax, ay, ax + aw, ay + 1, color);
        g.fill(ax, ay + ah - 1, ax + aw, ay + ah, color);
        g.fill(ax, ay, ax + 1, ay + ah, color);
        g.fill(ax + aw - 1, ay, ax + aw, ay + ah, color);
    }

    private void hot(int ax, int ay, int aw, int ah, Runnable r) {
        hots.add(new Hot(ax, ay, aw, ah, r));
    }

    private boolean inside(int ax, int ay, int aw, int ah) {
        return mx >= ax && mx < ax + aw && my >= ay && my < ay + ah;
    }

    private void button(GuiGraphicsExtractor g, String label, int ax, int ay, int aw, int ah, Runnable action) {
        button(g, label, ax, ay, aw, ah, true, action);
    }

    private void button(GuiGraphicsExtractor g, String label, int ax, int ay, int aw, int ah, boolean active, Runnable action) {
        boolean primary = false;
        button(g, label, ax, ay, aw, ah, active, primary, action);
    }

    private void button(GuiGraphicsExtractor g, String label, int ax, int ay, int aw, int ah, boolean active, boolean primary, Runnable action) {
        boolean hover = inside(ax, ay, aw, ah);
        int bg = primary ? (hover ? 0xFF2AA7C4 : 0xFF1C7E97)
                : active ? (hover ? 0xFF25455A : 0xFF1B3244) : (hover ? 0xFF1A2836 : 0xFF121E29);
        int bd = primary ? 0xFF57DDF5 : active ? 0xFF35698A : 0xFF223648;
        int col = active ? 0xFFEAF6FF : 0xFF7E94A6;
        g.fill(ax, ay, ax + aw, ay + ah, bg);
        border(g, ax, ay, aw, ah, bd);
        String clipped = font.plainSubstrByWidth(label, Math.max(4, aw - 4));
        int tw = font.width(clipped);
        g.text(font, clipped, ax + Math.max(2, (aw - tw) / 2), ay + (ah - 8) / 2, col, false);
        hot(ax, ay, aw, ah, action);
    }

    private void chip(GuiGraphicsExtractor g, String label, int ax, int ay, boolean on) {
        int tw = font.width(label) + 10;
        g.fill(ax, ay, ax + tw, ay + 14, on ? 0xFF1D4A5E : 0xFF15222E);
        border(g, ax, ay, tw, 14, on ? 0xFF3FC7E8 : 0xFF243A4C);
        g.text(font, label, ax + 5, ay + 3, on ? 0xFFEAF6FF : 0xFF8CA3B5, false);
    }

    private int chipWidth(String label) { return font.width(label) + 10; }

    private void progress(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah, double frac, int color) {
        g.fill(ax, ay, ax + aw, ay + ah, 0xFF08121B);
        int fillW = (int) Math.round(aw * Math.clamp(frac, 0.0, 1.0));
        if (fillW > 0) g.fill(ax, ay, ax + fillW, ay + ah, color);
        border(g, ax, ay, aw, ah, 0xFF244458);
    }

    private void spark(GuiGraphicsExtractor g, int bx, int by, int bw, int bh, double[] hist, double min, double max, int color) {
        g.fill(bx, by, bx + bw, by + bh, 0xFF07111A);
        border(g, bx, by, bw, bh, 0xFF1B3042);
        int len = hist.length;
        if (histCount <= 0 || bw <= 2) return;
        for (int i = 0; i < bw; i++) {
            int si = (histHead - histCount + (int) ((long) i * histCount / bw) + len * 4) % len;
            double v = Math.clamp(hist[si], min, max);
            int yy = by + bh - 1 - (int) Math.round((v - min) / (max - min) * (bh - 3));
            g.fill(bx + 1 + i, yy, bx + 2 + i, by + bh - 1, color);
        }
    }

    private int wrap(GuiGraphicsExtractor g, int ax, int ay, int maxW, int lineH, int color, String text, int maxLines) {
        if (text == null || text.isEmpty()) return 0;
        String rest = text;
        int lines = 0;
        while (!rest.isEmpty() && lines < maxLines) {
            String cut = font.plainSubstrByWidth(rest, Math.max(8, maxW));
            if (cut.isEmpty()) break;
            g.text(font, cut, ax, ay + lines * lineH, color, false);
            rest = rest.substring(cut.length()).stripLeading();
            lines++;
        }
        return lines;
    }

    private static int heat(int v) {
        double t = Math.clamp(v / 100.0, 0, 1);
        int r, g, b;
        if (t < 0.35) {
            double k = t / 0.35;
            r = 8; g = (int) (28 + 80 * k); b = (int) (58 + 132 * k);
        } else if (t < 0.7) {
            double k = (t - 0.35) / 0.35;
            r = (int) (30 + 190 * k); g = (int) (108 + 102 * k); b = (int) (190 - 118 * k);
        } else {
            double k = (t - 0.7) / 0.3;
            r = 255; g = (int) (210 + 45 * k); b = (int) (72 + 180 * k);
        }
        return (r << 16) | (g << 8) | b;
    }

    private static int clampI(int v, int lo, int hi) { return Math.clamp(v, lo, hi); }

    // ---------------------------------------------------------------- main render entry

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int a, int b, float t) {
        g.fill(0, 0, width, height, 0xC8080C11);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float t) {
        this.mx = mx;
        this.my = my;
        hots.clear();
        if (searchBox != null) satQuery = searchBox.getValue();
        g.fill(x, y, x + w, y + h, C_BG);
        border(g, x, y, w, h, C_BORDER);
        renderHeader(g);
        renderSidebar(g);
        if (!catalog && !pc()) {
            renderDevice(g);
        } else switch (page) {
            case 0 -> renderRecorder(g);
            case 1 -> renderDecoder(g);
            case 2 -> renderViewer(g);
            case 3 -> renderScheduler(g);
            case 4 -> renderSatellites(g);
            case 5 -> renderGallery(g);
            case 6 -> renderSettings(g);
            default -> {}
        }
        renderStatusBar(g);
        super.extractRenderState(g, mx, my, t);
    }

    private void renderHeader(GuiGraphicsExtractor g) {
        g.fill(x, y, x + w, y + 26, C_HDR);
        g.fill(x, y + 25, x + w, y + 26, C_BORDER);
        g.text(font, "SATDUMP", x + 10, y + 8, C_ACCENT, false);
        g.text(font, "/ WXSAT", x + 10 + font.width("SATDUMP") + 4, y + 8, 0xFF6D8BA3, false);
        String title = catalog ? "气象卫星目录 · 公开轨道 · 现役/备用 " + sats.size() + " 颗"
                : pc() ? str(state, "title") + "  ·  " + str(state, "sat") + "  ·  " + str(state, "mode") + "  ·  " + OrbitsLike.band(str(state, "satBand"))
                : str(state, "title") + "  ·  " + str(state, "status");
        txt(g, title, x + 128, y + 8, C_TEXT, w - 170);
        button(g, "×", x + w - 22, y + 4, 18, 17, true, () -> onClose());
    }

    private static final class OrbitsLike {
        static String band(String s) { return s == null || s.isEmpty() ? "" : s; }
    }

    private void renderSidebar(GuiGraphicsExtractor g) {
        int sx = x, sy = y + 26, sw = SB(), sh = h - 26 - 16;
        g.fill(sx, sy, sx + sw, sy + sh, C_SIDE);
        g.fill(sx + sw - 1, sy, sx + sw, sy + sh, C_BORDER);
        boolean terminal = pc() || catalog;
        String[] labels = catalog ? new String[]{"卫星目录", "过境计划"} : terminal ? new String[]{"接收机", "解码器", "图像查看", "过境计划", "卫星目录", "图库", "设置"} : new String[]{"设备控制"};
        String[] subs = catalog ? new String[]{"SATELLITES", "SCHEDULER"} : terminal ? new String[]{"RECORDER", "DECODER", "VIEWER", "SCHEDULER", "SATELLITES", "PRODUCTS", "SETTINGS"} : new String[]{"DEVICE"};
        int[] pages = catalog ? new int[]{4, 3} : terminal ? new int[]{0, 1, 2, 3, 4, 5, 6} : new int[]{0};
        boolean cp = compact();
        int itemH = cp ? 22 : 29;
        int iy = sy + 8;
        for (int i = 0; i < pages.length; i++) {
            int target = pages[i];
            boolean active = page == target;
            boolean hover = inside(sx + 4, iy, sw - 8, itemH);
            if (active) {
                g.fill(sx + 4, iy, sx + sw - 4, iy + itemH, 0xFF15364A);
                g.fill(sx + 4, iy, sx + 7, iy + itemH, C_ACCENT);
            } else if (hover) g.fill(sx + 4, iy, sx + sw - 4, iy + itemH, 0xFF101D29);
            g.text(font, labels[i], sx + 12, iy + (cp ? 5 : 4), active ? 0xFFEAF6FF : C_MUTED, false);
            if (!cp) g.text(font, subs[i], sx + 12, iy + 15, active ? 0xFF4FD8F2 : 0xFF4C6275, false);
            hot(sx + 4, iy, sw - 8, itemH, () -> enterPage(target));
            iy += itemH + (cp ? 2 : 3);
        }
        int fy = sy + sh - 56;
        g.fill(sx + 6, fy - 6, sx + sw - 6, fy - 5, C_BORDER);
        String st = livePhase.isEmpty() ? (catalog ? "目录模式" : "空闲") : "RECORDING".equals(livePhase) ? "录制中" : "已预约";
        int stc = livePhase.isEmpty() ? C_DIM : "RECORDING".equals(livePhase) ? C_RED : C_AMBER;
        g.text(font, st, sx + 10, fy, stc, false);
        g.text(font, fmt("SNR %+.1f dB", liveSnr), sx + 10, fy + 12, 0xFF8FE3F3, false);
        g.text(font, "UTC " + shortUtc(satsUtc != 0 ? satsUtc : lng(state, "utc")), sx + 10, fy + 24, C_DIM, false);
    }

    private void renderStatusBar(GuiGraphicsExtractor g) {
        int sy = y + h - 16;
        g.fill(x, sy, x + w, y + h, C_SIDE);
        g.fill(x, sy, x + w, sy + 1, C_BORDER);
        String msg = System.currentTimeMillis() < localUntil ? local
                : !str(state, "reason").isEmpty() ? str(state, "reason") : str(state, "status");
        txt(g, msg, x + 8, sy + 4, System.currentTimeMillis() < localUntil ? C_ACCENT2 : C_MUTED, w - 220);
        String right = (satsSource.isEmpty() ? "" : satsSource) + (satsOnline ? " · ONLINE" : " · CACHE");
        txt(g, right, x + w - Math.min(210, font.width(right)) - 8, sy + 4, 0xFF587388, 210);
    }

    // ---------------------------------------------------------------- Recorder

    private void renderRecorder(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        int lw = recLeftW(), rx = ax + lw + 8, rw = aw - lw - 8;
        // ---- left controls
        g.fill(ax, ay, ax + lw, ay + ah, C_PANEL);
        border(g, ax, ay, lw, ah, C_BORDER);
        g.text(font, "RECORDER · SDR 接收", ax + 5, ay + 5, C_ACCENT, false);
        txt(g, str(state, "sat"), ax + 5, ay + 17, C_TEXT, lw - 10);
        txt(g, str(state, "mode") + " · " + str(state, "satBand"), ax + 5, ay + 29, C_DIM, lw - 10);
        if (freqBox != null && !freqBox.isFocused()) {
            String want = lng(state, "hz") + "";
            if (!freqBox.getValue().equals(want)) freqBox.setValue(want);
        }
        // Compact layout: the old compact row pitch (15) was smaller than the button height (16) and the
        // first right-column button used a fixed -18 offset, so rows overlapped and misaligned at 4x GUI
        // scale. Bias/Doppler now share a row in both modes (the right half was empty before).
        boolean cp = compact();
        int btnH = cp ? 13 : 16;
        button(g, "调谐", ax + 2, ay + (cp ? 37 : 60), lw - 4, cp ? 14 : 16, true, this::applyFrequency);
        int bw = (lw - 6) / 2;
        int bs = cp ? 15 : 18;
        int by = ay + (cp ? 53 : 80);
        int sdr = num(state, "sdr"), rate = num(state, "rate"), gain = num(state, "gain");
        String pol = str(state, "polar");
        boolean bias = (num(state, "setting") & 1) != 0, dop = (num(state, "setting") & 2) != 0;
        JsonObject listen = obj(state, "listen");
        boolean lOn = listen != null && bool(listen, "enabled"), spOn = listen != null && bool(listen, "speaker");
        button(g, "SDR " + (sdr + 1) + "/4", ax + 2, by, bw, btnH, () -> send("receiver", (sdr + 1) % 4));
        button(g, fmt("%d kS/s", rate / 1000), ax + 2 + bw + 2, by, bw, btnH, () -> cycleRate(rate)); by += bs;
        button(g, "增益 " + gain + " dB", ax + 2, by, bw, btnH, () -> cycleGain(gain));
        button(g, "极化 " + pol, ax + 2 + bw + 2, by, bw, btnH, () -> send("polar", switch (pol) { case "RHCP" -> "LHCP"; case "LHCP" -> "LINEAR"; default -> "RHCP"; })); by += bs;
        button(g, "偏置 " + (bias ? "开" : "关"), ax + 2, by, bw, btnH, !bias, () -> send("bias", ""));
        button(g, "多普勒 " + (dop ? "开" : "关"), ax + 2 + bw + 2, by, bw, btnH, dop, () -> send("doppler", "")); by += bs;
        button(g, "静噪 −", ax + 2, by, bw, btnH, () -> send("squelch", num(state, "squelch") - 2));
        button(g, "静噪 +", ax + 2 + bw + 2, by, bw, btnH, () -> send("squelch", num(state, "squelch") + 2)); by += bs;
        button(g, "监听 " + (lOn ? "开" : "关"), ax + 2, by, bw, btnH, lOn, () -> send("listen", ""));
        button(g, "扬声器 " + (spOn ? "开" : "关"), ax + 2 + bw + 2, by, bw, btnH, spOn, () -> send("speaker", "")); by += bs;
        button(g, "◀ 上一颗", ax + 2, by, bw, btnH, () -> stepSatellite(-1));
        button(g, "下一颗 ▶", ax + 2 + bw + 2, by, bw, btnH, () -> stepSatellite(1)); by += cp ? 17 : 22;
        boolean rec = "RECORDING".equals(livePhase), sched = "SCHEDULED".equals(livePhase);
        button(g, rec ? "■ 停止录制" : sched ? "✕ 取消预约" : "● 开始录制", ax + 2, by, lw - 4, cp ? 16 : 22, true, true,
                () -> send(rec || sched ? "cancel" : "record", ""));
        by += cp ? 18 : 26;
        button(g, "预约下次过境", ax + 2, by, lw - 4, cp ? 13 : 16, () -> send("reserve", ""));
        by += cp ? 15 : 20;
        int ly = by;
        txt(g, str(state, "job").isEmpty() ? str(state, "status") : str(state, "job"), ax + 5, ly, C_TEXT, lw - 10); ly += 10;
        txt(g, str(state, "reason"), ax + 5, ly, C_RED, lw - 10); ly += 10;
        if (!cp && !liveStage.isEmpty()) txt(g, "阶段：" + liveStage, ax + 5, ly, C_DIM, lw - 10);

        // ---- right: spectrum + waterfall
        int specH = Math.max(70, (int) (ah * 0.42));
        int wfY = ay + specH + 6, wfH = Math.max(40, ah - specH - 6 - 46);
        g.fill(rx, ay, rx + rw, ay + specH, 0xFF07111A);
        border(g, rx, ay, rw, specH, C_BORDER);
        txt(g, fmt("FFT 频谱 · %.6f MHz · SNR %+.1f dB", liveHz / 1e6, liveSnr), rx + 6, ay + 4, C_MUTED, rw - 12);
        int gx = rx + 6, gy = ay + 16, gw = rw - 12, gh = specH - 22;
        for (int i = 1; i < 8; i++) g.fill(gx + i * gw / 8, gy, gx + i * gw / 8 + 1, gy + gh, 0xFF122232);
        for (int i = 0; i < 64; i++) {
            int v = Byte.toUnsignedInt(spec[i]);
            int bh = Math.min(gh, v * gh / 100);
            int bx0 = gx + i * gw / 64, bx1 = Math.max(bx0 + 1, gx + (i + 1) * gw / 64);
            g.fill(bx0, gy + gh - bh, bx1, gy + gh, 0xFF000000 | heat(v));
        }
        int cx = gx + gw / 2;
        g.fill(cx, gy, cx + 1, gy + gh, 0xC0FFC857);
        g.text(font, "0", gx, gy + gh - 8, 0xFF4C6275, false);
        g.text(font, "12 kHz", gx + gw - font.width("12 kHz"), gy + gh - 8, 0xFF4C6275, false);

        g.fill(rx, wfY, rx + rw, wfY + wfH, 0xFF050B11);
        border(g, rx, wfY, rw, wfH, C_BORDER);
        g.text(font, "WATERFALL", rx + 6, wfY + 3, 0xFF4C6275, false);
        int wh = wfH - 14;
        uploadWaterfallIfDirty();
        if (wfTex != null) {
            int n = Math.min(cascade.size(), 48);
            int rowH = Math.max(1, wh / 48);
            if (n > 0) g.blit(RenderPipelines.GUI_TEXTURED, TEX_WF, rx + 4, wfY + 12, 0f, 0f, Math.max(1, rw - 8), n * rowH, 64, n, 64, 48, -1);
        }
        // job progress + status under waterfall
        int py = wfY + wfH + 6;
        int total = Math.max(1, liveTotal > 0 ? liveTotal : Math.max(1, num(state, "passLines")));
        double frac = livePhase.isEmpty() ? 0 : (double) liveRows / total;
        progress(g, rx, py, rw, 10, frac, "RECORDING".equals(livePhase) ? 0xFF35C5E8 : C_AMBER);
        txt(g, String.format(Locale.ROOT, "%-14s %3d/%-3d 行 · 丢行 %d · %s", livePhase.isEmpty() ? "IDLE" : livePhase, liveRows, liveTotal, liveBad, liveStage),
                rx + 4, py + 14, C_MUTED, rw - 8);
        txt(g, "链路：" + str(state, "reason"), rx + 4, py + 26, C_DIM, rw - 8);
    }

    private void uploadWaterfallIfDirty() {
        if (!wfDirty && wfTex != null) return;
        wfTex = ensureTex(TEX_WF, wfTex, 64, 48);
        var px = wfTex.getPixels();
        int row = 0;
        for (byte[] r : cascade) {
            if (row >= 48) break;
            for (int i = 0; i < 64; i++) px.setPixel(i, row, 0xFF000000 | heat(Byte.toUnsignedInt(r[i])));
            row++;
        }
        for (; row < 48; row++)
            for (int i = 0; i < 64; i++) px.setPixel(i, row, 0xFF050B11);
        wfTex.upload();
        wfDirty = false;
    }

    private void applyFrequency() {
        if (freqBox == null) return;
        try {
            long hz = Long.parseLong(freqBox.getValue().trim());
            send("frequency", hz);
        } catch (NumberFormatException ignored) {
            local = "频率格式无效（请输入 Hz 整数）";
            localUntil = System.currentTimeMillis() + 2500;
        }
    }

    private void cycleRate(int cur) {
        for (int i = 0; i < RATES.length; i++) if (RATES[i] == cur) { send("rate", RATES[(i + 1) % RATES.length]); return; }
        send("rate", RATES[0]);
    }

    private void cycleGain(int cur) {
        for (int i = 0; i < GAINS.length; i++) if (GAINS[i] == cur) { send("gain", GAINS[(i + 1) % GAINS.length]); return; }
        send("gain", GAINS[0]);
    }

    private void stepSatellite(int dir) {
        if (sats.isEmpty()) { send("sats", ""); return; }
        int cur = num(state, "satId");
        int idx = 0;
        for (int i = 0; i < sats.size(); i++) if (num(sats.get(i).getAsJsonObject(), "id") == cur) { idx = i; break; }
        idx = Math.floorMod(idx + dir, sats.size());
        send("sat", num(sats.get(idx).getAsJsonObject(), "id"));
    }

    // ---------------------------------------------------------------- Decoder

    private void renderDecoder(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        String mode = str(state, "mode");
        g.fill(ax, ay, ax + aw, ay + 34, C_PANEL);
        border(g, ax, ay, aw, 34, C_BORDER);
        g.text(font, "DECODER · " + str(state, "sat") + " · " + mode, ax + 6, ay + 5, C_ACCENT, false);
        txt(g, str(state, "satNote"), ax + 6, ay + 18, C_MUTED, aw - 12);
        boolean lrpt = "LRPT".equals(mode);
        if (lrpt) renderLrptDecoder(g, ax, ay + 40, aw, ah - 40);
        else renderSimpleDecoder(g, ax, ay + 40, aw, ah - 40, mode);
        // shared bottom controls
        int by = ay + ah - 22;
        boolean rec = "RECORDING".equals(livePhase), sched = "SCHEDULED".equals(livePhase);
        button(g, rec ? "■ 停止录制" : sched ? "✕ 取消预约" : "● 开始录制", ax + 4, by, 92, 18, true, true, () -> send(rec || sched ? "cancel" : "record", ""));
        button(g, "预约下次过境", ax + 100, by, 96, 18, () -> send("reserve", ""));
        button(g, "刷新状态", ax + 200, by, 62, 18, () -> send("poll", ""));
        button(g, "解码重试", ax + 266, by, 62, 18, () -> send("decode", ""));
        txt(g, str(state, "reason"), ax + 334, by + 5, C_DIM, aw - 340);
    }

    private void renderLrptDecoder(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah) {
        int cs = Math.min(126, Math.max(92, ah - 92));
        // constellation
        g.fill(ax, ay, ax + cs, ay + cs, 0xFF07111A);
        border(g, ax, ay, cs, cs, C_BORDER);
        g.text(font, "CONSTELLATION", ax + 4, ay + 4, 0xFF4C6275, false);
        int ccx = ax + cs / 2, ccy = ay + cs / 2 + 4, rad = cs / 2 - 12;
        g.fill(ax + 8, ccy, ax + cs - 8, ccy + 1, 0xFF1B3042);
        g.fill(ccx, ay + 16, ccx + 1, ay + cs - 8, 0xFF1B3042);
        int pts = Math.min(64, lrptConst.length / 2);
        for (int i = 0; i < pts; i++) {
            double vi = lrptConst[2 * i] / 127.0, vq = lrptConst[2 * i + 1] / 127.0;
            int px = ccx + (int) Math.round(vi * rad), py = ccy - (int) Math.round(vq * rad);
            if (px < ax + 2 || px > ax + cs - 4 || py < ay + 14 || py > ay + cs - 4) continue;
            g.fill(px, py, px + 2, py + 2, lrptLock ? 0xFF62E3FF : C_RED);
        }
        g.text(font, "OQPSK 72 ksym/s", ax + 4, ay + cs - 12, 0xFF4C6275, false);

        int cx = ax + cs + 10, cw = aw - cs - 10;
        int cardH = Math.max(38, Math.min(48, (ah - 96) / 3));
        int cy = ay;
        // Correlator card
        g.fill(cx, cy, cx + cw, cy + cardH, C_PANEL);
        border(g, cx, cy, cw, cardH, C_BORDER);
        g.text(font, "CORRELATOR · ASM", cx + 5, cy + 4, C_ACCENT, false);
        g.text(font, (lrptLock ? "SYNCED" : "NOSYNC") + fmt("  corr %.1f/64", liveCorr), cx + 5, cy + 16, lrptLock ? C_GREEN : C_AMBER, false);
        spark(g, cx + cw - 150, cy + 3, 146, cardH - 6, corrHist, 40, 64, 0xFF35C5E8);
        cy += cardH + 4;
        // Viterbi card
        g.fill(cx, cy, cx + cw, cy + cardH, C_PANEL);
        border(g, cx, cy, cw, cardH, C_BORDER);
        g.text(font, "VITERBI · K=7 R=1/2", cx + 5, cy + 4, C_ACCENT, false);
        g.text(font, fmt("BER %.4f · corr %.1f/64", liveBer, liveCorr), cx + 5, cy + 16, liveBer < 0.06 ? C_GREEN : liveBer < 0.09 ? C_AMBER : C_RED, false);
        spark(g, cx + cw - 150, cy + 3, 146, cardH - 6, berHist, 0, 0.15, liveBer < 0.06 ? C_GREEN : C_AMBER);
        cy += cardH + 4;
        // Reed-Solomon card
        g.fill(cx, cy, cx + cw, cy + cardH, C_PANEL);
        border(g, cx, cy, cw, cardH, C_BORDER);
        g.text(font, "REED-SOLOMON · RS(255,223)", cx + 5, cy + 4, C_ACCENT, false);
        int box = Math.min(28, (cardH - 20) / 1);
        for (int i = 0; i < 4; i++) {
            int e = i < lrptRs.length ? lrptRs[i] : -1;
            int bx = cx + 5 + i * (box + 4);
            int col = e < 0 ? C_RED : e == 0 ? C_GREEN : C_AMBER;
            g.fill(bx, cy + 15, bx + box, cy + cardH - 4, 0xFF0A141E);
            border(g, bx, cy + 15, box, cardH - 19, col);
            String v = e < 0 ? "×" : e == 0 ? "0" : String.valueOf(e);
            g.text(font, v, bx + (box - font.width(v)) / 2, cy + 15 + Math.max(1, (cardH - 19 - 8) / 2), col, false);
        }
        g.text(font, "RS0..RS3 纠错符号数（× 不可纠）", cx + 5 + 4 * (box + 4) + 2, cy + cardH - 12, 0xFF4C6275, false);

        // bottom: progress + live thumb
        int by = ay + ah - 78;
        int total = Math.max(1, liveTotal > 0 ? liveTotal : 360);
        double frac = livePhase.isEmpty() ? 0 : (double) liveRows / total;
        progress(g, ax, by, aw - 110, 10, frac, "RECORDING".equals(livePhase) ? 0xFF35C5E8 : C_AMBER);
        g.text(font, fmt("%s  %d/%d 行 · 丢行 %d", livePhase.isEmpty() ? "IDLE" : livePhase, liveRows, liveTotal, liveBad), ax, by + 13, C_TEXT, false);
        txt(g, "阶段：" + (liveStage.isEmpty() ? "待机" : liveStage), ax, by + 25, C_MUTED, aw - 110);
        txt(g, str(state, "job"), ax, by + 37, C_DIM, aw - 110);
        drawThumb(g, ax + aw - 104, by - 12, 102, 68);
    }

    private void renderSimpleDecoder(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah, String mode) {
        String tech = switch (mode) {
            case "APT" -> "2400 Hz AM 副载波 · 12.48 kHz / 3 采样每像素 · 39 位同步码（A 1040 Hz / B 832 Hz）· AVHRR 遥测楔";
            case "HRIT" -> "BPSK · CCSDS ASM 0x1ACFFC1D · K=7 卷积/Viterbi · RS(255,223) 交织深度 4";
            case "AHRPT" -> "QPSK · CCSDS AOS · K=7 卷积/Viterbi · RS(255,223) 交织深度 4";
            default -> "";
        };
        g.fill(ax, ay, ax + aw, ay + 34, C_PANEL);
        border(g, ax, ay, aw, 34, C_BORDER);
        txt(g, tech, ax + 6, ay + 6, C_MUTED, aw - 12);
        txt(g, fmt("链路 SNR %+.1f dB · 多普勒 %+.0f Hz · 门限 %.1f dB", liveSnr, liveDoppler, dbl(state, "satThreshold")), ax + 6, ay + 19, 0xFF8FE3F3, aw - 12);
        String[] stages = switch (mode) {
            case "APT" -> new String[]{"射频 / AGC", "2400 Hz 副载波", "39 位同步", "A / B 通道", "遥测 / 帧"};
            default -> new String[]{"射频 / AGC", "ASM 帧同步", "Viterbi", "RS(255,223)", "扫描成像"};
        };
        boolean rfOk = str(state, "reason").startsWith("可接收");
        boolean syncBad = liveStage.contains("未锁定") || liveStage.contains("丢失");
        boolean fecBad = liveStage.contains("不可纠") || liveStage.contains("失败") || liveStage.contains("丢弃");
        boolean active = !livePhase.isEmpty();
        int sw = (aw - 8) / stages.length;
        for (int i = 0; i < stages.length; i++) {
            int bx = ax + i * (sw + 2);
            int col = switch (i) {
                case 0 -> rfOk ? C_GREEN : C_RED;
                case 1 -> syncBad ? C_RED : rfOk ? C_GREEN : C_DIM;
                case 2 -> fecBad ? C_AMBER : active && !syncBad ? C_GREEN : C_DIM;
                case 3 -> active && !syncBad ? C_AMBER : C_DIM;
                default -> active && !syncBad ? C_GREEN : C_DIM;
            };
            g.fill(bx, ay + 42, bx + sw, ay + 70, C_PANEL);
            border(g, bx, ay + 42, sw, 28, col);
            g.text(font, stages[i], bx + 4, ay + 47, C_TEXT, false);
            String sub = i == 0 ? (rfOk ? "LOCK" : "NO SIGNAL") : active ? (syncBad && i == 1 ? "LOSING" : "RUN") : "IDLE";
            g.text(font, sub, bx + 4, ay + 58, col, false);
        }
        int sy = ay + 82;
        int total = Math.max(1, liveTotal > 0 ? liveTotal : Math.max(1, num(state, "passLines")));
        progress(g, ax, sy, aw - 110, 10, livePhase.isEmpty() ? 0 : (double) liveRows / total, "RECORDING".equals(livePhase) ? 0xFF35C5E8 : C_AMBER);
        g.text(font, fmt("%s  %d/%d 行 · 丢行 %d", livePhase.isEmpty() ? "IDLE" : livePhase, liveRows, liveTotal, liveBad), ax, sy + 14, C_TEXT, false);
        int ly = sy + 30;
        txt(g, "阶段：" + (liveStage.isEmpty() ? "待机" : liveStage), ax, ly, C_MUTED, aw - 112);
        ly += 12;
        txt(g, str(state, "job"), ax, ly, C_TEXT, aw - 112);
        ly += 12;
        txt(g, "FEC：RS 已纠 " + num(state, "scRsCorrected") + " 符号 · 不可纠 " + num(state, "scRsUncorrected")
                + " · 段通过 " + num(state, "scSegOk") + " / 丢弃 " + num(state, "scSegLost"), ax, ly, C_DIM, aw - 112);
        ly += 12;
        if (!"APT".equals(mode)) {
            txt(g, fmt("Viterbi BER %.4f · ASM 相关 %.1f/64 · RS 码字 %s", liveBer, liveCorr, java.util.Arrays.toString(lrptRs)), ax, ly, liveBer < 0.06 ? C_GREEN : C_AMBER, aw - 112);
            ly += 12;
        }
        txt(g, "自检：" + str(state, "reason"), ax, ly, rfOk ? C_GREEN : C_RED, aw - 112);
        ly += 14;
        // chain log tail
        JsonArray chain = arr(state, "chain");
        int lines = Math.max(0, Math.min(5, (ah - 170) / 11));
        for (int i = 0; i < lines && i < chain.size(); i++) {
            txt(g, chain.get(i).getAsString(), ax, ly + i * 11, 0xFF6E879A, aw - 112);
        }
        drawThumb(g, ax + aw - 104, sy + 2, 102, 68);
    }

    private void uploadThumbIfDirty() {
        if (!thumbDirty && thumbTex != null) return;
        thumbDirty = false;
        if (thumbRgb == null || thumbW <= 0 || thumbH <= 0) return;
        thumbTex = ensureTex(TEX_THUMB, thumbTex, thumbW, thumbH);
        var px = thumbTex.getPixels();
        for (int y = 0; y < thumbH; y++)
            for (int x = 0; x < thumbW; x++)
                px.setPixel(x, y, 0xFF000000 | thumbRgb[y * thumbW + x]);
        thumbTex.upload();
    }

    private void drawThumb(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah) {
        g.fill(ax, ay, ax + aw, ay + ah, 0xFF07111A);
        border(g, ax, ay, aw, ah, C_BORDER);
        g.text(font, "LIVE", ax + 3, ay + 2, 0xFF4C6275, false);
        if (thumbRgb == null || thumbW <= 0 || thumbH <= 0) {
            g.text(font, "等待扫描", ax + 8, ay + ah / 2 - 4, 0xFF3C5265, false);
            return;
        }
        uploadThumbIfDirty();
        if (thumbTex != null) blitTexture(g, TEX_THUMB, ax + 3, ay + 11, aw - 6, ah - 14, thumbW, thumbH);
    }

    // ---------------------------------------------------------------- Viewer

    private void ensureRgb() {
        if (image == null) return;
        ViewerMap.Adjust adj = new ViewerMap.Adjust(adjEq, adjInv, adjBright, adjContrast, adjGamma);
        if (rgbAdjusted != null && rgbImage == image && rgbMode == viewerMode && adj.equals(rgbAdj)) return;
        rgbAdjusted = ViewerMap.render(image, viewerMode, adj);
        rgbImage = image;
        rgbMode = viewerMode;
        rgbAdj = adj;
        overlayCache = null;
    }

    private void ensureViewerTexture() {
        if (image == null) return;
        ViewerMap.Adjust adj = new ViewerMap.Adjust(adjEq, adjInv, adjBright, adjContrast, adjGamma);
        if (viewTex != null && viewUpImage == image && viewUpMode == viewerMode && adj.equals(viewUpAdj)
                && viewUpCoast == ovCoast && viewUpGrid == ovGrid) return;
        ensureRgb();
        if (rgbAdjusted == null) return;
        int iw = image.width(), ih = image.height();
        boolean overlay = image.georef() != null && (ovCoast || ovGrid);
        if (overlay) ensureOverlay();
        viewTex = ensureTex(TEX_VIEW, viewTex, iw, ih);
        var px = viewTex.getPixels();
        int[] ov = overlay ? overlayCache : null;
        for (int y = 0; y < ih; y++) {
            int row = y * iw;
            for (int x = 0; x < iw; x++) {
                int c = rgbAdjusted[row + x];
                if (ov != null && ov[row + x] != 0) c = ov[row + x] & 0xFFFFFF;
                px.setPixel(x, y, 0xFF000000 | c);
            }
        }
        viewTex.upload();
        viewUpImage = image;
        viewUpMode = viewerMode;
        viewUpAdj = adj;
        viewUpCoast = ovCoast;
        viewUpGrid = ovGrid;
    }

    private void ensureOverlay() {
        if (image == null || image.georef() == null) return;
        if (overlayCache != null && overlayImage == image && overlayCoastCache == ovCoast && overlayGridCache == ovGrid) return;
        overlayCache = ViewerMap.overlay(image.width(), image.height(), image.georef(), ovCoast, ovGrid);
        overlayImage = image;
        overlayCoastCache = ovCoast;
        overlayGridCache = ovGrid;
    }

    private void ensureProjection(int cw, int ch) {
        if (image == null) return;
        if (projectionRgb == null || projCachedImage != image || projCw != cw || projCh != ch) {
            ensureRgb();
            projectionRgb = ViewerMap.project(image, rgbAdjusted, image.georef(), projKind, cw, ch, projBase, projImage, projBlend, projGrid, projCoast);
            projCw = cw;
            projCh = ch;
            projCachedImage = image;
            projDirty = true;
        }
        if (projDirty && projectionRgb != null) {
            projTex = ensureTex(TEX_PROJ, projTex, cw, ch);
            var px = projTex.getPixels();
            for (int y = 0; y < ch; y++) {
                int row = y * cw;
                for (int x = 0; x < cw; x++) px.setPixel(x, y, 0xFF000000 | projectionRgb[row + x]);
            }
            projTex.upload();
            projDirty = false;
        }
    }

    private void renderViewer(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        g.fill(ax, ay, ax + aw, ay + 24, C_PANEL);
        border(g, ax, ay, aw, 24, C_BORDER);
        chip(g, "图像产品", ax + 4, ay + 5, viewerTab == 0);
        hot(ax + 4, ay + 5, chipWidth("图像产品"), 14, () -> { viewerTab = 0; });
        chip(g, "地图投影", ax + 8 + chipWidth("图像产品"), ay + 5, viewerTab == 1);
        hot(ax + 8 + chipWidth("图像产品"), ay + 5, chipWidth("地图投影"), 14, () -> {
            viewerTab = 1;
            projectionRgb = null;
        });
        String title = image == null ? "VIEWER · 未打开图像" : "VIEWER · " + image.sat() + " · " + utc(image.utc()) + " · " + image.downlink();
        txt(g, title, ax + 16 + chipWidth("图像产品") + chipWidth("地图投影"), ay + 8, C_TEXT, aw - 190);
        button(g, viewerTab == 0 ? "保存 PNG" : "保存投影", ax + aw - 86, ay + 4, 82, 16, () -> exportViewer(viewerTab == 1));
        int top = ay + 28, mh = ah - 28;
        if (image == null) {
            g.fill(ax, top, ax + aw, top + mh, C_PANEL);
            border(g, ax, top, aw, mh, C_BORDER);
            g.text(font, "在「图库 PRODUCTS」选择一张图像打开", ax + 16, top + 28, C_MUTED, false);
            button(g, "打开图库", ax + 16, top + 46, 90, 18, () -> enterPage(5));
            return;
        }
        if (viewerTab == 0) renderViewerImage(g, ax, top, aw, mh);
        else renderViewerProjection(g, ax, top, aw, mh);
    }

    private void renderViewerImage(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah) {
        int sw = Math.min(122, Math.max(100, aw / 4));
        boolean compact = ah < 360;
        int rh = compact ? 13 : 17, bh = compact ? 11 : 15, hd = compact ? 10 : 12, gap = compact ? 2 : 4;
        int fh = compact ? 8 : 8;
        g.fill(ax, ay, ax + sw, ay + ah, C_PANEL);
        border(g, ax, ay, sw, ah, C_BORDER);
        int ly = ay + 3;
        g.text(font, "PRODUCT", ax + 5, ly, C_ACCENT, false);
        ly += hd;
        for (int i = 0; i < ViewerMap.MODES.length; i++) {
            int mi = i;
            button(g, ViewerMap.MODES[mi], ax + 3, ly, sw - 6, bh, viewerMode == i, () -> {
                viewerMode = mi;
                invalidateViewer();
            });
            ly += rh;
        }
        ly += gap;
        g.text(font, "IMAGE", ax + 5, ly, C_ACCENT, false);
        ly += hd;
        int half = (sw - 9) / 2;
        button(g, "均衡 " + (adjEq ? "开" : "关"), ax + 3, ly, half, bh, adjEq, () -> { adjEq = !adjEq; invalidateViewer(); });
        button(g, "反相 " + (adjInv ? "开" : "关"), ax + 6 + half, ly, half, bh, adjInv, () -> { adjInv = !adjInv; invalidateViewer(); });
        ly += rh;
        button(g, "亮度 −", ax + 3, ly, half, bh, () -> { adjBright = Math.clamp(adjBright - 0.08, -0.6, 0.6); invalidateViewer(); });
        button(g, "亮度 +", ax + 6 + half, ly, half, bh, () -> { adjBright = Math.clamp(adjBright + 0.08, -0.6, 0.6); invalidateViewer(); });
        ly += rh;
        button(g, "对比 −", ax + 3, ly, half, bh, () -> { adjContrast = Math.clamp(adjContrast - 0.1, 0.5, 2.2); invalidateViewer(); });
        button(g, "对比 +", ax + 6 + half, ly, half, bh, () -> { adjContrast = Math.clamp(adjContrast + 0.1, 0.5, 2.2); invalidateViewer(); });
        ly += rh;
        button(g, "伽马 −", ax + 3, ly, half, bh, () -> { adjGamma = Math.clamp(adjGamma - 0.1, 0.4, 2.4); invalidateViewer(); });
        button(g, "伽马 +", ax + 6 + half, ly, half, bh, () -> { adjGamma = Math.clamp(adjGamma + 0.1, 0.4, 2.4); invalidateViewer(); });
        ly += rh;
        button(g, "重置调整", ax + 3, ly, sw - 6, bh, () -> { adjEq = adjInv = false; adjBright = 0; adjContrast = 1; adjGamma = 1; invalidateViewer(); });
        ly += rh + gap;
        g.text(font, "OVERLAYS", ax + 5, ly, C_ACCENT, false);
        ly += hd;
        boolean georef = image.georef() != null;
        button(g, "海岸线 " + (ovCoast ? "开" : "关"), ax + 3, ly, sw - 6, bh, ovCoast, () -> { ovCoast = !ovCoast; overlayCache = null; });
        ly += rh;
        button(g, "经纬网 " + (ovGrid ? "开" : "关"), ax + 3, ly, sw - 6, bh, ovGrid, () -> { ovGrid = !ovGrid; overlayCache = null; });
        ly += rh;
        button(g, "城市 " + (ovCities ? "开" : "关"), ax + 3, ly, sw - 6, bh, ovCities, () -> { ovCities = !ovCities; });
        ly += rh;
        textNoWrap(g, georef ? "地理参考：有效" : "地理参考：无", ax + 5, ly, georef ? C_GREEN : C_AMBER, sw - 10);
        ly += hd + gap;
        g.text(font, "ZOOM", ax + 5, ly, C_ACCENT, false);
        ly += hd;
        button(g, "放大 +", ax + 3, ly, half, bh, () -> { zoom = Math.clamp(zoom * 1.25, 1, 12); });
        button(g, "缩小 −", ax + 6 + half, ly, half, bh, () -> { zoom = Math.clamp(zoom / 1.25, 1, 12); });
        ly += rh;
        button(g, "适应窗口", ax + 3, ly, sw - 6, bh, () -> { zoom = 1; panX = 0; panY = 0; });

        // viewport
        int vx = ax + sw + 6, vy = ay + 2, vw = aw - sw - 8, vh = ah - 4;
        viewX = vx; viewY = vy; viewW = vw; viewH = vh;
        g.fill(vx, vy, vx + vw, vy + vh, 0xFF04080D);
        border(g, vx, vy, vw, vh, C_BORDER);
        ensureViewerTexture();
        int iw = image.width(), ih = image.height();
        double fit = Math.min((vw - 8) / (double) iw, (vh - 8) / (double) ih);
        double scale = Math.max(1.0, fit) * zoom;
        viewScale = scale;
        double ox = vx + (vw - iw * scale) / 2.0 - panX * scale;
        double oy = vy + (vh - ih * scale) / 2.0 - panY * scale;
        if (viewTex != null && viewUpImage == image) {
            int dx = (int) Math.floor(ox), dy = (int) Math.floor(oy);
            int dw = Math.max(1, (int) Math.ceil(iw * scale)), dh = Math.max(1, (int) Math.ceil(ih * scale));
            int cx0 = vx + 1, cy0 = vy + 1, cx1 = Math.max(cx0 + 1, vx + vw - 1), cy1 = Math.max(cy0 + 1, vy + vh - 1);
            g.enableScissor(cx0, cy0, cx1, cy1);
            blitTexture(g, TEX_VIEW, dx, dy, dw, dh, iw, ih);
            g.disableScissor();
        }
        if (ovCities && image.georef() != null) {
            for (int i = 0; i < ViewerMap.CITY_NAMES.length; i++) {
                double[] uv = ViewerMap.cityUv(image.georef(), i);
                if (uv == null) continue;
                double px = ox + uv[0] * (iw - 1) * scale, py = oy + uv[1] * (ih - 1) * scale;
                if (px < vx + 2 || px > vx + vw - 3 || py < vy + 2 || py > vy + vh - 3) continue;
                g.fill((int) px, (int) py, (int) px + 2, (int) py + 2, 0xFFF2F7FF);
                g.text(font, ViewerMap.CITY_NAMES[i], (int) px + 4, (int) py - 4, 0xFFF2F7FF, true);
            }
        }
        String info = fmt("%d×%d · 缺行 %d · 缺块 %d · %.1f km/px · 缩放 %.2fx · %s",
                iw, ih, image.missingRows(), image.missingPixels(), image.metresPerPixelX() / 1000.0, zoom, ViewerMap.MODES[viewerMode]);
        txt(g, info, vx + 4, vy + vh - 11, C_MUTED, vw - 8);
        // GEO frame prev/next buttons
        if (!gallery.isEmpty()) {
            int cur = -1; List<JsonObject> frames = new ArrayList<>();
            for (int gi = 0; gi < gallery.size(); gi++) {
                JsonObject gp = gallery.get(gi).getAsJsonObject();
                if (str(gp, "sat").equals(image.sat())) { frames.add(gp); if (str(gp, "id").equals(image.id())) cur = frames.size() - 1; }
            }
            if (frames.size() > 1 && cur >= 0) {
                int fw = 26, fy2 = vy + 4;
                final int cf = cur;
                final JsonObject pf = cf > 0 ? frames.get(cf - 1) : null;
                final JsonObject nf = cf < frames.size() - 1 ? frames.get(cf + 1) : null;
                if (pf != null) button(g, "◀", vx + vw - fw * 2 - 12, fy2, fw, 14, () -> send("view", str(pf, "id")));
                if (nf != null) button(g, "▶", vx + vw - fw - 6, fy2, fw, 14, () -> send("view", str(nf, "id")));
                g.text(font, (cf + 1) + "/" + frames.size(), vx + vw - fw * 2 - 14, fy2 + 4, C_ACCENT, false);
            }
        }
        if (!image.fecInfo().isEmpty()) txt(g, "解码：" + image.fecInfo(), vx + 4, vy + 4, 0xFF8FA7B9, vw - 120);
    }

    private void textNoWrap(GuiGraphicsExtractor g, String s, int ax, int ay, int color, int maxW) {
        g.text(font, font.plainSubstrByWidth(s, Math.max(4, maxW)), ax, ay, color, false);
    }

    private void renderViewerProjection(GuiGraphicsExtractor g, int ax, int ay, int aw, int ah) {
        int sw = Math.min(138, Math.max(112, aw / 4));
        g.fill(ax, ay, ax + sw, ay + ah, C_PANEL);
        border(g, ax, ay, sw, ah, C_BORDER);
        int ly = ay + 4;
        g.text(font, "PROJECTION", ax + 5, ly, C_ACCENT, false);
        ly += 12;
        MapProjection.Kind[] kinds = MapProjection.Kind.values();
        String[] names = {"等经纬", "墨卡托", "极射赤面", "TPERS 盘面"};
        for (int i = 0; i < kinds.length; i++) {
            MapProjection.Kind k = kinds[i];
            button(g, names[i], ax + 3, ly, sw - 6, 15, projKind == k, () -> { projKind = k; projectionRgb = null; });
            ly += 17;
        }
        ly += 4;
        g.text(font, "LAYERS", ax + 5, ly, C_ACCENT, false);
        ly += 12;
        button(g, "底图 海陆 " + (projBase ? "开" : "关"), ax + 3, ly, sw - 6, 15, projBase, () -> { projBase = !projBase; projectionRgb = null; });
        ly += 17;
        button(g, "图像叠加 " + (projImage ? "开" : "关"), ax + 3, ly, sw - 6, 15, projImage, () -> { projImage = !projImage; projectionRgb = null; });
        ly += 17;
        button(g, "混合 " + projBlend + "%", ax + 3, ly, sw - 6, 15, () -> { projBlend = projBlend == 85 ? 60 : projBlend == 60 ? 35 : 85; projectionRgb = null; });
        ly += 17;
        button(g, "经纬网 " + (projGrid ? "开" : "关"), ax + 3, ly, sw - 6, 15, projGrid, () -> { projGrid = !projGrid; projectionRgb = null; });
        ly += 17;
        button(g, "海岸线 " + (projCoast ? "开" : "关"), ax + 3, ly, sw - 6, 15, projCoast, () -> { projCoast = !projCoast; projectionRgb = null; });
        ly += 17;
        button(g, "重新渲染", ax + 3, ly, sw - 6, 15, () -> { projectionRgb = null; });
        ly += 21;
        if (image.georef() == null) {
            txt(g, "该图像缺少地理参考", ax + 5, ly, C_AMBER, sw - 10);
            txt(g, "（旧版图库图像或无效扫描）", ax + 5, ly + 12, C_DIM, sw - 10);
        } else {
            double[] b = image.georef().bounds();
            txt(g, fmt("范围 %.1f..%.1f°N", b[0], b[1]), ax + 5, ly, C_DIM, sw - 10);
            txt(g, fmt("经度 %.1f..%.1f°", b[2], b[3]), ax + 5, ly + 12, C_DIM, sw - 10);
            txt(g, "图像来自卫星条带", ax + 5, ly + 28, 0xFF4C6275, sw - 10);
            txt(g, "（不含地球曲率形变）", ax + 5, ly + 40, 0xFF4C6275, sw - 10);
        }
        int vx = ax + sw + 6, vy = ay + 2, vw = aw - sw - 8, vh = ah - 4;
        g.fill(vx, vy, vx + vw, vy + vh, 0xFF04080D);
        border(g, vx, vy, vw, vh, C_BORDER);
        if (image.georef() == null) {
            g.text(font, "无法投影：缺少地理参考", vx + 12, vy + 20, C_AMBER, false);
            return;
        }
        int[] dims = projDims(vw, vh);
        int cw = dims[0], ch = dims[1];
        ensureProjection(cw, ch);
        if (projectionRgb == null) {
            g.text(font, "投影失败", vx + 12, vy + 20, C_RED, false);
            return;
        }
        int px0 = vx + (vw - cw) / 2, py0 = vy + (vh - ch) / 2;
        if (projTex != null) blitTexture(g, TEX_PROJ, px0, py0, cw, ch, cw, ch);
        g.text(font, names[projKind.ordinal()] + " · " + cw + "×" + ch, vx + 4, vy + vh - 11, C_MUTED, false);
    }

    private static int[] projDims(int vw, int vh) {
        int cw = Math.clamp(vw - 8, 120, 384);
        int ch = (int) Math.max(80, Math.min(232, (long) cw * (vh - 8) / Math.max(1, vw - 8)));
        cw = (int) Math.max(120, Math.min(384, (long) ch * (vw - 8) / Math.max(1, vh - 8)));
        return new int[]{cw, ch};
    }

    private void exportViewer(boolean projection) {
        if (image == null) return;
        try {
            Path dir = FabricLoader.getInstance().getGameDir().resolve("hamradio-wxsat").resolve("exports");
            Files.createDirectories(dir);
            String id;
            try { id = UUID.fromString(image.id()).toString(); } catch (IllegalArgumentException e) { id = "image"; }
            boolean ok;
            if (!projection) {
                ensureRgb();
                int iw = image.width(), ih = image.height();
                int[] copy = rgbAdjusted.clone();
                if ((ovCoast || ovGrid) && image.georef() != null) {
                    ensureOverlay();
                    for (int i = 0; i < copy.length; i++) { int o = overlayCache[i]; if (o != 0) copy[i] = o & 0xFFFFFF; }
                }
                String name = id + "_view" + viewerMode + ".png";
                String annot = image.sat() + " " + utc(image.utc()) + " · " + ViewerMap.MODES[viewerMode];
                ok = ViewerMap.savePng(dir.resolve(name), iw, ih, copy, annot);
                local = ok ? "已导出 " + name : "导出失败";
            } else {
                if (image.georef() == null) { local = "该图像缺少地理参考，无法投影导出"; localUntil = System.currentTimeMillis() + 3000; return; }
                int[] ed = projDims(MW() - 160, MH() - 50);
                int prevCw = projCw, prevCh = projCh;
                ensureProjection(ed[0], ed[1]);
                if (projectionRgb == null) { local = "投影渲染失败"; localUntil = System.currentTimeMillis() + 3000; return; }
                String name = id + "_map_" + projKind.name().toLowerCase(Locale.ROOT) + ".png";
                String annot = image.sat() + " " + utc(image.utc()) + " · " + new String[]{"等经纬","墨卡托","极射赤面","TPERS 盘面"}[projKind.ordinal()] + " 投影";
                ok = ViewerMap.savePng(dir.resolve(name), projCw, projCh, projectionRgb, annot);
                local = ok ? "已导出 " + name : "导出失败";
            }
        } catch (Exception e) {
            local = "导出失败：" + e.getClass().getSimpleName();
        }
        localUntil = System.currentTimeMillis() + 4000;
    }

    // ---------------------------------------------------------------- Scheduler

    private record SchedRow(int idx, JsonObject sat, long rise) {}

    private List<SchedRow> schedRows() {
        List<SchedRow> rows = new ArrayList<>();
        for (int i = 0; i < sats.size(); i++) {
            JsonObject s = sats.get(i).getAsJsonObject();
            if (bool(s, "geo") || bool(s, "demo")) continue;
            JsonObject pass = obj(s, "pass");
            rows.add(new SchedRow(i, s, pass == null ? Long.MAX_VALUE : lng(pass, "rise")));
        }
        rows.sort(Comparator.comparingLong(SchedRow::rise));
        return rows;
    }

    private void renderScheduler(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        List<SchedRow> rows = schedRows();
        if (rows.isEmpty()) {
            g.fill(ax, ay, ax + aw, ay + ah, C_PANEL);
            border(g, ax, ay, ax + aw, ay + ah, C_BORDER);
            g.text(font, "正在加载卫星目录… 若长时间无数据可点「刷新」", ax + 10, ay + 16, C_MUTED, false);
            button(g, "刷新目录", ax + 10, ay + 34, 80, 18, () -> send("sats", ""));
            return;
        }
        int lw = (int) (aw * 0.42), rx = ax + lw + 6, rw = aw - lw - 6;
        g.fill(ax, ay, ax + lw, ay + ah, C_PANEL);
        border(g, ax, ay, lw, ah, C_BORDER);
        g.text(font, "SCHEDULER · 极轨过境（现役/备用 " + rows.size() + "）", ax + 5, ay + 4, C_ACCENT, false);
        int slots = Math.max(1, (ah - 30) / 15);
        schedScroll = Math.clamp(schedScroll, 0, Math.max(0, rows.size() - slots));
        int ly = ay + 18;
        for (int i = schedScroll; i < Math.min(rows.size(), schedScroll + slots); i++) {
            SchedRow r = rows.get(i);
            int id = num(r.sat(), "id");
            boolean sel = schedSelId == id;
            if (sel) g.fill(ax + 3, ly, ax + lw - 3, ly + 14, 0xFF17384C);
            String rise = r.rise() == Long.MAX_VALUE ? "无过境" : shortUtc(r.rise());
            int col = sel ? 0xFFEAF6FF : C_MUTED;
            g.text(font, str(r.sat(), "name"), ax + 6, ly + 3, col, false);
            String right = str(r.sat(), "mode") + "  " + rise;
            g.text(font, right, ax + lw - 6 - font.width(right), ly + 3, sel ? 0xFF8FE3F3 : 0xFF567286, false);
            hot(ax + 3, ly, lw - 6, 14, () -> {
                schedSelId = id;
                passesId = -1;
                send("passes", id);
            });
            ly += 15;
        }
        // right detail
        g.fill(rx, ay, rx + rw, ay + ah, C_PANEL);
        border(g, rx, ay, rw, ah, C_BORDER);
        int sid = schedSelId;
        if (sid == 0) sid = num(rows.get(0).sat(), "id");
        JsonObject sat = null;
        for (SchedRow r : rows) if (num(r.sat(), "id") == sid) sat = r.sat();
        if (sat == null) sat = rows.get(0).sat();
        // auto request passes once
        long nowMs = System.currentTimeMillis();
        if (passesId != sid && (lastPassReqId != sid || nowMs - lastPassReqAt > 2200) && nowMs - lastPassReqAt > 800) {
            lastPassReqId = sid;
            lastPassReqAt = nowMs;
            send("passes", sid);
        }
        int dy = ay + 5;
        g.text(font, str(sat, "name") + "  ·  " + str(sat, "status") + "  ·  " + str(sat, "mode"), rx + 6, dy, C_ACCENT, false);
        dy += 12;
        txt(g, fmt("%.4f MHz · %s · %s · 门限 %.0f dB", lng(sat, "hz") / 1e6, str(sat, "operator"), str(sat, "band"), dbl(sat, "threshold")), rx + 6, dy, C_MUTED, rw - 12);
        dy += 12;
        JsonObject look = obj(sat, "look");
        if (look != null) { txt(g, fmt("方位 %.1f° · 仰角 %+.1f° · 距离 %.0f km · 多普勒 %+.0f Hz", dbl(look, "az"), dbl(look, "el"), dbl(look, "km"), dbl(look, "doppler")), rx + 6, dy, C_TEXT, rw - 12); dy += 12; }
        else { txt(g, "无实时轨道数据（TLE 未缓存或离线）", rx + 6, dy, C_AMBER, rw - 12); dy += 12; }
        if (!catalog) {
            int bw = (rw - 18) / 4;
            int sidF = sid;
            button(g, "调谐", rx + 5, dy, bw, 16, () -> { send("sat", sidF); enterPage(0); });
            button(g, "预约下次", rx + 8 + bw, dy, bw, 16, () -> send("schedule_sat", sidF));
            button(g, "立即录制", rx + 11 + 2 * bw, dy, bw, 16, () -> send("record_sat", sidF));
            button(g, "取消任务", rx + 14 + 3 * bw, dy, bw, 16, () -> send("cancel", ""));
            dy += 20;
        } else {
            dy += 4;
        }
        g.text(font, "NEXT PASSES · 升起 / 最高 / 落下（UTC）· 最大仰角", rx + 6, dy, C_ACCENT, false);
        dy += 12;
        int rowsN = Math.max(1, (ah - (dy - ay) - 38) / 12);
        if (passesId == sid && !passes.isEmpty()) {
            for (int i = 0; i < Math.min(rowsN, passes.size()); i++) {
                JsonObject p = passes.get(i).getAsJsonObject();
                txt(g, fmt("%2d. %s → %s → %s   %.0f°", i + 1, shortUtc(lng(p, "rise")), shortUtc(lng(p, "peak")), shortUtc(lng(p, "set")), dbl(p, "max")), rx + 8, dy, C_TEXT, rw - 12);
                dy += 12;
            }
            if (passes.isEmpty()) txt(g, "最近 24 小时内无有效过境（或轨道未缓存）", rx + 8, dy, C_AMBER, rw - 12);
        } else {
            txt(g, "正在计算过境预报…", rx + 8, dy, C_DIM, rw - 12);
        }
        int jy = ay + ah - 30;
        progress(g, rx + 6, jy, rw - 12, 8, livePhase.isEmpty() ? 0 : (double) liveRows / Math.max(1, liveTotal), "RECORDING".equals(livePhase) ? 0xFF35C5E8 : C_AMBER);
        txt(g, str(state, "job").isEmpty() ? "当前无录制/预约任务" : str(state, "job") + " · " + liveStage, rx + 6, jy + 12, C_MUTED, rw - 12);
    }

    // ---------------------------------------------------------------- Satellites

    private static final String[] FILTER_NAMES = {"全部", "现役", "备用/测试", "LEO", "GEO", "APT", "LRPT", "HRIT", "AHRPT"};

    private boolean satMatch(JsonObject s) {
        String status = str(s, "status"), mode = str(s, "mode");
        boolean geo = bool(s, "geo"), demo = bool(s, "demo");
        boolean ok = switch (satFilter) {
            case 1 -> "现役".equals(status);
            case 2 -> status.startsWith("备用") || status.startsWith("在轨");
            case 3 -> !geo && !demo;
            case 4 -> geo;
            case 5 -> "APT".equals(mode);
            case 6 -> "LRPT".equals(mode);
            case 7 -> "HRIT".equals(mode);
            case 8 -> "AHRPT".equals(mode);
            default -> true;
        };
        if (!ok) return false;
        if (satQuery != null && !satQuery.isBlank()) {
            String q = satQuery.trim().toLowerCase(Locale.ROOT);
            return (str(s, "name") + " " + str(s, "operator") + " " + str(s, "status") + " " + str(s, "note") + " " + lng(s, "id")).toLowerCase(Locale.ROOT).contains(q);
        }
        return true;
    }

    private int statusColor(String st) {
        if (st.startsWith("现役")) return C_GREEN;
        if (st.startsWith("在轨")) return C_ACCENT;
        if (st.startsWith("备用")) return C_AMBER;
        return C_DIM;
    }

    private void renderSatellites(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        if (sats.isEmpty()) {
            g.fill(ax, ay, ax + aw, ay + ah, C_PANEL);
            border(g, ax, ay, aw, ah, C_BORDER);
            g.text(font, "正在加载卫星目录…", ax + 10, ay + 16, C_MUTED, false);
            button(g, "刷新目录", ax + 10, ay + 34, 80, 18, () -> send("sats", ""));
            return;
        }
        // filter chips row
        int fx = ax, fy = ay + 2;
        for (int i = 0; i < FILTER_NAMES.length; i++) {
            int f = i;
            int cw2 = chipWidth(FILTER_NAMES[i]);
            if (fx + cw2 > ax + aw - 172) break;
            chip(g, FILTER_NAMES[i], fx, fy, satFilter == i);
            hot(fx, fy, cw2, 14, () -> { satFilter = f; satScroll = 0; });
            fx += cw2 + 3;
        }
        int ly0 = ay + 20;
        List<Integer> filtered = new ArrayList<>();
        for (int i = 0; i < sats.size(); i++) if (satMatch(sats.get(i).getAsJsonObject())) filtered.add(i);
        if (!filtered.contains(satSel)) satSel = filtered.isEmpty() ? 0 : filtered.get(0);
        int lw = (int) (aw * 0.54), rx = ax + lw + 6, rw = aw - lw - 6;
        int listH = ah - (ly0 - ay);
        g.fill(ax, ly0, ax + lw, ay + ah, C_PANEL);
        border(g, ax, ly0, lw, listH, C_BORDER);
        int slots = Math.max(1, (listH - 24) / 14);
        satScroll = Math.clamp(satScroll, 0, Math.max(0, filtered.size() - slots));
        int pos = filtered.indexOf(satSel);
        if (pos >= 0) {
            if (pos < satScroll) satScroll = pos;
            else if (pos >= satScroll + slots) satScroll = pos - slots + 1;
        }
        g.text(font, fmt("SATELLITES · 符合 %d / %d 颗 · 现役+备用", filtered.size(), sats.size()), ax + 5, ly0 + 4, C_ACCENT, false);
        int ry = ly0 + 18;
        for (int k = satScroll; k < Math.min(filtered.size(), satScroll + slots); k++) {
            int idx = filtered.get(k);
            JsonObject s = sats.get(idx).getAsJsonObject();
            boolean sel = idx == satSel;
            if (sel) g.fill(ax + 3, ry, ax + lw - 3, ry + 14, 0xFF17384C);
            int sc = statusColor(str(s, "status"));
            g.fill(ax + 6, ry + 4, ax + 9, ry + 10, sc);
            String nm = str(s, "name");
            g.text(font, nm, ax + 13, ry + 3, sel ? 0xFFEAF6FF : C_MUTED, false);
            String right = str(s, "mode") + " " + fmt("%.4f", lng(s, "hz") / 1e6);
            g.text(font, right, ax + lw - 6 - font.width(right), ry + 3, sel ? 0xFF8FE3F3 : 0xFF567286, false);
            hot(ax + 3, ry, lw - 6, 14, () -> {
                satSel = idx;
                passesId = -1;
            });
            ry += 14;
        }
        if (filtered.isEmpty()) txt(g, "没有符合筛选条件的卫星", ax + 8, ly0 + 24, C_AMBER, lw - 16);
        // detail panel
        JsonObject s = sats.get(Math.clamp(satSel, 0, sats.size() - 1)).getAsJsonObject();
        int id = num(s, "id");
        g.fill(rx, ly0, rx + rw, ay + ah, C_PANEL);
        border(g, rx, ly0, rw, listH, C_BORDER);
        int dy = ly0 + 5;
        txt(g, str(s, "name"), rx + 6, dy, 0xFFEAF6FF, rw - 60);
        String st = str(s, "status");
        g.text(font, st, rx + rw - 6 - font.width(st), dy, statusColor(st), false);
        dy += 13;
        txt(g, "NORAD " + id + " · " + str(s, "operator") + " · " + (bool(s, "geo") ? "静止轨道 GEO" : "极轨 LEO"), rx + 6, dy, C_MUTED, rw - 12);
        dy += 12;
        txt(g, fmt("%s · %.4f MHz · 带宽 %.0f kHz", str(s, "mode"), lng(s, "hz") / 1e6, dbl(s, "width") / 1000.0), rx + 6, dy, C_TEXT, rw - 12);
        dy += 12;
        txt(g, str(s, "band") + " · 极化 " + str(s, "polar") + fmt(" · 门限 %.0f dB · EIRP %.0f dBW", dbl(s, "threshold"), dbl(s, "eirp")), rx + 6, dy, C_MUTED, rw - 12);
        dy += 14;
        dy += wrap(g, rx + 6, dy, rw - 12, 11, 0xFFA9C2D5, str(s, "note"), 3) * 11 + 4;
        JsonObject look = obj(s, "look");
        if (look != null) {
            txt(g, fmt("方位 %.1f° · 仰角 %+.1f° · 距离 %.0f km", dbl(look, "az"), dbl(look, "el"), dbl(look, "km")), rx + 6, dy, C_TEXT, rw - 12); dy += 11;
            txt(g, fmt("多普勒 %+.0f Hz · 轨道历元 %s", dbl(look, "doppler"), utc(lng(look, "epoch"))), rx + 6, dy, C_MUTED, rw - 12); dy += 12;
        } else {
            txt(g, bool(s, "demo") ? "退役演示：无实时轨道" : "无实时轨道数据（TLE 缓存缺失或过期）", rx + 6, dy, C_AMBER, rw - 12); dy += 12;
        }
        JsonObject pass = obj(s, "pass");
        if (pass != null) {
            txt(g, "下次过境 " + shortUtc(lng(pass, "rise")) + " → " + shortUtc(lng(pass, "set")) + fmt(" · 最大仰角 %.0f°", dbl(pass, "max")), rx + 6, dy, C_GREEN, rw - 12);
            dy += 13;
        }
        dy += 4;
        if (!catalog) {
            int bw = (rw - 12) / 3;
            button(g, "调谐接收", rx + 4, dy, bw - 2, 17, true, () -> { send("sat", id); enterPage(0); });
            button(g, "预约过境", rx + 6 + bw, dy, bw - 2, 17, () -> send("schedule_sat", id));
            button(g, "立即录制", rx + 8 + 2 * bw, dy, bw - 2, 17, () -> send("record_sat", id));
            dy += 21;
        }
        if (dy + 16 < ly0 + listH) {
            button(g, "查看过境表", rx + 4, dy, Math.min(90, rw - 8), 16, () -> { schedSelId = id; passesId = -1; enterPage(3); });
        }
    }

    // ---------------------------------------------------------------- Gallery

    private void renderGallery(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        g.fill(ax, ay, ax + aw, ay + ah, C_PANEL);
        border(g, ax, ay, aw, ah, C_BORDER);
        g.text(font, "PRODUCTS · 个人图库  第 " + (galleryPage + 1) + "/" + galleryPages + " 页 · 共 " + galleryTotal + " 张", ax + 6, ay + 5, C_ACCENT, false);
        int slots = Math.max(1, (ah - 56) / 16);
        gallerySel = Math.clamp(gallerySel, 0, Math.max(0, gallery.size() - 1));
        for (int i = 0; i < Math.min(gallery.size(), slots); i++) {
            JsonObject p = gallery.get(i).getAsJsonObject();
            int ry = ay + 20 + i * 16;
            int gi = i;
            boolean sel = i == gallerySel;
            if (sel) g.fill(ax + 4, ry, ax + aw - 4, ry + 15, 0xFF17384C);
            String line = fmt("%-16s  %s · 缺行 %d · %s", str(p, "sat"), utc(lng(p, "utc")), num(p, "missingRows"), str(p, "id"));
            txt(g, line, ax + 8, ry + 3, sel ? 0xFFEAF6FF : C_MUTED, aw - 16);
            hot(ax + 4, ry, aw - 8, 15, () -> gallerySel = gi);
        }
        if (gallery.isEmpty()) {
            txt(g, galleryTotal == 0 ? "尚无图像。录制结束后会自动解码入库。" : "本页没有可显示的图像记录。", ax + 10, ay + 28, C_DIM, aw - 20);
        }
        int by = ay + ah - 22;
        button(g, "上一页", ax + 4, by, 56, 17, galleryPage > 0, () -> { if (galleryPage > 0) send("gallery", galleryPage - 1); });
        button(g, "上一条", ax + 62, by, 56, 17, () -> gallerySel = Math.max(0, gallerySel - 1));
        button(g, "下一条", ax + 120, by, 56, 17, () -> gallerySel = Math.min(Math.max(0, gallery.size() - 1), gallerySel + 1));
        button(g, "下一页", ax + 178, by, 56, 17, galleryPage + 1 < galleryPages, () -> { if (galleryPage + 1 < galleryPages) send("gallery", galleryPage + 1); });
        button(g, "打开图像", ax + 238, by, 72, 17, true, true, () -> {
            if (!gallery.isEmpty() && gallerySel < gallery.size())
                send("view", str(gallery.get(gallerySel).getAsJsonObject(), "id"));
        });
        button(g, "刷新", ax + 314, by, 48, 17, () -> send("gallery", galleryPage));
    }

    // ---------------------------------------------------------------- Settings

    private void renderSettings(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        int lw = (int) (aw * 0.48), rx = ax + lw + 6, rw = aw - lw - 6;
        g.fill(ax, ay, ax + lw, ay + ah, C_PANEL);
        border(g, ax, ay, lw, ah, C_BORDER);
        int dy = ay + 5;
        g.text(font, "SETTINGS · 站点与终端", ax + 5, dy, C_ACCENT, false); dy += 14;
        txt(g, "设备：" + str(state, "title") + " · 状态 " + str(state, "status"), ax + 5, dy, C_TEXT, lw - 10); dy += 12;
        txt(g, fmt("站点经纬 %.4f°, %.4f°", dbl(state, "siteLat"), dbl(state, "siteLon")), ax + 5, dy, C_MUTED, lw - 10); dy += 12;
        txt(g, "星历源：" + str(state, "orbitSource") + (bool(state, "orbitOnline") ? "（在线）" : "（离线缓存）"), ax + 5, dy, C_MUTED, lw - 10); dy += 12;
        txt(g, fmt("成像：pass_lines %d 行 · 行间隔 %.2f s · 静止扫描 %d s · 预热 %d s", num(state, "passLines"), dbl(state, "rowSeconds"), num(state, "geoScanSeconds"), num(state, "preAosSeconds")), ax + 5, dy, C_MUTED, lw - 10); dy += 12;
        txt(g, fmt("接收：SDR %d/4 · %d kS/s · 增益 %d dB · 极化 %s · 静噪 %d dB", num(state, "sdr") + 1, num(state, "rate") / 1000, num(state, "gain"), str(state, "polar"), num(state, "squelch")), ax + 5, dy, C_TEXT, lw - 10); dy += 12;
        txt(g, fmt("偏置 %s · 多普勒 %s · 频率 %.6f MHz", (num(state, "setting") & 1) != 0 ? "开" : "关", (num(state, "setting") & 2) != 0 ? "开" : "关", lng(state, "hz") / 1e6), ax + 5, dy, C_MUTED, lw - 10); dy += 16;
        button(g, "自动录制: " + (bool(state, "autoRec") ? "开" : "关"), ax + 5, dy, (lw - 12) / 2, 17, bool(state, "autoRec"), () -> send("auto_record", ""));
        button(g, "刷新星历", ax + 7 + (lw - 12) / 2, dy, (lw - 12) / 2, 17, () -> send("refresh_orbits", "")); dy += 20;
        button(g, "导出预设", ax + 5, dy, (lw - 12) / 3, 17, () -> send("preset_save", ""));
        button(g, "导入预设", ax + 7 + (lw - 12) / 3, dy, (lw - 12) / 3, 17, () -> send("preset_load", ""));
        button(g, "打开图库", ax + 9 + 2 * (lw - 12) / 3, dy, (lw - 12) / 3, 17, () -> enterPage(5)); dy += 20;
        button(g, "关闭终端", ax + 5, dy, lw - 10, 17, () -> onClose()); dy += 22;
        g.text(font, "LINK LOG · 链路预算明细（滚轮）", ax + 5, dy, C_ACCENT, false); dy += 12;
        JsonArray chain = arr(state, "chain");
        g.fill(ax + 4, dy, ax + lw - 4, ay + ah - 4, 0xFF08121B);
        border(g, ax + 4, dy, lw - 8, ay + ah - 4 - dy, C_BORDER);
        int lineH = 10, lines = Math.max(1, (ay + ah - 8 - dy) / lineH);
        chainScroll = Math.clamp(chainScroll, 0, Math.max(0, chain.size() - lines));
        for (int i = 0; i < lines && chainScroll + i < chain.size(); i++) {
            txt(g, chain.get(chainScroll + i).getAsString(), ax + 7, dy + 3 + i * lineH, 0xFF8FA7B9, lw - 14);
        }
        // right: quick actions / notes
        g.fill(rx, ay, rx + rw, ay + ah, C_PANEL);
        border(g, rx, ay, rw, ah, C_BORDER);
        int ry = ay + 5;
        g.text(font, "ABOUT · SATDUMP WXSAT", rx + 5, ry, C_ACCENT, false); ry += 14;
        ry += wrap(g, rx + 6, ry, rw - 12, 11, C_MUTED,
                "游戏内气象卫星工作台：真实 APT 2400 Hz 调幅与 39 位同步码解调；LRPT OQPSK + CCSDS RS(255,223) + Viterbi；HRIT BPSK / AHRPT QPSK CCSDS 数字链路；接收机频谱/瀑布、解码统计与星座、图像产品与地图投影、过境计划、全现役/备用卫星目录。",
                8) * 11 + 6;
        txt(g, "当前卫星", rx + 6, ry, C_ACCENT, rw - 12); ry += 12;
        txt(g, str(state, "sat") + " · " + str(state, "mode") + " · " + str(state, "satStatus"), rx + 6, ry, C_TEXT, rw - 12); ry += 12;
        ry += wrap(g, rx + 6, ry, rw - 12, 11, C_DIM, str(state, "satNote"), 3) * 11 + 6;
        txt(g, "任务：" + (str(state, "job").isEmpty() ? "空闲" : str(state, "job")), rx + 6, ry, C_TEXT, rw - 12); ry += 12;
        txt(g, "阶段：" + (liveStage.isEmpty() ? "—" : liveStage), rx + 6, ry, C_MUTED, rw - 12); ry += 12;
        txt(g, "解码统计：RS 已纠 " + num(state, "scRsCorrected") + " · 不可纠 " + num(state, "scRsUncorrected") + " · 段通过 " + num(state, "scSegOk") + "/丢弃 " + num(state, "scSegLost"), rx + 6, ry, C_MUTED, rw - 12); ry += 16;
        if (ry + 16 < ay + ah) {
            button(g, "打开卫星目录", rx + 5, ry, rw - 10, 17, () -> enterPage(4)); ry += 20;
        }
        if (ry + 16 < ay + ah) {
            button(g, "打开设置说明图例", rx + 5, ry, rw - 10, 17, () -> {
                local = "提示：Viewer 可拖拽平移、滚轮缩放；投影页可切换 4 种投影与图层";
                localUntil = System.currentTimeMillis() + 5000;
            });
        }
    }

    // ---------------------------------------------------------------- generic device page

    private String settingText() {
        int i = Math.clamp((long) num(state, "setting"), 0, 3);
        return switch (str(state, "id")) {
            case "inline_bpf" -> new String[]{"中心 137.5 MHz · 带宽 3 MHz", "中心 137.9 MHz · 带宽 3 MHz", "中心 1687.1 MHz · 带宽 4 MHz", "中心 1694.1 MHz · 带宽 4 MHz"}[i];
            case "inline_att" -> "衰减 " + new int[]{3, 6, 10, 20}[i] + " dB";
            case "inline_down" -> "本振 " + (1557.0 + i * 0.001) + " MHz · 转换损失 8 dB";
            case "inline_dcblock" -> "直流截止 · 插入损耗 0.45 dB";
            case "inline_lna" -> "需同轴偏置 · 137 MHz 18 dB / L 波段 20 dB";
            case "inline_bias" -> "朝天线端送偏置 · 需独立 DC";
            case "mast_box" -> new String[]{"外部偏置", "内置 LNA 直供（需 DC）", "旁路", "旁路"}[i];
            case "coax_switch" -> "当前选通 " + (i % 2 == 0 ? "A" : "B");
            case "splitter2" -> "一进两出 · 每路 −3.5 dB";
            case "lightning_arrestor", "ground_rod" -> "接地只影响游戏内雷暴故障，不是实时电气测量。";
            default -> "选端口后关闭本页，再持对应线材右键。";
        };
    }

    private boolean pointing() {
        return state.has("antenna") || "rotator".equals(str(state, "id"));
    }

    private void renderDevice(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        g.fill(ax, ay, ax + aw, ay + ah, C_PANEL);
        border(g, ax, ay, aw, ah, C_BORDER);
        int dy = ay + 6;
        String title = str(state, "title");
        g.text(font, "DEVICE · " + title, ax + 6, dy, C_ACCENT, false);
        dy += 14;
        txt(g, str(state, "power") + " · " + (bool(state, "enabled") ? "启用" : "关闭") + " · " + str(state, "status"), ax + 6, dy, C_TEXT, aw - 12);
        dy += 12;
        if (state.has("antenna")) {
            txt(g, str(state, "antenna") + (str(state, "feed").isEmpty() ? "" : " · 馈源已装"), ax + 6, dy, C_MUTED, aw - 12);
            dy += 12;
        }
        if (pointing()) {
            txt(g, fmt("当前方位 %.1f° · 仰角 %.1f°", dbl(state, "az"), dbl(state, "el")), ax + 6, dy, 0xFF8FE3F3, aw - 12);
            dy += 14;
            int cw = (aw - 8) / 3;
            // azBox/elBox positioned by init at MY()+54
            button(g, "手动指向", ax + 2 + 2 * cw, MY() + 53, cw - 4, 17, true, this::applyAim);
            int ty = MY() + 76;
            if ("rotator".equals(str(state, "id"))) {
                g.text(font, "ROTATOR TRACK · 自动跟踪", ax + 6, ty, C_ACCENT, false);
                ty += 13;
                int bw = Math.min(88, (aw - 16) / 5);
                String[] names = {"Meteor-M2 3", "Meteor-M2 4", "GOES-18", "GOES-19", "停跟"};
                int[] ids = {57166, 59051, 51850, 60133, 0};
                for (int i = 0; i < 5; i++) {
                    int target = ids[i];
                    button(g, names[i], ax + 6 + i * (bw + 4), ty, bw, 16, target == num(state, "target"), () -> send("track", target));
                }
                ty += 22;
            }
            dy = Math.max(dy, ty);
        } else if ("speaker".equals(str(state, "id"))) {
            txt(g, "音量 " + num(state, "volume") + "% · 静噪 " + num(state, "squelch") + " dB", ax + 6, dy, 0xFF8FE3F3, aw - 12);
            dy += 14;
            int bw = (aw - 28) / 4;
            button(g, "音量 −", ax + 6, dy, bw, 17, () -> send("volume", num(state, "volume") - 10));
            button(g, "音量 +", ax + 10 + bw, dy, bw, 17, () -> send("volume", num(state, "volume") + 10));
            button(g, "静噪 −", ax + 14 + 2 * bw, dy, bw, 17, () -> send("squelch", num(state, "squelch") - 2));
            button(g, "静噪 +", ax + 18 + 3 * bw, dy, bw, 17, () -> send("squelch", num(state, "squelch") + 2));
            dy += 24;
        } else {
            txt(g, settingText(), ax + 6, dy, 0xFF8FE3F3, aw - 12);
            dy += 14;
            int bw = (aw - 20) / 2;
            button(g, bool(state, "enabled") ? "关闭设备" : "启用设备", ax + 6, dy, bw, 17, bool(state, "enabled"), () -> send("toggle", ""));
            button(g, "切换档位", ax + 12 + bw, dy, bw, 17, () -> send("setting", ""));
            dy += 24;
        }
        // ports
        JsonArray ports = arr(state, "ports");
        if (!ports.isEmpty()) {
            g.text(font, "PORTS · 端口与接线（选口后关闭本页，持对应线材右键）", ax + 6, dy, C_ACCENT, false);
            dy += 12;
            for (int i = 0; i < ports.size() && dy + 18 < ay + ah; i++) {
                JsonObject p = ports.get(i).getAsJsonObject();
                String line = str(p, "label") + " [" + str(p, "type") + "] " + str(p, "link") + (str(p, "adapter").isEmpty() ? "" : " · 转接");
                txt(g, line, ax + 6, dy + 3, C_MUTED, aw - 136);
                int port = i;
                button(g, "选口", ax + aw - 126, dy, 38, 16, () -> send("port", port));
                button(g, "断开", ax + aw - 85, dy, 38, 16, () -> send("unplug", port));
                button(g, "拆接头", ax + aw - 44, dy, 40, 16, () -> send("adapter_out", port));
                dy += 18;
            }
        }
    }

    private void renderDeviceLog(GuiGraphicsExtractor g) {
        int ax = MX(), ay = MY(), aw = MW(), ah = MH();
        g.fill(ax, ay, ax + aw, ay + ah, C_PANEL);
        border(g, ax, ay, aw, ah, C_BORDER);
        g.text(font, "LINK LOG · " + str(state, "title"), ax + 6, ay + 5, C_ACCENT, false);
        JsonArray chain = arr(state, "chain");
        int lineH = 11, lines = Math.max(1, (ah - 24) / lineH);
        chainScroll = Math.clamp(chainScroll, 0, Math.max(0, chain.size() - lines));
        if (chain.isEmpty()) txt(g, str(state, "status"), ax + 8, ay + 22, C_DIM, aw - 16);
        for (int i = 0; i < lines && chainScroll + i < chain.size(); i++) {
            txt(g, chain.get(chainScroll + i).getAsString(), ax + 8, ay + 22 + i * lineH, 0xFF8FA7B9, aw - 16);
        }
    }

    private void applyAim() {
        if (azBox == null || elBox == null) return;
        try {
            double az = Double.parseDouble(azBox.getValue().trim()), el = Double.parseDouble(elBox.getValue().trim());
            send("aim", az + "," + el);
        } catch (NumberFormatException ignored) {
            local = "方位/仰角格式无效";
            localUntil = System.currentTimeMillis() + 2500;
        }
    }

    // ---------------------------------------------------------------- mouse input

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean twice) {
        if (super.mouseClicked(event, twice)) return true;
        if (event.button() == 0) {
            for (int i = hots.size() - 1; i >= 0; i--) {
                Hot h = hots.get(i);
                if (event.x() >= h.x && event.x() < h.x + h.w && event.y() >= h.y && event.y() < h.y + h.h) {
                    h.action.run();
                    return true;
                }
            }
            if (page == 2 && viewerTab == 0 && image != null
                    && event.x() >= viewX && event.x() < viewX + viewW && event.y() >= viewY && event.y() < viewY + viewH) {
                dragging = true;
                dragStartX = event.x();
                dragStartY = event.y();
                panStartX = panX;
                panStartY = panY;
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (dragging && page == 2 && image != null && viewScale > 0) {
            panX = Math.clamp(panStartX - (event.x() - dragStartX) / viewScale, -image.width() * 0.6, image.width() * 0.6);
            panY = Math.clamp(panStartY - (event.y() - dragStartY) / viewScale, -image.height() * 0.6, image.height() * 0.6);
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        dragging = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical == 0) return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        int dir = vertical < 0 ? 1 : -1;
        if (page == 2 && viewerTab == 0 && image != null
                && mouseX >= viewX && mouseX < viewX + viewW && mouseY >= viewY && mouseY < viewY + viewH) {
            zoom = Math.clamp(zoom * (dir > 0 ? 1.25 : 0.8), 1, 12);
            return true;
        }
        if (page == 3) {
            schedScroll = Math.clamp(schedScroll + dir, 0, Math.max(0, schedRows().size() - 1));
            return true;
        }
        if (page == 4) {
            satScroll = Math.clamp(satScroll + dir, 0, Math.max(0, sats.size() - 1));
            return true;
        }
        if (page == 5) {
            gallerySel = Math.clamp(gallerySel + dir, 0, Math.max(0, gallery.size() - 1));
            return true;
        }
        if (page == 6) {
            chainScroll = Math.clamp(chainScroll + dir, 0, Math.max(0, arr(state, "chain").size() - 1));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    static final class MinecraftAccess {
        static void screen(Screen s) {
            Minecraft.getInstance().gui.setScreen(s);
        }
    }
}
