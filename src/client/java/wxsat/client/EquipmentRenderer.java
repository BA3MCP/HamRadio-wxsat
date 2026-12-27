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

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.CrumblingOverlay;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import wxsat.WxEntity;
import wxsat.WxMod;

final class EquipmentRenderer implements BlockEntityRenderer<WxEntity, EquipmentRenderer.State> {
   final ItemModelResolver items;

   EquipmentRenderer(Context p) {
      this.items = p.itemModelResolver();
   }

   public EquipmentRenderer.State createRenderState() {
      return new EquipmentRenderer.State();
   }

   public void extractRenderState(WxEntity e, EquipmentRenderer.State s, float pt, Vec3 cam, CrumblingOverlay breakProgress) {
      BlockEntityRenderer.super.extractRenderState(e, s, pt, cam, breakProgress);
      s.parts.clear();

      s.direction = switch (e.facing()) {
         case EAST -> -90.0F;
         case SOUTH -> 180.0F;
         case WEST -> 90.0F;
         default -> 0.0F;
      };

      for (int i = 0; i < e.units.length; i++) {
         WxEntity.Unit u = e.units[i];
         if (u != null) {
            String id = u.id;
            boolean ant = u.model().antenna();
            if (ant || id.equals("rotator")) {
               boolean rotor = id.equals("rotator");
               float scale = rotor ? 1.0F : scale(id);
               float pivot = rotor ? 0.555F : antennaPivot(id);
               float az = -((float)u.az);
               this.piece(e, s, id, id + "_mount", 0.0F, 0.0F, 0.0F, s.direction, 0.0F, scale, 0.0F, true);
               this.piece(e, s, id, id + "_head", 0.0F, 0.0F, 0.0F, az, (float)u.el, scale, pivot, true);
               if (!u.feed.isEmpty()) {
                  this.feed(e, s, u.feed, az, (float)u.el, scale, pivot);
               }
            } else if (i == 0 || i == 1) {
               this.piece(e, s, id, id, i == 0 ? -0.25F : 0.25F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, false);
            } else if (i != 3 && i != 4) {
               this.piece(e, s, id, id, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 1.0F, 0.0F, false);
            } else {
               this.piece(e, s, id, id, i == 3 ? -0.1875F : 0.1875F, 0.81F, 0.1875F, 0.0F, -90.0F, 0.6F, 0.0F, false);
            }
         }
      }
   }

   static float scale(String n) {
      return switch (n) {
         case "qfh", "turnstile", "v_dipole", "helix1700" -> 1.12F;
         case "grid18" -> 1.22F;
         case "dish18" -> 1.37F;
         case "dish24" -> 1.59F;
         case "dish30" -> 1.49F;
         case "helix137" -> 1.55F;
         default -> 1.0F;
      };
   }

   static float antennaPivot(String n) {
      return switch (n) {
         case "qfh" -> 0.5F;
         case "turnstile" -> 0.75F;
         case "v_dipole" -> 0.625F;
         case "yagi137", "lpda137" -> 0.688F;
         case "helix137", "helix1700" -> 0.375F;
         case "grid12" -> 0.8125F;
         case "grid18" -> 0.975F;
         case "dish18" -> 0.869F;
         case "dish24" -> 1.03F;
         case "dish30" -> 1.134F;
         case "dish_fixed" -> 0.775F;
         case "horn" -> 0.5625F;
         case "cantenna" -> 0.5625F;
         default -> 0.0F;
      };
   }

   void piece(
      WxEntity e, EquipmentRenderer.State s, String item, String model, float x, float y, float z, float az, float el, float scale, float pivot, boolean outer
   ) {
      Item it = WxMod.ITEMS.get(item);
      if (it != null) {
         ItemStack stack = new ItemStack(it);
         if (!item.equals(model)) {
            stack.set(DataComponents.ITEM_MODEL, WxMod.id(model));
         }

         ItemStackRenderState out = new ItemStackRenderState();
         this.items.updateForTopItem(out, stack, ItemDisplayContext.NONE, e.getLevel(), null, 0);
         s.parts.add(new EquipmentRenderer.Piece(out, x, y, z, az, el, scale, pivot, outer, false));
      }
   }

   void feed(WxEntity e, EquipmentRenderer.State s, String name, float az, float el, float scale, float pivot) {
      Item item = WxMod.ITEMS.get(name);
      if (item != null) {
         ItemStackRenderState out = new ItemStackRenderState();
         this.items.updateForTopItem(out, new ItemStack(item), ItemDisplayContext.NONE, e.getLevel(), null, 0);
         s.parts.add(new EquipmentRenderer.Piece(out, 0.0F, 0.0F, -0.31F * scale, az, el, 0.36F * scale, pivot * scale, true, true));
      }
   }

   public boolean shouldRenderOffScreen() {
      return true;
   }

   public int getViewDistance() {
      return 104;
   }

   public void submit(EquipmentRenderer.State s, PoseStack pose, SubmitNodeCollector nodes, CameraRenderState camera) {
      for (EquipmentRenderer.Piece a : s.parts) {
         pose.pushPose();
         pose.translate(0.5, 0.0, 0.5);
         if (!a.outer) {
            pose.mulPose(Axis.YP.rotationDegrees(s.direction));
         }

         pose.mulPose(Axis.YP.rotationDegrees(a.az));
         if (a.feed) {
            pose.translate(0.0F, a.pivot, 0.0F);
            pose.mulPose(Axis.XP.rotationDegrees(a.el));
            pose.translate(0.0, 0.015, a.z);
            pose.mulPose(Axis.YP.rotationDegrees(180.0F));
            pose.scale(a.scale, a.scale, a.scale);
            pose.translate(0.0, 0.15, 0.0);
         } else {
            pose.translate(a.x, a.y + a.pivot * a.scale, a.z);
            pose.mulPose(Axis.XP.rotationDegrees(a.el));
            pose.scale(a.scale, a.scale, a.scale);
            pose.translate(0.0, 0.5 - a.pivot, 0.0);
         }

         a.item.submit(pose, nodes, s.lightCoords, OverlayTexture.NO_OVERLAY, 0);
         pose.popPose();
      }
   }

   record Piece(ItemStackRenderState item, float x, float y, float z, float az, float el, float scale, float pivot, boolean outer, boolean feed) {
   }

   static final class State extends BlockEntityRenderState {
      final List<EquipmentRenderer.Piece> parts = new ArrayList<>();
      float direction;
   }
}
