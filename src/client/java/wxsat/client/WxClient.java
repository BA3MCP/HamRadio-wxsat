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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents.Disconnect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.network.chat.Component;
import wxsat.ImageTransfer;
import wxsat.Images;
import wxsat.Protocol;
import wxsat.WxMod;

public final class WxClient implements ClientModInitializer {
   private static Screen catalogParent;
   private static final ImageTransfer.Assembler IMAGES = new ImageTransfer.Assembler();

   public static void catalog(Screen returnTo) {
      if (!ClientPlayNetworking.canSend(Protocol.Command.TYPE)) {
         LocalPlayer p = Minecraft.getInstance().player;
         if (p != null) {
            p.sendOverlayMessage(Component.literal("服务器未安装 HamRadio-wxsat"));
         }
      } else {
         catalogParent = returnTo;
         send("catalog", "");
      }
   }

   public static void send(String op, String arg) {
      if (ClientPlayNetworking.canSend(Protocol.Command.TYPE)) {
         ClientPlayNetworking.send(new Protocol.Command(op, arg));
      }
   }

   public void onInitializeClient() {
      BlockEntityRenderers.register(WxMod.ENTITY, EquipmentRenderer::new);
      ClientPlayNetworking.registerGlobalReceiver(Protocol.State.TYPE, (s, ctx) -> ctx.client().execute(() -> accept(ctx.client(), s)));
      ClientPlayNetworking.registerGlobalReceiver(Protocol.Audio.TYPE, (p, ctx) -> WxClient.Audio.play(p.sample(), p.percent()));
      ClientPlayNetworking.registerGlobalReceiver(Protocol.ImageChunk.TYPE, (p, ctx) -> ctx.client().execute(() -> receiveImage(ctx.client(), p)));
      ClientPlayConnectionEvents.DISCONNECT.register((Disconnect)(h, c) -> {
         catalogParent = null;
         IMAGES.clear();
         WxClient.Audio.clear();
         if (c.gui.screen() instanceof StationScreen) {
            c.gui.setScreen(null);
         }
      });
   }

   private static void accept(Minecraft mc, Protocol.State s) {
      try {
         JsonObject j = JsonParser.parseString(s.json()).getAsJsonObject();
         Screen screen = mc.gui.screen();
         String var4 = s.op();
         switch (var4) {
            case "open":
               mc.gui.setScreen(new StationScreen(j, false, null));
               break;
            case "catalog_open":
               if (catalogParent != null && screen == catalogParent) {
                  mc.gui.setScreen(new StationScreen(j, true, catalogParent));
               }
               break;
            case "closed":
               if (screen instanceof StationScreen sc) {
                  sc.onClose();
                  if (mc.player != null) {
                     mc.player.sendOverlayMessage(Component.literal(j.get("why").getAsString()));
                  }
               }
               break;
            case "state":
            case "catalog":
            case "gallery":
            case "live":
            case "sats":
            case "passes":
            case "notice":
               if (screen instanceof StationScreen wx) {
                  wx.accept(s.op(), j);
               }
         }
      } catch (RuntimeException var7) {
      }
   }

   private static void receiveImage(Minecraft mc, Protocol.ImageChunk chunk) {
      try {
         var asm = IMAGES.accept(chunk.transfer(), chunk.meta(), chunk.part(), chunk.total(), chunk.data(), System.currentTimeMillis());
         if (!asm.complete()) return;
         Images.ImageMeta meta = Protocol.JSON.fromJson(asm.meta(), Images.ImageMeta.class);
         int rawLen = meta != null ? meta.rawLength() : 0;
         byte[][] planes = ImageTransfer.unpack(asm.packed(), rawLen);
         Images.Product product = Images.fromParts(meta, planes);
         if (product != null && mc.gui.screen() instanceof StationScreen wx) {
            wx.showImage(product);
         }
      } catch (Exception | LinkageError ignored) {
      }
   }

   static final class Audio {
      static final AudioFormat FORMAT = new AudioFormat(48000.0F, 16, 1, true, false);
      static final ArrayBlockingQueue<byte[]> QUEUE = new ArrayBlockingQueue<>(6);
      static boolean active;

      static synchronized void play(byte[] wave, int pct) {
         if (wave.length != 0) {
            byte[] pcm = new byte[wave.length * 2];
            double volume = Math.clamp((long)pct, 0, 100) / 100.0;

            for (int i = 0; i < wave.length; i++) {
               int s = (int)(wave[i] * 160 * volume);
               pcm[2 * i] = (byte)s;
               pcm[2 * i + 1] = (byte)(s >> 8);
            }

            if (!QUEUE.offer(pcm)) {
               QUEUE.poll();
               QUEUE.offer(pcm);
            }

            if (!active) {
               active = true;
               Thread worker = new Thread(WxClient.Audio::stream, "wxsat-monitor");
               worker.setDaemon(true);
               worker.start();
            }
         }
      }

      static void clear() {
         QUEUE.clear();
      }

      static void stream() {
         try (SourceDataLine line = AudioSystem.getSourceDataLine(FORMAT)) {
            line.open(FORMAT, 9600);
            line.start();

            byte[] next;
            while ((next = QUEUE.poll(2L, TimeUnit.SECONDS)) != null) {
               line.write(next, 0, next.length);
            }
         } catch (IllegalArgumentException | SecurityException | LineUnavailableException var21) {
            clear();
         } catch (InterruptedException var22) {
            Thread.currentThread().interrupt();
         } finally {
            synchronized (WxClient.Audio.class) {
               active = false;
            }
         }
      }
   }
}
