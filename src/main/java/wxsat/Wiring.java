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

import java.math.BigInteger;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.BlockHitResult;
import radio.WxParent;
import static wxsat.Catalog.*;
import static wxsat.WxEntity.*;

public final class Wiring {
    record Line(Medium medium){}
    static final Map<String,Line> LINES=Map.of("coax",new Line(Medium.RF),"coax_lowloss",new Line(Medium.RF),"hardline_reel",new Line(Medium.RF),"power",new Line(Medium.DC),"usb_cable",new Line(Medium.USB),"lan_cable",new Line(Medium.LAN),"audio_cable",new Line(Medium.AUDIO),"ground_wire",new Line(Medium.EARTH));
    private static final Set<UUID> LOW_LOSS=new HashSet<>();
    static void forget(UUID id){LOW_LOSS.remove(id);}
    static boolean toggleLowLoss(ServerPlayer p){if(LOW_LOSS.remove(p.getUUID()))return false;LOW_LOSS.add(p.getUUID());return true;}
    record End(Ref ref,int port,Port type){}
    record Draft(ServerLevel level,End end,String line,ItemStack stack,long until){}
    record Choice(Ref ref,int port,long until){}
    private static final Map<UUID,Draft> DRAFTS=new HashMap<>();
    private static final Map<UUID,Choice> PORTS=new HashMap<>();
    static void cancel(ServerPlayer p){DRAFTS.remove(p.getUUID());PORTS.remove(p.getUUID());}
    public static void clear(){DRAFTS.clear();PORTS.clear();}
    static void select(ServerPlayer p,At at,int port){if(port>=0&&port<at.u().model().ports().size()){PORTS.put(p.getUUID(),new Choice(at.ref(),port,p.level().getGameTime()+2400));WxBlock.msg(p,"已选端口："+at.u().model().ports().get(port).label());}}
    public static boolean intercept(ServerPlayer p,UseOnContext c){
        int k=WxParent.reelType(c.getItemInHand());if(k==0)return false;
        var l=p.level();var e=WxBlock.root(l,c.getClickedPos());var draft=DRAFTS.get(p.getUUID());
        if(e==null&&draft==null)return false;
        if(e!=null&&draft==null&&WxParent.hasDraft(p)){WxParent.cancel(p);if(k==2){WxBlock.msg(p,"请从附属设备的 DC 端开始，再右键 HamRadio 电池；原线轴选择已清除。");return true;}}
        click(p,c,k==1?(LOW_LOSS.contains(p.getUUID())?"coax_lowloss":"coax"):"power");return true;
    }
    /** Air-click handler on parent cable reel: cancels active draft, otherwise sneak-click toggles low-loss coax grade. */
    public static void reelAirUse(ServerPlayer p){
        if(DRAFTS.remove(p.getUUID())!=null){PORTS.remove(p.getUUID());WxBlock.msg(p,"已取消当前牵线选择。");return;}
        if(WxParent.reelType(p.getMainHandItem())==1||WxParent.reelType(p.getOffhandItem())==1){
            boolean on=toggleLowLoss(p);
            WxBlock.msg(p,on?"低损同轴模式：开（下次用同轴线轴布 N 口低损线，损耗显著更低；再次潜行右键空气切回普通软同轴）":"低损同轴模式：关（已切回普通软同轴跳线）");
        }
    }
    public static boolean cancelReel(ServerPlayer p){return DRAFTS.remove(p.getUUID())!=null;}
    static InteractionResult item(UseOnContext c,String line){if(c.getPlayer() instanceof ServerPlayer p)click(p,c,line);return InteractionResult.SUCCESS;}
    static int hardline(ItemStack s){return Math.max(0,s.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).copyTag().getIntOr("wxsat_metres",32));}
    static String plug(String adapter,String p){return switch(adapter){case "sma_n_adapter"->p.equals("SMA")?"N":null;case "n_sma_adapter"->p.equals("N")?"SMA":null;case "sma_bnc_adapter"->p.equals("SMA")?"BNC":null;default->null;};}
    static Port port(At a,int i){
        Port p=a.u().model().ports().get(i);String plug=plug(a.u().adapters.getOrDefault(i,""),p.plug());return plug==null?p:new Port(p.label(),p.medium(),plug,p.role());
    }
    private static boolean usable(ServerPlayer p,At a){return a!=null&&a.e().access(p)&&!a.u().failed;}
    private static End choose(ServerPlayer p,WxEntity e,int slot,Medium m,End start,boolean detach,boolean back){
        if(e==null||slot<0||e.units[slot]==null)return null;
        var a=new At(e,slot,e.units[slot]);if(!usable(p,a))return null;
        var u=a.u();var ps=u.model().ports();var choice=PORTS.get(p.getUUID());
        if(choice!=null&&choice.ref.equals(a.ref())&&choice.until>=p.level().getGameTime()){
            int j=choice.port;if(j<ps.size())return new End(a.ref(),j,port(a,j));
        }
        int best=-1, score=-10000;
        for(int i=0;i<ps.size();i++){
            Port q=port(a,i);if(q.medium()!=m)continue;
            Link lk=u.links.get(i);if(detach&&(lk==null||start!=null&&!lk.peer().equals(start.ref)))continue;
            if(!detach&&lk!=null)continue;
            if(u.id.equals("station_pc")&&m==Medium.USB&&i<2&&e.units[USB1+i]!=null)continue;
            int value=(start!=null&&compatible(start.type,q,null)?14:0)+(q.role()==(back?Role.OUT:Role.IN)?4:0);
            if(value>score){best=i;score=value;}
        }return best<0?null:new End(a.ref(),best,port(a,best));
    }
    static boolean compatible(Port a,Port b,String line){
        if(a.medium()!=b.medium())return false;
        if(a.role()!=Role.BOTH&&b.role()!=Role.BOTH&&a.role()==b.role()&&a.medium()!=Medium.RF)return false;
        if(a.medium()!=Medium.RF)return true;
        if("hardline_reel".equals(line))return a.plug().equals("N")&&b.plug().equals("N");
        if("coax_lowloss".equals(line))return a.plug().equals("N")&&b.plug().equals("N");
        // Soft jumpers use identical ends; an SMA, BNC or N adapter changes the exposed type.
        return a.plug().equals(b.plug());
    }
    static String plan(Port a,Port b,String line,int len,boolean occupied,boolean loops,boolean support){
        Line spec=LINES.get(line);if(spec==null||a.medium()!=spec.medium||b.medium()!=spec.medium)return "介质不匹配";
        if(occupied)return "端口已占用";if(!compatible(a,b,line))return "端口类型不匹配";
        if(loops)return "会形成环路";
        if(line.equals("hardline_reel")&&!support)return "馈管须直走，每 8 格以内要有支架";
        return "";
    }
    static void click(ServerPlayer p,UseOnContext ctx,String line){
        if(p.isSpectator())return;var spec=LINES.get(line);if(spec==null)return;var l=p.level();var pos=ctx.getClickedPos();var id=p.getUUID();
        if(!l.mayInteract(p,pos))return;
        var e=WxBlock.root(l,pos);var draft=DRAFTS.get(id);
        if(draft!=null&&(draft.level!=l||!draft.line.equals(line)||draft.stack!=ctx.getItemInHand()||draft.until<l.getGameTime())){DRAFTS.remove(id);draft=null;}
        End selected=null;
        boolean detach=p.isShiftKeyDown();
        if(e!=null){
            if(!WxBlock.authorized(p,e))return;
            int slot=WxBlock.slot(e,new BlockHitResult(ctx.getClickLocation(),ctx.getClickedFace(),pos,false),true);
            selected=choose(p,e,slot,spec.medium,draft==null?null:draft.end,detach,ctx.getClickedFace()==e.facing().getOpposite());
        }else if(spec.medium==Medium.DC){
            var parent=WxParent.source(l,pos,p);
            if(parent!=null)selected=new End(new Ref(WxParent.powerRoot(l,pos),-1,parent.serial()),0,new Port("HamRadio DC OUT",Medium.DC,"DC",Role.OUT));
        }
        if(selected==null){WxBlock.msg(p,detach?"此侧无可拆线。":"没有对应的空闲端口；未扣料。");return;}
        if(detach){
            End target=selected;if(target.ref.slot()<0&&draft!=null)target=draft.end;
            At a=at(l,target.ref);if(!usable(p,a)||!a.u().links.containsKey(target.port)){WxBlock.msg(p,"此端口没有线。");return;}
            Link lk=a.u().links.get(target.port);if(!lk.line().equals(line)){WxBlock.msg(p,"线材类型与已连线路不一致。");return;}
            unlink(l,a,target.port);DRAFTS.remove(id);PORTS.remove(id);WxBlock.msg(p,"已断开，不退线材。");return;
        }
        if(draft==null){
            if(selected.ref.slot()<0&&WxBlock.root(l,pos)==null&&WxParent.hasDraft(p)){WxBlock.msg(p,"请先完成或清除原线轴选择。");return;}
            DRAFTS.put(id,new Draft(l,selected,line,ctx.getItemInHand(),l.getGameTime()+2400));PORTS.remove(id);WxBlock.msg(p,"已选 "+selected.type.label()+"，右键另一个端口连接。");return;
        }
        End first=draft.end;At a=at(l,first.ref),b=at(l,selected.ref);
        if(!(first.ref.slot()<0?validParent(l,first,p):usable(p,a))||!(selected.ref.slot()<0?validParent(l,selected,p):usable(p,b))){DRAFTS.remove(id);WxBlock.msg(p,"起点或终点已变化；未扣料。");return;}
        if(a==null&&b==null){WxBlock.msg(p,"此附属连接至少需要一端为气象站设备。");return;}
        int len=(int)Math.max(1,Math.ceil(Math.sqrt(first.ref.pos().distSqr(selected.ref.pos()))));
        var medium=spec.medium;boolean loop=first.ref.equals(selected.ref)||(a!=null&&b!=null&&(medium==Medium.RF?reachable(l,a.ref(),b.ref(),Set.of(Medium.RF)):medium==Medium.USB||medium==Medium.LAN?reachable(l,a.ref(),b.ref(),Set.of(Medium.USB,Medium.LAN)):false));
        String fail=plan(first.type,selected.type,line,len,(a!=null&&a.u().links.containsKey(first.port))||(b!=null&&b.u().links.containsKey(selected.port)),loop,!line.equals("hardline_reel")||support(l,first.ref.pos(),selected.ref.pos()));
        long cost=spec.medium==Medium.DC?WxParent.metres(first.ref.pos(),selected.ref.pos()):len;
        ItemStack stack=ctx.getItemInHand();BigInteger remain=BigInteger.ZERO;
        if(fail.isEmpty()&&!p.hasInfiniteMaterials()){
            if(line.equals("power")||line.equals("coax")||line.equals("coax_lowloss")){remain=WxParent.length(stack).subtract(BigInteger.valueOf(cost));if(remain.signum()<0)fail="线轴余量不足，需要 "+cost+" 米";}
            else if(line.equals("hardline_reel")&&hardline(stack)<len)fail="馈管余量不足，需要 "+len+" 格";
        }
        if(!fail.isEmpty()){WxBlock.msg(p,fail+"；未扣料。");return;}
        int adapt=(a!=null&&a.u().adapters.containsKey(first.port)?1:0)+(b!=null&&b.u().adapters.containsKey(selected.port)?1:0);
        if(a!=null){a.u().links.put(first.port,new Link(selected.ref,selected.port,line,len,adapt));a.e().sync();}
        if(b!=null){b.u().links.put(selected.port,new Link(first.ref,first.port,line,len,adapt));b.e().sync();}
        if(!p.hasInfiniteMaterials()){
            if(line.equals("power")||line.equals("coax")||line.equals("coax_lowloss")){if(remain.signum()==0)stack.shrink(1);else WxParent.length(stack,remain);}
            else if(line.equals("hardline_reel")){int left=hardline(stack)-len;if(left==0)stack.shrink(1);else CustomData.update(DataComponents.CUSTOM_DATA,stack,t->t.putInt("wxsat_metres",left));}
            else stack.shrink(1);
        }
        DRAFTS.remove(id);PORTS.remove(id);WxBlock.msg(p,"已连接 "+first.type.label()+" ↔ "+selected.type.label()+"（"+len+" 格）");
    }
    static boolean support(ServerLevel l,BlockPos a,BlockPos b){
        int dx=b.getX()-a.getX(),dy=b.getY()-a.getY(),dz=b.getZ()-a.getZ();if((dx!=0?1:0)+(dy!=0?1:0)+(dz!=0?1:0)>1)return false;
        int length=Math.abs(dx)+Math.abs(dy)+Math.abs(dz),last=0;
        for(int i=1;i<length;i++){
            var q=a.offset(Integer.signum(dx)*i,Integer.signum(dy)*i,Integer.signum(dz)*i);
            if(!l.hasChunkAt(q)||i-last>8)return false;
            if(l.getBlockState(q).is(WxMod.BLOCKS.get("mast_bracket"))||l.getBlockState(q.below()).is(WxMod.BLOCKS.get("mast_bracket")))last=i;
        }return length-last<=8;
    }
    private static boolean validParent(ServerLevel l,End e,ServerPlayer p){var s=WxParent.source(l,e.ref.pos(),p);return s!=null&&s.serial().equals(e.ref.serial());}
    static At peer(ServerLevel l,At from,int port){
        var link=from.u().links.get(port);if(link==null)return null;At other=at(l,link.peer());if(other==null)return null;
        Link reciprocal=other.u().links.get(link.port());return reciprocal!=null&&reciprocal.peer().equals(from.ref())&&reciprocal.port()==port?other:null;
    }
    private static boolean reachable(ServerLevel l,Ref a,Ref b,Set<Medium> modes){
        Deque<Ref> queue=new ArrayDeque<>();var seen=new HashSet<Ref>();queue.add(a);
        while(!queue.isEmpty()){
            Ref next=queue.remove();if(next.equals(b))return true;if(!seen.add(next))continue;if(seen.size()>128)return true;
            At at=at(l,next);if(at==null)continue;for(var e:at.u().links.entrySet()){if(modes.contains(LINES.get(e.getValue().line()).medium)&&peer(l,at,e.getKey())!=null)queue.add(e.getValue().peer());}
        }return false;
    }
    static void unlink(ServerLevel l,At a,int port){
        At b=peer(l,a,port);Link lk=a.u().links.remove(port);if(b!=null){b.u().links.remove(lk.port());b.e().sync();}a.e().sync();
    }
    static void remove(ServerLevel l,WxEntity e,int slot){var u=e.units[slot];if(u!=null){var a=new At(e,slot,u);for(int p:List.copyOf(u.links.keySet()))unlink(l,a,p);}}
    static void clean(ServerLevel l,WxEntity e){
        boolean any=false;
        for(int i=0;i<e.units.length;i++)if(e.units[i]!=null){var a=new At(e,i,e.units[i]);
            any|=a.u().links.entrySet().removeIf(q->{var b=q.getValue().peer();if(!l.hasChunkAt(b.pos()))return false;
                if(b.slot()<0){var src=WxParent.source(l,b.pos(),null);return src==null||!src.serial().equals(b.serial());}
                return peer(l,a,q.getKey())==null;
            });
        }if(any)e.sync();
    }
    static double loss(Link x,double mhz){
        double perM=x.line().equals("hardline_reel")?(mhz<250?.02:.08):x.line().equals("coax_lowloss")?(mhz<250?.075:.24):(mhz<250?.20:.85);
        return x.length()*perM+x.adapt()*(mhz<300?.08:.18);
    }
    /** 数字链路超出规范长度的等效代价：USB 的 IQ 抖动按噪声计，网线只有很轻的码率代价。 */
    static double digital(Link x){
        if(x.line().equals("usb_cable"))return Math.max(0,x.length()-5)*.35;
        if(x.line().equals("lan_cable"))return Math.max(0,x.length()-100)*.05;
        return 0;
    }
    record Supply(BlockPos pos,UUID id){}
    static final class Budget {
        final Map<Supply,Long> amounts=new LinkedHashMap<>();String problem="";
        boolean add(ServerLevel l,At a,double watts){
            if(watts<=0)return true;
            var ps=a.u().model().ports();for(int i=0;i<ps.size();i++)if(ps.get(i).medium()==Medium.DC){
                Link lk=a.u().links.get(i);if(lk==null||lk.peer().slot()!=-1)break;
                var src=WxParent.source(l,lk.peer().pos(),null);if(src==null||!src.serial().equals(lk.peer().serial()))break;
                long draw=(long)Math.ceil(watts/Math.max(.01,WxParent.efficiency(WxParent.metres(a.ref().pos(),lk.peer().pos()))));
                var key=new Supply(lk.peer().pos(),src.serial());long due=draw+amounts.getOrDefault(key,0L);
                if(src.stock()>=due){amounts.put(key,due);return true;}break;
            }
            problem="无供电或电量不足："+a.u().model().zh();return false;
        }
        boolean commit(ServerLevel l){
            for(var e:amounts.entrySet()){var k=e.getKey();var src=WxParent.source(l,k.pos,null);if(src==null||!k.id.equals(src.serial())||src.stock()<e.getValue())return false;}
            // All the referenced batteries were validated on this same server thread.
            for(var e:amounts.entrySet())if(!WxParent.take(l,e.getKey().pos,e.getKey().id,e.getValue()))return false;return true;
        }
    }
    private Wiring(){}
}
