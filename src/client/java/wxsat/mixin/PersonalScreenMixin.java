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
package wxsat.mixin;

import java.util.List;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import wxsat.client.WxClient;

@Mixin(
   targets = {"radio.client.PersonalScreen"},
   remap = false
)
public abstract class PersonalScreenMixin {
   private static final String[] WX$TABS = {"空间天气", "追星", "电离层", "HF 预测", "月球 EME"};

   @Shadow
   private int left;
   @Shadow
   private int top;
   @Shadow
   private int w;

   @Shadow
   private void button(String s, int x, int y, int width, Runnable action) {
      throw new AssertionError();
   }

   @Inject(
      method = {"init"},
      at = {@At("TAIL")}
   )
   private void wxsat$entry(CallbackInfo cb) {
      // 原界面按 5 个页签等分宽度；wxsat 追加第 6 个页签后需重新排布，避免“HF 预测”被挤成细缝、与“气象卫星/月球 EME”重叠。
      int gap = 3;
      int pw = Math.max(30, Math.min(62, (this.w - 20 - 5 * gap) / 6));
      Screen self = (Screen) (Object) this;
      List<? extends GuiEventListener> widgets = self.children();
      for (GuiEventListener el : widgets) {
         if (!(el instanceof AbstractWidget aw)) continue;
         int idx = wxsat$tabIndex(aw.getMessage().getString());
         if (idx < 0) continue;
         aw.setX(this.left + 10 + idx * (pw + gap));
         aw.setY(this.top + 27);
         aw.setWidth(pw);
      }
      this.button("气象卫星", 10 + 5 * (pw + gap), 27, pw, () -> WxClient.catalog(self));
   }

   private static int wxsat$tabIndex(String label) {
      if (label == null) return -1;
      String s = label.startsWith("• ") ? label.substring(2) : label;
      for (int i = 0; i < WX$TABS.length; i++) if (WX$TABS[i].equals(s)) return i;
      return -1;
   }
}
