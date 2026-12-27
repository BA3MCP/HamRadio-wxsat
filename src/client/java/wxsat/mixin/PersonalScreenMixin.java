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
   @Shadow
   private void button(String s, int x, int y, int width, Runnable action) {
      throw new AssertionError();
   }

   @Inject(
      method = {"init"},
      at = {@At("TAIL")}
   )
   private void wxsat$entry(CallbackInfo cb) {
      this.button("气象卫星", 256, 27, 70, () -> WxClient.catalog((Screen)(Object)this));
   }
}
