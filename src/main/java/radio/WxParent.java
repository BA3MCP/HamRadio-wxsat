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
package radio;

import java.math.BigInteger;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import radio.orbit.Orbit;

/** Narrow bridge to the verified HamRadio 3.2.3 classes; nothing from the parent is bundled. */
public final class WxParent {
    public static Orbit.Observer observer(){return SatelliteService.point;}
    public static boolean sample(){return SatelliteService.samplePoint;}

    public static boolean panel(ServerPlayer p){return !p.isSpectator()&&SatelliteService.panel(p);}
    public static int reelType(ItemStack stack){return stack.getItem() instanceof GearItems.Reel r?(r.coax?1:2):0;}
    public static BigInteger length(ItemStack stack){return GearItems.Reel.length(stack);}
    public static void length(ItemStack stack,BigInteger n){GearItems.Reel.length(stack,n);}
    public static boolean hasDraft(ServerPlayer p){return WireRoute.DRAFT.containsKey(p.getUUID());}
    public static void cancel(ServerPlayer p){WireRoute.cancel(p);}
    public static long metres(BlockPos a,BlockPos b){return WireRoute.length(a,b);}
    public record Power(UUID serial,long stock){}
    public static Power source(ServerLevel world,BlockPos pos,ServerPlayer p){
        var d=Device.at(world,DeviceBlock.root(world,pos));
        if(d==null||!d.battery()&&!d.generator()||p!=null&&(!d.access(p)||!world.mayInteract(p,d.getBlockPos())))return null;
        return new Power(d.serial,d.burnt||!d.enabled?0:d.energy);
    }
    public static BlockPos powerRoot(ServerLevel world,BlockPos pos){return DeviceBlock.root(world,pos);}
    public static boolean take(ServerLevel world,BlockPos pos,UUID serial,long amount){
        var d=Device.at(world,pos);
        if(d==null||!serial.equals(d.serial)||!d.enabled||d.burnt||d.energy<amount||amount<0||!d.battery()&&!d.generator())return false;
        if(d.battery())d.chargeTo(d.energy-amount);else{d.energy-=amount;d.setChanged();}return true;
    }
    public static double efficiency(long length){return RadioPhysics.powerEfficiency(length);}
    /** ITU-R P.372-14 antenna thermal+external noise floor (excludes receiver NF, which wxsat models via Friis). */
    public static double noiseFloorDbm(long hz,int bwHz){
        var p=ReceiverNoise.parts(hz,Math.max(1,bwHz),1,1.0,0,0);
        return RadioPhysics.addDbm(p.thermal(),p.external());
    }
    private WxParent(){}
}
