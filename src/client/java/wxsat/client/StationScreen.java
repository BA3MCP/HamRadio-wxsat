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
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import wxsat.Images;

final class StationScreen extends Screen {
   static final int GREEN = -6234672;
   static final int WHITE = -1774096;
   static final int MUTED = -5587514;
   static final int ALERT = -17538;
   private JsonObject state;
   private final boolean catalog;
   private final Screen back;
   private JsonArray gallery = new JsonArray();
   private int galleryPage;
   private int galleryPages = 1;
   private int galleryTotal;
   private Images.Product image;
   private int[] rgbCache;
   private int rgbCacheMode = -1;
   private Images.Product rgbCacheImage;
   private final Deque<byte[]> cascade = new ArrayDeque<>();
   private byte[] spec = new byte[64];
   int x;
   int y;
   int w;
   int h;
   int page;
   int sel;
   int catalogScroll;
   int lineScroll;
   int card;
   int product;
   boolean pc;
   private EditBox freq;
   private EditBox az;
   private EditBox el;
   String local = "";

   StationScreen(JsonObject data, boolean catalog, Screen back) {
      super(Component.literal(catalog ? "气象卫星 · UTC" : "HamRadio-wxsat"));
      this.catalog = catalog;
      this.back = back;
      this.state = data;
      this.pc = !catalog && str(data, "id").equals("station_pc");
      this.updateSpectrum();
   }

   void accept(String op, JsonObject data) {
      switch (op) {
         case "state":
         case "catalog":
            if (op.equals("catalog") == this.catalog) {
               this.state = data;
               this.updateSpectrum();
            }
            break;
         case "gallery":
            this.gallery = arr(data, "images");
            this.galleryPage = num(data, "page");
            this.galleryPages = Math.max(1, num(data, "pages"));
            this.galleryTotal = num(data, "total");
            this.card = 0;
            this.page = 3;
            this.init();
      }
   }

   void showImage(Images.Product p) {
      this.image = p;
      this.rgbCache = null;
      this.rgbCacheImage = null;
      this.rgbCacheMode = -1;
      // Only jump into the viewer if the player is still on the gallery tabs; never yank them back from another tab.
      if (this.page == 3 || this.page == 4) {
         this.page = 4;
         this.init();
      }
   }

   private void ensureRgbCache() {
      if (this.image == null) return;
      int n = this.image.width() * this.image.height();
      if (this.rgbCache != null && this.rgbCache.length == n && this.rgbCacheMode == this.product && this.rgbCacheImage == this.image) return;
      this.rgbCache = new int[n];
      for (int i = 0; i < n; i++) this.rgbCache[i] = this.image.pixel(this.product, i);
      this.rgbCacheMode = this.product;
      this.rgbCacheImage = this.image;
   }

   private void updateSpectrum() {
      if (this.pc) {
         byte[] data = decode(str(this.state, "spectrum"));
         if (data.length == 64) {
            this.spec = data;
            if (this.cascade.size() == 48) {
               this.cascade.removeLast();
            }

            this.cascade.addFirst(data);
         }
      }
   }

   private static byte[] decode(String x) {
      try {
         return Base64.getDecoder().decode(x);
      } catch (IllegalArgumentException var2) {
         return new byte[0];
      }
   }

   private static String str(JsonObject j, String k) {
      JsonElement e = j.get(k);
      return e != null && !e.isJsonNull() ? e.getAsString() : "";
   }

   private static int num(JsonObject j, String k) {
      return (int)lng(j, k);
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
      return j.has(k) && j.get(k).isJsonArray() ? j.getAsJsonArray(k) : new JsonArray();
   }

   private static JsonObject obj(JsonObject j, String k) {
      return j.has(k) && j.get(k).isJsonObject() ? j.getAsJsonObject(k) : null;
   }

   static String utc(long t) {
      return t == 0L ? "—" : Instant.ofEpochSecond(t).toString().replace('T', ' ').replace("Z", " UTC");
   }

   private void send(String op, Object value) {
      WxClient.send(op, String.valueOf(value));
   }

   private void b(String title, int a, int b, int s, Runnable f) {
      this.addRenderableWidget(Button.builder(Component.literal(title), n -> f.run()).bounds(this.x + a, this.y + b, s, 17).build());
   }

   private void row(int yy, String[] desc, Runnable... fs) {
      int cell = (this.w - 14) / desc.length;

      for (int i = 0; i < desc.length; i++) {
         this.b(desc[i], 7 + i * cell, yy, Math.max(18, cell - 3), fs[i]);
      }
   }

   private void page(int next) {
      this.page = next;
      this.lineScroll = 0;
      this.init();
   }

   private void stepSel(int delta) {
      int n = Math.max(1, arr(this.state, "sats").size());
      this.sel = Math.floorMod(this.sel + delta, n);
   }

   /** 星历列表可视行数：标题与站点两行在上，明细四行与脚注、按钮在下。 */
   private int catalogSlots() {
      return Math.max(1, (this.h - 96 - 6 - 56) / 14);
   }

   private int catalogMaxScroll() {
      return Math.max(0, arr(this.state, "sats").size() - this.catalogSlots());
   }

   private EditBox edit(String hint, int xx, int yy, int ww, String value) {
      EditBox e = new EditBox(this.font, this.x + xx, this.y + yy, ww, 17, Component.literal(hint));
      e.setMaxLength(18);
      e.setValue(value);
      e.setHint(Component.literal(hint));
      return (EditBox)this.addRenderableWidget(e);
   }

   protected void init() {
      this.clearWidgets();
      this.freq = null;
      this.az = null;
      this.el = null;
      this.w = Math.min(450, this.width - 8);
      this.h = Math.min(315, this.height - 8);
      this.x = (this.width - this.w) / 2;
      this.y = (this.height - this.h) / 2;
      this.b("×", this.w - 29, 5, 22, this::onClose);
      if (this.catalog) {
         this.row(
            this.h - 23,
            new String[]{"上一颗", "下一颗", "更新"},
            () -> this.stepSel(-1),
            () -> this.stepSel(1),
            () -> this.send("catalog", "")
         );
      } else {
         if (this.pc) {
            this.row(26, new String[]{"接收", "链路", "任务", "图库"}, () -> this.page(0), () -> this.page(1), () -> this.page(2), () -> this.send("gallery", "0"));
            if (this.page == 0) {
               int cw = (this.w - 14) / 4;
               this.freq = this.edit("频率 Hz", 7, 49, cw * 2 - 3, lng(this.state, "hz") + "");
               this.b("设频率", 7 + cw * 2, 49, cw - 3, () -> this.send("frequency", this.freq.getValue()));
               this.b("下一颗卫星", 7 + cw * 3, 49, cw - 3, this::nextSatellite);
               this.row(
                  69,
                  new String[]{"采样档", "增益档", "极化", "多普勒"},
                  () -> this.cycle("rate", new int[]{48000, 1024000, 2560000, 6000000}),
                  () -> this.cycle("gain", new int[]{0, 8, 16, 24, 32, 40, 48}),
                  this::polar,
                  () -> this.send("doppler", "")
               );
               this.row(
                  89,
                  new String[]{"偏置", "SDR 口", "监听", "扬声器"},
                  () -> this.send("bias", ""),
                  () -> this.send("receiver", (num(this.state, "sdr") + 1) % 4),
                  () -> this.send("listen", ""),
                  () -> this.send("speaker", "")
               );
               this.row(
                  this.h - 23,
                  new String[]{"静噪 −", "静噪 +", "录制", "解码"},
                  () -> this.send("squelch", num(this.state, "squelch") - 2),
                  () -> this.send("squelch", num(this.state, "squelch") + 2),
                  () -> this.send("record", ""),
                  () -> this.send("decode", "")
               );
            } else if (this.page == 2) {
               this.row(
                  52,
                  new String[]{"立即录制", "预约过境", "取消", "解码"},
                  () -> this.send("record", ""),
                  () -> this.send("reserve", ""),
                  () -> this.send("cancel", ""),
                  () -> this.send("decode", "")
               );
            } else if (this.page == 3) {
               this.row(
                  this.h - 23,
                  new String[]{"上一页", "上一条", "下一条", "下一页", "打开"},
                  () -> { if (this.galleryPage > 0) this.send("gallery", String.valueOf(this.galleryPage - 1)); },
                  () -> this.card = Math.max(0, this.card - 1),
                  () -> this.card = Math.min(Math.max(0, this.gallery.size() - 1), this.card + 1),
                  () -> { if (this.galleryPage + 1 < this.galleryPages) this.send("gallery", String.valueOf(this.galleryPage + 1)); },
                  () -> {
                     if (!this.gallery.isEmpty() && this.card < this.gallery.size()) {
                        this.send("view", str(this.gallery.get(this.card).getAsJsonObject(), "id"));
                     }
                  }
               );
            } else if (this.page == 4) {
               this.row(
                  this.h - 23, new String[]{"灰阶", "伪彩", "红外增强", "导出 PNG"}, () -> this.product = 0, () -> this.product = 1, () -> this.product = 2, this::export
               );
            }
         } else {
            boolean pointing = this.state.has("antenna") || str(this.state, "id").equals("rotator");
            if (pointing) {
               int cw = (this.w - 14) / 3;
               this.az = this.edit("方位 0–360", 7, 72, cw - 3, Math.round(dbl(this.state, "az")) + "");
               this.el = this.edit("仰角 0–90", 7 + cw, 72, cw - 3, Math.round(dbl(this.state, "el")) + "");
               this.b("手动指向", 7 + 2 * cw, 72, cw - 3, () -> this.send("aim", this.az.getValue() + "," + this.el.getValue()));
               if (str(this.state, "id").equals("rotator")) {
                  this.row(
                     95,
                     new String[]{"Meteor 2-3", "Meteor 2-4", "GOES-18", "GOES-19", "停跟"},
                     () -> this.send("track", 57166),
                     () -> this.send("track", 59051),
                     () -> this.send("track", 51850),
                     () -> this.send("track", 60133),
                     () -> this.send("track", 0)
                  );
               }
            } else if (str(this.state, "id").equals("speaker")) {
               this.row(
                  69,
                  new String[]{"音量 −", "音量 +", "静噪 −", "静噪 +"},
                  () -> this.send("volume", num(this.state, "volume") - 10),
                  () -> this.send("volume", num(this.state, "volume") + 10),
                  () -> this.send("squelch", num(this.state, "squelch") - 2),
                  () -> this.send("squelch", num(this.state, "squelch") + 2)
               );
            } else {
               this.row(70, new String[]{"启用 / 关闭", "切换档位"}, () -> this.send("toggle", ""), () -> this.send("setting", ""));
            }

            this.addPortControls(118);
         }

         if (this.pc && this.page == 1) {
            this.addPortControls(48);
         }
      }
   }

   private void addPortControls(int first) {
      int count = arr(this.state, "ports").size();

      for (int i = 0; i < count && first + i * 18 < this.h - 22; i++) {
         int n = i;
         int y = first + i * 18;
         this.b("选口", this.w - 125, y, 38, () -> this.send("port", n));
         this.b("断开", this.w - 84, y, 38, () -> this.send("unplug", n));
         this.b("拆接头", this.w - 43, y, 38, () -> this.send("adapter_out", n));
      }
   }

   private void nextSatellite() {
      int[] sats = new int[]{33591, 57166, 59051, 51850, 60133};

      for (int i = 0; i < sats.length; i++) {
         if (sats[i] == num(this.state, "satId")) {
            this.send("sat", sats[(i + 1) % sats.length]);
            return;
         }
      }

      this.send("sat", sats[0]);
   }

   private void cycle(String key, int[] v) {
      for (int i = 0; i < v.length; i++) {
         if (v[i] == num(this.state, key)) {
            this.send(key, v[(i + 1) % v.length]);
            return;
         }
      }

      this.send(key, v[0]);
   }

   private void polar() {
      String var1 = str(this.state, "polar");

      this.send("polar", switch (var1) {
         case "RHCP" -> "LHCP";
         case "LHCP" -> "LINEAR";
         default -> "RHCP";
      });
   }

   public boolean isPauseScreen() {
      return false;
   }

   public void onClose() {
      this.send("close", "");
      if (this.catalog && this.back != null) {
         StationScreen.MinecraftAccess.screen(this.back);
      } else {
         super.onClose();
      }
   }

   public boolean mouseScrolled(double a, double b, double c, double d) {
      if (this.catalog) {
         this.catalogScroll = (int)Math.clamp(this.catalogScroll + (d < 0.0 ? 1 : -1), 0, this.catalogMaxScroll());
         return true;
      }
      this.lineScroll = Math.clamp((long)(this.lineScroll + (d < 0.0 ? 1 : -1)), 0, Math.max(0, arr(this.state, "chain").size() - 1));
      return true;
   }

   private void text(GuiGraphicsExtractor g, String s, int xx, int yy, int colour) {
      this.text(g, s, xx, yy, colour, this.w - xx - 7);
   }

   private void text(GuiGraphicsExtractor g, String s, int xx, int yy, int color, int allowed) {
      if (allowed > 0 && yy >= 0 && yy < this.h - 3) {
         g.text(this.font, this.font.plainSubstrByWidth(s, allowed), this.x + xx, this.y + yy, color, false);
      }
   }

   private void label(GuiGraphicsExtractor g, String s, int yy) {
      this.text(g, s, 8, yy, -1774096);
   }

   public void extractBackground(GuiGraphicsExtractor g, int a, int b, float t) {
      g.fill(0, 0, this.width, this.height, -2113929216);
   }

   public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float t) {
      g.fill(this.x, this.y, this.x + this.w, this.y + this.h, -15656157);
      g.fill(this.x + 2, this.y + 2, this.x + this.w - 2, this.y + 23, -14597821);
      g.fill(this.x + 1, this.y + this.h - 2, this.x + this.w - 1, this.y + this.h - 1, -10910081);
      this.text(g, (this.catalog ? "气象卫星 · 公开轨道" : str(this.state, "title")) + "   /   HamRadio-wxsat", 8, 10, -6234672, this.w - 44);
      if (this.catalog) {
         this.renderCatalog(g);
      } else if (this.pc) {
         switch (this.page) {
            case 0:
               this.renderReceiver(g);
               break;
            case 1:
               this.renderChain(g);
               break;
            case 2:
               this.renderJobs(g);
               break;
            case 3:
               this.renderGallery(g);
               break;
            case 4:
               this.renderImage(g);
         }
      } else {
         this.renderDevice(g);
      }

      super.extractRenderState(g, mx, my, t);
   }

   private void renderCatalog(GuiGraphicsExtractor g) {
      JsonArray a = arr(this.state, "sats");
      if (!a.isEmpty()) {
         this.sel = Math.clamp(this.sel, 0, a.size() - 1);
         this.text(
            g,
            fmt(
               "%s %.2f°, %.2f° · %s",
               bool(this.state, "sample") ? "示例站" : "观测站",
               dbl(this.state, "lat"),
               dbl(this.state, "lon"),
               bool(this.state, "online") ? "轨道联网" : "仅缓存"
            ),
            8,
            30,
            -5587514
         );
         this.text(g, utc(lng(this.state, "utc")), 8, 42, -5587514);
         int slots = this.catalogSlots();
         this.catalogScroll = Math.clamp(this.catalogScroll, 0, this.catalogMaxScroll());
         if (this.sel < this.catalogScroll) {
            this.catalogScroll = this.sel;
         } else if (this.sel >= this.catalogScroll + slots) {
            this.catalogScroll = this.sel - slots + 1;
         }

         if (this.catalogMaxScroll() > 0) {
            this.text(g, "滚轮翻页 " + (this.catalogScroll + 1) + "–" + Math.min(a.size(), this.catalogScroll + slots) + " / " + a.size(), this.w - 132, 42, -5587514, 124);
         }

         int top = 56;

         for (int i = this.catalogScroll; i < Math.min(a.size(), this.catalogScroll + slots); i++) {
            JsonObject sat = a.get(i).getAsJsonObject();
            JsonObject look = obj(sat, "look");
            String status = bool(sat, "demo") ? "历史演示" : (look == null ? "轨道缺失或过期" : (dbl(look, "el") > 0.0 ? "可见" : "地平线下"));
            int yy = top + (i - this.catalogScroll) * 14;
            if (i == this.sel) {
               g.fill(this.x + 6, this.y + yy - 2, this.x + this.w - 6, this.y + yy + 11, -14134185);
            }

            this.text(
               g,
               fmt("%s  %.4f MHz  %s  %s", str(sat, "name"), lng(sat, "hz") / 1000000.0, str(sat, "mode"), status),
               8,
               yy,
               i == this.sel ? -6234672 : -1774096
            );
         }

         JsonObject sat = a.get(this.sel).getAsJsonObject();
         JsonObject look = obj(sat, "look");
         JsonObject pass = obj(sat, "pass");
         int detail = this.h - 96;
         if (look != null) {
            this.label(g, fmt("方位 %.1f° · 仰角 %+.1f° · 距离 %.0f km", dbl(look, "az"), dbl(look, "el"), dbl(look, "km")), detail);
            this.label(g, fmt("多普勒 %+.0f Hz · 轨道历元 %s", dbl(look, "doppler"), utc(lng(look, "epoch"))), detail + 14);
         } else {
            this.label(g, "无实时轨道数据", detail);
         }

         if (pass != null) {
            this.text(g, "升起 " + utc(lng(pass, "rise")) + " · 最高 " + utc(lng(pass, "peak")), 8, detail + 28, -6234672);
            this.label(g, "落下 " + utc(lng(pass, "set")) + fmt(" · 最高仰角 %.1f°", dbl(pass, "max")), detail + 42);
         } else {
            this.text(g, bool(sat, "demo") ? "已退役：离线历史演示，无实时轨道。" : (bool(sat, "geo") ? "静止轨道：按当前指向调盘，无极轨过境预约。" : "暂时没有有效的极轨过境预报。"), 8, detail + 28, -17538);
         }

         this.text(g, "可见不代表现实正在播发；接收与成像只发生在游戏中。", 8, this.h - 38, -5587514);
      }
   }

   private void renderReceiver(GuiGraphicsExtractor g) {
      this.label(
         g,
         fmt(
            "%s %s · %d kS/s · %d dB · %s",
            str(this.state, "sat"),
            str(this.state, "mode"),
            num(this.state, "rate") / 1000,
            num(this.state, "gain"),
            str(this.state, "polar")
         ),
         110
      );
      JsonObject listen = obj(this.state, "listen");
      this.text(
         g,
         fmt(
            "%.6f MHz · D %+.0f Hz · SNR %+.1f dB · 偏置 %s · 校频 %s",
            lng(this.state, "hz") / 1000000.0,
            dbl(this.state, "doppler"),
            dbl(this.state, "snr"),
            (num(this.state, "setting") & 1) == 0 ? "关" : "开",
            (num(this.state, "setting") & 2) == 0 ? "关" : "开"
         ),
         8,
         123,
         -6234672
      );
      this.text(
         g,
         str(this.state, "reason") + " · 静噪 " + num(this.state, "squelch") + " dB" + (listen != null && bool(listen, "enabled") ? " · 监听" : ""),
         8,
         137,
         -17538
      );
      int ww = (this.w - 24) / 2;
      int top = 154;
      int hh = Math.max(4, this.h - top - 49);
      int bx = this.x + 8;
      int by = this.y + top;
      g.fill(bx, by, bx + ww, by + hh, -16051173);
      g.fill(bx + ww + 7, by, bx + 2 * ww + 7, by + hh, -16051173);

      for (int i = 0; i < 64; i++) {
         int a = bx + i * ww / 64;
         int b = bx + (i + 1) * ww / 64;
         int k = Math.min(hh - 1, Byte.toUnsignedInt(this.spec[i]) * hh / 100);
         g.fill(a, by + hh - k, b, by + hh, -9382730);
      }

      int line = 0;

      for (byte[] r : this.cascade) {
         int a = by + line * hh / 48;
         int b = by + (line + 1) * hh / 48;
         line++;
         if (b > a) {
            for (int i = 0; i < 64; i++) {
               int v = Byte.toUnsignedInt(r[i]);
               int xx = bx + ww + 7 + i * ww / 64;
               g.fill(xx, a, bx + ww + 7 + (i + 1) * ww / 64, b, 0xFF000000 | v * 2 << 16 | Math.min(255, 25 + v * 2) << 8 | (int)(v * 1.35 + 28.0));
            }
         }
      }

      this.text(g, str(this.state, "job").isEmpty() ? str(this.state, "status") : str(this.state, "job"), 8, this.h - 40, -1774096);
   }

   private void renderChain(GuiGraphicsExtractor g) {
      this.renderPorts(g, 48);
      int start = 54 + arr(this.state, "ports").size() * 18;
      this.text(g, fmt("链路 · SNR %+.1f dB · NF %.1f dB · 滚轮查看", dbl(this.state, "snr"), dbl(this.state, "nf")), 8, start, -6234672);
      JsonArray a = arr(this.state, "chain");
      if (a.isEmpty()) {
         this.text(g, str(this.state, "reason"), 8, start + 16, -17538);
      }

      int yy = start + 16;

      for (int j = this.lineScroll; j < a.size() && yy < this.h - 13; yy += 13) {
         this.label(g, a.get(j).getAsString(), yy);
         j++;
      }
   }

   private void renderPorts(GuiGraphicsExtractor g, int start) {
      int yy = start + 4;

      for (JsonElement v : arr(this.state, "ports")) {
         if (yy >= this.h - 19) {
            break;
         }

         JsonObject p = v.getAsJsonObject();
         this.text(
            g, str(p, "label") + " [" + str(p, "type") + "] " + str(p, "link") + (str(p, "adapter").isEmpty() ? "" : " · 转接"), 8, yy, -1774096, this.w - 136
         );
         yy += 18;
      }
   }

   private void renderJobs(GuiGraphicsExtractor g) {
      this.label(g, "站内任务：" + str(this.state, "sat") + " · " + str(this.state, "mode"), 84);
      this.text(g, str(this.state, "job"), 8, 100, -6234672);
      this.text(g, str(this.state, "status"), 8, 116, -1774096);
      String stage = str(this.state, "scanStage");
      if (!stage.isEmpty()) this.text(g, "阶段：" + (stage.length() > 52 ? stage.substring(0, 52) : stage), 8, 128, -5587514);
      this.label(g, bool(this.state, "pending") ? "正在后台解码入库（如写入失败可点「解码」重试）。" : "录制完成后会自动解码写入图库（也可随时手动点解码）。", 146);
      this.label(g, fmt("极轨按 UTC 预约；当前 %.2f s/行（120 行约 %d s）。", dbl(this.state, "lineSeconds"), Math.round(dbl(this.state, "lineSeconds") * 120)), 164);
   }

   private void renderGallery(GuiGraphicsExtractor g) {
      this.label(g, "个人图库（第 " + (this.galleryPage + 1) + "/" + this.galleryPages + " 页，共 " + this.galleryTotal + " 张）", 52);
      int i = 0;

      for (JsonElement e : this.gallery) {
         JsonObject p = e.getAsJsonObject();
         this.text(g, str(p, "sat") + "  " + utc(lng(p, "utc")) + " · 缺行 " + num(p, "missingRows"), 8, 69 + 15 * i, i == this.card ? -6234672 : -5587514);
         i++;
      }

      if (this.gallery.isEmpty()) {
         this.text(g, this.galleryTotal == 0 ? "尚无图像。录制结束后会自动解码入库。" : "本页没有可显示的图像记录。", 8, 72, -5587514);
      }
   }

   private void renderImage(GuiGraphicsExtractor g) {
      if (this.image != null) {
         this.label(g, this.image.sat() + " · " + utc(this.image.utc()), 50);
         boolean apt = "APT".equals(this.image.downlink());
         this.text(g, apt ? "暗灰：未探索区 · 黑横条：失锁 · 两侧竖条与右端灰阶楔：APT 同步/遥测" : "暗灰：未探索区 · 暗噪点块：数字丢段/不可纠突发", 8, 64, -5587514);
         this.ensureRgbCache();
         int iw = this.image.width(), ih = this.image.height();
         int scale = Math.max(1, Math.min((this.h - 118) / ih, (this.w - 20) / iw));
         int offsetX = this.x + (this.w - iw * scale) / 2;
         int offsetY = this.y + 75;

         if (this.rgbCache != null) {
            for (int yy = 0; yy < ih; yy++) {
               int b = offsetY + yy * scale;
               if (b + scale > this.y + this.h - 35) break;
               int xx = 0;
               while (xx < iw) {
                  int colour = this.rgbCache[yy * iw + xx];
                  int end = xx + 1;
                  while (end < iw && this.rgbCache[yy * iw + end] == colour) end++;
                  g.fill(offsetX + xx * scale, b, offsetX + end * scale, b + scale, 0xFF000000 | colour);
                  xx = end;
               }
            }
         }

         String info = this.image.downlink() + (this.image.fecInfo().isEmpty() ? "" : " · " + this.image.fecInfo());
         if (info.length() > 76) info = info.substring(0, 76);
         this.text(g, this.image.width() + "×" + this.image.height() + " · 缺行 " + this.image.missingRows() + " · 缺块 " + this.image.missingPixels() + " · " + info, 8, this.h - 39, -6234672);
      }
   }

   private void renderDevice(GuiGraphicsExtractor g) {
      this.text(g, str(this.state, "power") + " · " + (bool(this.state, "enabled") ? "启用" : "关闭") + " · " + str(this.state, "status"), 8, 31, -6234672);
      if (this.state.has("antenna")) {
         this.text(g, str(this.state, "antenna") + (str(this.state, "feed").isEmpty() ? "" : " · 馈源已装"), 8, 45, -5587514);
      }

      if (this.state.has("antenna") || str(this.state, "id").equals("rotator")) {
         this.label(g, fmt("当前方位 %.1f° · 仰角 %.1f°", dbl(this.state, "az"), dbl(this.state, "el")), 58);
      } else if (str(this.state, "id").equals("speaker")) {
         this.label(g, "音量 " + num(this.state, "volume") + "% · 静噪 " + num(this.state, "squelch") + " dB", 52);
      } else {
         this.label(g, this.settingText(), 50);
      }

      this.renderPorts(g, 118);
   }

   private String settingText() {
      int i = Math.clamp((long)num(this.state, "setting"), 0, 3);
      String var2 = str(this.state, "id");

      return switch (var2) {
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

   private static String fmt(String s, Object... p) {
      return String.format(Locale.ROOT, s, p);
   }

   private void export() {
      if (this.image != null) {
         try {
            UUID id = UUID.fromString(this.image.id());
            int iw = this.image.width(), ih = this.image.height();
            BufferedImage img = new BufferedImage(iw, ih, BufferedImage.TYPE_INT_RGB);

            for (int y = 0; y < ih; y++) {
               for (int x = 0; x < iw; x++) {
                  img.setRGB(x, y, this.image.pixel(this.product, x, y));
               }
            }

            Path dir = StationScreen.MinecraftAccess.dir().resolve("hamradio-wxsat").resolve("exports");
            Files.createDirectories(dir);
            Path file = dir.resolve(id + "_" + new String[]{"gray", "false-color", "sim-ir"}[this.product] + ".png");
            if (!ImageIO.write(img, "PNG", file.toFile())) {
               throw new IOException("PNG writer missing");
            }

            this.local = "PNG 已导出";
         } catch (Exception var6) {
            this.local = "导出失败：" + var6.getClass().getSimpleName();
         }
      }
   }

   static final class MinecraftAccess {
      static void screen(Screen s) {
         Minecraft.getInstance().gui.setScreen(s);
      }

      static Path dir() {
         return FabricLoader.getInstance().getGameDir();
      }
   }
}
