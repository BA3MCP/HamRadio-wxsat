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
import java.util.ArrayList;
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
    /**
     * Off-channel interfering transmitters currently on air in the parent mod, expressed as {freqHz, antennaPortDbm}
     * pairs at the wxsat antenna connector (before wxsat antenna gain and RF chain). Returns up to 8 strongest sources
     * separated from the wanted channel by at least 3 MHz.
     */
    public static double[] interferenceSources(ServerLevel world, BlockPos antPos, long rxHz){
        if(world==null)return new double[0];
        long now=world.getGameTime();
        var found=new ArrayList<double[]>();
        for(ServerPlayer p:world.players()){
            RadioServer.Session s=RadioServer.sessions.get(p.getUUID());
            if(s==null||s.txUntil<=now)continue;
            RadioServer.Endpoint tx=RadioServer.endpoint(p,s);
            if(tx==null||tx.watts()<=0)continue;
            long txHz=tx.t().txHz();
            if(Math.abs(txHz-rxHz)<3_000_000L)continue; // in-channel interference is not off-band front-end blocking
            double distM=Math.max(10.0,p.position().distanceTo(net.minecraft.world.phys.Vec3.atCenterOf(antPos))*radio.RadioCatalog.distanceScale);
            double loss=radio.RadioPhysics.freeSpace(txHz/1e6,distM);
            double wattsDbm=30.0+10.0*Math.log10(tx.watts());
            found.add(new double[]{txHz,wattsDbm-loss});
        }
        found.sort((a,b)->Double.compare(b[1],a[1]));
        int n=Math.min(8,found.size());
        double[] out=new double[n*2];
        for(int i=0;i<n;i++){out[2*i]=found.get(i)[0];out[2*i+1]=found.get(i)[1];}
        return out;
    }
    private WxParent(){}
}
