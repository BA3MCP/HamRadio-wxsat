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
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import wxsat.Wiring;

@Mixin(targets="radio.GearItems$Reel",remap=false)
public abstract class ReelMixin {
    @Inject(method="useOn",at=@At("HEAD"),cancellable=true)
    private void wxsat$connect(UseOnContext c,CallbackInfoReturnable<InteractionResult> cb){
        if(c.getPlayer() instanceof ServerPlayer p&&Wiring.intercept(p,c))cb.setReturnValue(InteractionResult.SUCCESS);
    }
    @Inject(method="use",at=@At("HEAD"))
    private void wxsat$cancel(Level l,Player p,InteractionHand h,CallbackInfoReturnable<InteractionResult> cb){if(p.isShiftKeyDown()&&p instanceof ServerPlayer sp)Wiring.cancelReel(sp);}
}
