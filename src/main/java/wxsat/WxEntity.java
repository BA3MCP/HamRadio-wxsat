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
package wxsat;

import java.util.*;
import com.mojang.serialization.Codec;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.*;

public final class WxEntity extends BlockEntity {
    public static final int LEFT=0,RIGHT=1,MAIN=2,USB1=3,USB2=4;
    public record Ref(BlockPos pos, int slot, UUID serial) {
        CompoundTag tag(){var t=new CompoundTag();t.putLong("p",pos.asLong());t.putInt("i",slot);t.putString("id",serial.toString());return t;}
        static Ref read(CompoundTag t){return new Ref(BlockPos.of(t.getLongOr("p",0)),t.getIntOr("i",-1),UUID.fromString(t.getStringOr("id","")));}
    }
    public record Link(Ref peer,int port,String line,int length,int adapt) {
        CompoundTag tag(int home){var t=peer.tag();t.putInt("port",port);t.putInt("home",home);t.putString("line",line);t.putInt("len",length);t.putInt("ad",adapt);return t;}
        static Link read(CompoundTag t){return new Link(Ref.read(t),t.getIntOr("port",0),t.getStringOr("line",""),Math.clamp(t.getIntOr("len",1),1,256),Math.clamp(t.getIntOr("ad",0),0,2));}
    }
    public static final class Unit {
        public final String id; public final UUID serial;
        final Map<Integer,Link> links=new HashMap<>();
        final Map<Integer,String> adapters=new HashMap<>();
        public String feed="",polar="RHCP",status="待机";
        public boolean failed,enabled=true,autoRecord;
        public double az,el; public int target;
        public long hz=137_100_000L; public int rate=1_024_000,gain=24,setting=0,volume=60,squelch=5;
        Unit(String id){this(id,UUID.randomUUID());}
        Unit(String id,UUID serial){this.id=id;this.serial=serial;}
        public Catalog.Model model(){return Catalog.MODELS.get(id);}
        CompoundTag tag(){
            var t=new CompoundTag();t.putString("type",id);t.putString("serial",serial.toString());
            t.putBoolean("broken",failed);t.putBoolean("enabled",enabled);t.putBoolean("auto",autoRecord);t.putString("feed",feed);t.putString("polar",polar);t.putString("status",status);
            t.putDouble("az",az);t.putDouble("el",el);t.putInt("track",target);t.putLong("hz",hz);t.putInt("rate",rate);t.putInt("gain",gain);t.putInt("set",setting);t.putInt("volume",volume);t.putInt("squelch",squelch);
            for(var e:links.entrySet())t.put("wire"+e.getKey(),e.getValue().tag(e.getKey()));
            for(var e:adapters.entrySet())t.putString("adapter"+e.getKey(),e.getValue());return t;
        }
        static Unit read(CompoundTag t){
            String id=t.getStringOr("type","");if(!Catalog.MODELS.containsKey(id)||Catalog.MODELS.get(id).itemOnly())return null;
            var u=new Unit(id,UUID.fromString(t.getStringOr("serial","")));u.failed=t.getBooleanOr("broken",false);u.enabled=t.getBooleanOr("enabled",true);u.autoRecord=t.getBooleanOr("auto",false);
            u.feed=t.getStringOr("feed","");if(!Set.of("feed_septum","feed_helix").contains(u.feed))u.feed="";
            u.polar=t.getStringOr("polar","RHCP");if(!Set.of("RHCP","LHCP","LINEAR").contains(u.polar))u.polar="RHCP";
            u.status=t.getStringOr("status","待机");u.az=normalize(t.getDoubleOr("az",0));u.el=clamp(t.getDoubleOr("el",0),-10,90);u.target=t.getIntOr("track",0);
            u.hz=Math.clamp(t.getLongOr("hz",137_100_000),24_000_000,1_800_000_000);u.rate=Math.clamp(t.getIntOr("rate",1_024_000),48_000,6_000_000);
            u.gain=Math.clamp(t.getIntOr("gain",24),0,48);u.setting=Math.clamp(t.getIntOr("set",0),0,3);u.volume=Math.clamp(t.getIntOr("volume",60),0,100);u.squelch=Math.clamp(t.getIntOr("squelch",5),-15,35);
            for(int p=0;p<u.model().ports().size();p++){
                try{int i=p;t.getCompound("wire"+i).map(Link::read).filter(x->Wiring.LINES.containsKey(x.line)).ifPresent(x->u.links.put(i,x));}catch(IllegalArgumentException ignored){}
                String a=t.getStringOr("adapter"+p,"");if(Catalog.ADAPTERS.contains(a))u.adapters.put(p,a);
            }return u;
        }
    }
    public final Unit[] units=new Unit[5];
    public UUID owner;
    private BlockPos anchor;
    private UUID anchorId;
    boolean part(){return getBlockState().is(WxMod.PART);}
    public WxEntity(BlockPos p,BlockState s){super(WxMod.ENTITY,p,s);}
    static double normalize(double n){return Double.isFinite(n)?(n%360+360)%360:0;}
    static double clamp(double n,double a,double b){return Double.isFinite(n)?Math.clamp(n,a,b):0;}
    void partOf(WxEntity other){anchor=other.worldPosition.immutable();anchorId=other.units[MAIN].serial;setChanged();}
    boolean belongs(WxEntity other){return part()&&other.worldPosition.equals(anchor)&&other.units[MAIN]!=null&&other.units[MAIN].serial.equals(anchorId);}
    WxEntity root(ServerLevel l){
        if(!part())return this;if(anchor==null||!l.hasChunkAt(anchor))return null;
        if(l.getBlockEntity(anchor) instanceof WxEntity r&&belongs(r))return r;return null;
    }
    boolean access(ServerPlayer p){return !p.isSpectator()&&(owner==null||owner.equals(p.getUUID())||p.level().getServer().getPlayerList().isOp(p.nameAndId()))&&p.level().mayInteract(p,worldPosition);}
    public Direction facing(){return getBlockState().getValue(WxBlock.FACING);}
    public Ref ref(int slot){return units[slot]==null?null:new Ref(worldPosition.immutable(),slot,units[slot].serial);}
    static record At(WxEntity e,int slot,Unit u){ Ref ref(){return e.ref(slot);} }
    static At at(ServerLevel l,Ref r){
        if(r==null||r.slot<0||r.slot>USB2||!l.hasChunkAt(r.pos)||!(l.getBlockEntity(r.pos) instanceof WxEntity e)||e.isRemoved())return null;
        var u=e.units[r.slot];return u!=null&&u.serial.equals(r.serial)?new At(e,r.slot,u):null;
    }
    void sync(){setChanged();if(level instanceof ServerLevel l)l.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),Block.UPDATE_CLIENTS);}
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket(){return ClientboundBlockEntityDataPacket.create(this);}
    @Override public CompoundTag getUpdateTag(HolderLookup.Provider p){return saveWithoutMetadata(p);}
    @Override protected void loadAdditional(ValueInput i){
        super.loadAdditional(i);owner=parse(i.getStringOr("owner",""));anchor=i.getBooleanOr("marker",false)?BlockPos.of(i.getLongOr("anchor",0)):null;anchorId=parse(i.getStringOr("anchorId",""));
        for(int s=0;s<units.length;s++){try{units[s]=i.read("unit"+s,CompoundTag.CODEC).map(Unit::read).orElse(null);}catch(IllegalArgumentException e){units[s]=null;}}
    }
    static UUID parse(String uuid){try{return UUID.fromString(uuid);}catch(IllegalArgumentException e){return null;}}
    @Override protected void saveAdditional(ValueOutput o){
        super.saveAdditional(o);if(owner!=null)o.putString("owner",owner.toString());
        if(anchor!=null&&anchorId!=null){o.putBoolean("marker",true);o.putLong("anchor",anchor.asLong());o.putString("anchorId",anchorId.toString());}
        for(int i=0;i<units.length;i++)if(units[i]!=null)o.store("unit"+i,CompoundTag.CODEC,units[i].tag());
    }
    @Override public void preRemoveSideEffects(BlockPos p,BlockState s){
        super.preRemoveSideEffects(p,s);if(!(level instanceof ServerLevel l))return;
        if(part()){
            WxEntity r=root(l);if(r!=null&&l.getBlockState(r.worldPosition).getBlock() instanceof WxBlock b)b.removeArray(l,r);
            return;
        }
        if(s.getBlock() instanceof WxBlock b)b.removeMarkers(l,this);
        for(int i=0;i<units.length;i++)if(units[i]!=null){Wiring.remove(l,this,i);WxBlock.dropExtras(l,p,units[i]);if(s.is(WxMod.HALF)||i>=USB1)WxBlock.drop(l,p,units[i].id);}
    }
    static void tick(net.minecraft.world.level.Level world,BlockPos p,BlockState s,WxEntity e){
        if(!(world instanceof ServerLevel l))return;
        long t=l.getGameTime();
        if(e.part()){if(t%41==0&&e.anchor!=null&&l.hasChunkAt(e.anchor)&&e.root(l)==null)l.removeBlock(p,false);return;}
        if(t%20==0)Export.see(l,e);
        if(t%5==0)Station.move(l,e);
        if(t%40==0)Wiring.clean(l,e);
    }
}
