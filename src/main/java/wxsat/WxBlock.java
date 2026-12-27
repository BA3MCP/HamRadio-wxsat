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

import com.mojang.serialization.MapCodec;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.*;

public final class WxBlock extends BaseEntityBlock {
    public static final EnumProperty<Direction> FACING=BlockStateProperties.HORIZONTAL_FACING;
    private static final BooleanProperty SOLID_MARKER=BooleanProperty.create("post");
    private static final VoxelShape POST=Block.box(5,0,5,11,16,11);
    // Synchronous multiblock teardown only; callbacks cannot resurrect a part.
    private static final Set<WxEntity> REMOVING=Collections.newSetFromMap(new IdentityHashMap<>());
    final String kind;
    WxBlock(String n,Properties p){super(p);kind=n;registerDefaultState(stateDefinition.any().setValue(FACING,Direction.NORTH).setValue(SOLID_MARKER,false));}
    @Override protected MapCodec<? extends BaseEntityBlock> codec(){return simpleCodec(p->new WxBlock(kind,p));}
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(FACING,SOLID_MARKER);}
    @Override public BlockEntity newBlockEntity(BlockPos p,BlockState s){return new WxEntity(p,s);}
    @Override protected RenderShape getRenderShape(BlockState s){return RenderShape.INVISIBLE;}
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level l,BlockState s,BlockEntityType<T> t){return l.isClientSide()?null:createTickerHelper(t,WxMod.ENTITY,WxEntity::tick);}
    static double lateral(BlockPos p,Direction dir,Vec3 at){return lateral(dir,at.x-p.getX(),at.z-p.getZ());}
    static double lateral(Direction dir,double x,double z){return switch(dir){case EAST->z;case WEST->1-z;case SOUTH->1-x;default->x;};}
    static int side(BlockPos p,Direction f,Vec3 v){return lateral(p,f,v)<.5?WxEntity.LEFT:WxEntity.RIGHT;}
    static VoxelShape half(Direction f,int i,double h){
        boolean low=i==0;if(f==Direction.SOUTH||f==Direction.WEST)low=!low;
        return f.getAxis()==Direction.Axis.X?Block.box(2,0,low?0:8,14,h,low?8:16):Block.box(low?0:8,0,2,low?8:16,h,14);
    }
    static double compactHeight(String id){return switch(id){case "sdr_node"->7;case "sdr_dongle"->3;case "inline_att","inline_dcblock"->5.1;case "coax_switch"->7.3;default->6.25;};}
    @Override protected VoxelShape getShape(BlockState s,BlockGetter l,BlockPos p,CollisionContext c){
        if(this==WxMod.PART)return s.getValue(SOLID_MARKER)?POST:Block.box(0,0,0,16,16,16);
        if(this==WxMod.HALF){
            if(!(l.getBlockEntity(p) instanceof WxEntity e))return Shapes.empty();var f=s.getValue(FACING);var shape=Shapes.empty();
            for(int i=0;i<2;i++)if(e.units[i]!=null)shape=Shapes.or(shape,half(f,i,compactHeight(e.units[i].id)));return shape;
        }
        return switch(kind){case "station_pc"->Block.box(1,0,1,15,14,15);case "speaker"->Block.box(4,0,4,12,14,12);case "mast","ground_rod"->POST;case "rotator","tripod"->Block.box(2,0,2,14,12,14);case "usb_hub","lightning_arrestor"->Block.box(2,0,2,14,5,14);case "mast_bracket","sbc","mast_box"->Block.box(2,0,2,14,12,14);default->POST;};
    }
    @Override protected VoxelShape getCollisionShape(BlockState s,BlockGetter l,BlockPos p,CollisionContext c){return this==WxMod.PART&&!s.getValue(SOLID_MARKER)?Shapes.empty():getShape(s,l,p,c);}
    static List<BlockPos> footprint(BlockPos p,Direction f,Catalog.Model m){
        if(m==null||!m.antenna())return List.of();List<BlockPos> cells=new ArrayList<>();var right=f.getClockWise();
        for(int y=0;y<m.height();y++)for(int x=-(m.width()-1)/2;x<=m.width()/2;x++)for(int z=-(m.depth()-1)/2;z<=m.depth()/2;z++){
            if(x==0&&z==0&&y==0)continue;cells.add(p.relative(right,x).relative(f,z).above(y));
        }return cells;
    }
    @Override public BlockState getStateForPlacement(BlockPlaceContext c){
        var f=c.getHorizontalDirection().getOpposite();var l=c.getLevel();var p=c.getClickedPos();var player=c.getPlayer();
        for(var q:footprint(p,f,Catalog.MODELS.get(kind)))if(!l.isInWorldBounds(q)||!l.hasChunkAt(q)||!l.getBlockState(q).isAir()||player!=null&&!l.mayInteract(player,q)){
            if(player instanceof ServerPlayer sp)msg(sp,"无法架设：占地受阻或未加载 "+q.toShortString());return null;
        }
        return defaultBlockState().setValue(FACING,f);
    }
    static double bearing(Direction f){return switch(f){case EAST->90;case SOUTH->180;case WEST->270;default->0;};}
    @Override public void setPlacedBy(Level level,BlockPos p,BlockState s,LivingEntity who,ItemStack stack){
        if(!(level instanceof ServerLevel l)||!(l.getBlockEntity(p) instanceof WxEntity e)||!Catalog.MODELS.containsKey(kind))return;
        var u=e.units[WxEntity.MAIN]=new WxEntity.Unit(kind);u.az=bearing(e.facing());u.el=0;if(who instanceof Player pl)e.owner=pl.getUUID();
        for(var q:footprint(p,e.facing(),u.model())){
            l.setBlock(q,WxMod.PART.defaultBlockState().setValue(FACING,e.facing()).setValue(SOLID_MARKER,q.getX()==p.getX()&&q.getZ()==p.getZ()),Block.UPDATE_ALL);
            if(l.getBlockEntity(q) instanceof WxEntity part)part.partOf(e);
        }e.sync();
    }
    void removeArray(ServerLevel l,WxEntity e){
        if(!REMOVING.add(e))return;try{l.destroyBlock(e.getBlockPos(),true,null,512);}finally{REMOVING.remove(e);}
    }
    void removeMarkers(ServerLevel l,WxEntity e){
        boolean added=REMOVING.add(e);try{
            if(e.units[WxEntity.MAIN]!=null)for(var q:footprint(e.getBlockPos(),e.facing(),e.units[WxEntity.MAIN].model()))if(l.hasChunkAt(q)&&l.getBlockEntity(q) instanceof WxEntity mark&&mark.belongs(e))l.removeBlock(q,false);
        }finally{if(added)REMOVING.remove(e);}
    }
    static boolean breakOne(Level world,Player player,BlockPos pos,BlockState state,BlockEntity entity){
        if(!(world instanceof ServerLevel l)||!(player instanceof ServerPlayer p)||!(entity instanceof WxEntity e))return true;
        if(!(state.getBlock() instanceof WxBlock))return true;
        WxEntity owner=e.root(l);if(owner!=null&&!owner.access(p))return false;
        if(!state.is(WxMod.HALF)||e.units[0]==null||e.units[1]==null)return true;
        Vec3 eyes=p.getEyePosition(),end=eyes.add(p.getViewVector(1).scale(p.blockInteractionRange()+.2));
        var hit=l.clip(new ClipContext(eyes,end,ClipContext.Block.OUTLINE,ClipContext.Fluid.NONE,p));
        if(!hit.getBlockPos().equals(pos))return false;
        int index=side(pos,e.facing(),hit.getLocation());var u=e.units[index];if(u==null)return false;
        Wiring.remove(l,e,index);e.units[index]=null;if(!p.hasInfiniteMaterials()){dropExtras(l,pos,u);drop(l,pos,u.id);}e.sync();return false;
    }
    static void drop(ServerLevel l,BlockPos p,String id){var item=WxMod.ITEMS.get(id);if(item!=null)Block.popResource(l,p,new ItemStack(item));}
    static void dropExtras(ServerLevel l,BlockPos p,WxEntity.Unit u){drop(l,p,u.feed);for(var a:u.adapters.values())drop(l,p,a);}
    public static WxEntity root(ServerLevel l,BlockPos p){return l.hasChunkAt(p)&&l.getBlockEntity(p) instanceof WxEntity e?e.root(l):null;}
    static int slot(WxEntity e,BlockHitResult hit,boolean ports){
        int side=side(e.getBlockPos(),e.facing(),hit.getLocation());
        if(e.getBlockState().is(WxMod.HALF))return side;
        if(ports&&e.getBlockState().is(WxMod.BLOCKS.get("station_pc"))&&hit.getLocation().y-e.getBlockPos().getY()>=.79&&e.units[side+WxEntity.USB1]!=null)return side+WxEntity.USB1;
        return WxEntity.MAIN;
    }
    static void msg(ServerPlayer p,String s){p.sendOverlayMessage(Component.literal(s));}
    static boolean authorized(ServerPlayer p,WxEntity e){if(e!=null&&e.access(p))return true;msg(p,"该设备不可操作。");return false;}
    static InteractionResult compact(UseOnContext c,String id){
        if(c.getLevel().isClientSide())return InteractionResult.SUCCESS;
        if(!(c.getLevel() instanceof ServerLevel l)||!(c.getPlayer() instanceof ServerPlayer p)||p.isSpectator())return InteractionResult.FAIL;
        BlockPos pos=c.getClickedPos();var hit=c.getClickLocation();ItemStack item=c.getItemInHand();
        if(id.equals("sdr_dongle")&&l.getBlockState(pos).is(WxMod.BLOCKS.get("station_pc"))&&l.getBlockEntity(pos) instanceof WxEntity pc){
            if(!authorized(p,pc))return InteractionResult.FAIL;int i=side(pos,pc.facing(),hit)+WxEntity.USB1;var u=pc.units[WxEntity.MAIN];
            if(u==null||pc.units[i]!=null||u.links.containsKey(i-WxEntity.USB1)){msg(p,"这个 USB 插槽已占用。");return InteractionResult.FAIL;}
            pc.units[i]=new WxEntity.Unit(id);pc.sync();if(!p.hasInfiniteMaterials())item.shrink(1);msg(p,"SDR 棒已插入 USB-"+(i-WxEntity.USB1+1));return InteractionResult.SUCCESS;
        }
        WxEntity e;
        if(l.getBlockState(pos).is(WxMod.HALF)&&l.getBlockEntity(pos) instanceof WxEntity found){e=found;if(!authorized(p,e))return InteractionResult.FAIL;}
        else{
            var bp=new BlockPlaceContext(c);pos=bp.getClickedPos();Direction face=bp.getHorizontalDirection().getOpposite();
            if(!l.isInWorldBounds(pos)||!l.hasChunkAt(pos)||!l.mayInteract(p,pos))return InteractionResult.FAIL;
            if(l.getBlockState(pos).is(WxMod.HALF)&&l.getBlockEntity(pos) instanceof WxEntity found){
                e=found;if(!authorized(p,e))return InteractionResult.FAIL;
            }else{
                if(!l.getBlockState(pos).canBeReplaced(bp))return InteractionResult.FAIL;
                int i=side(pos,face,hit);if(!l.isUnobstructed(null,half(face,i,compactHeight(id)).move(pos.getX(),pos.getY(),pos.getZ())))return InteractionResult.FAIL;
                if(!l.setBlock(pos,WxMod.HALF.defaultBlockState().setValue(FACING,face),Block.UPDATE_ALL)||!(l.getBlockEntity(pos) instanceof WxEntity placed))return InteractionResult.FAIL;
                e=placed;e.owner=p.getUUID();
            }
        }
        int i=side(pos,e.facing(),hit);
        if(e.units[i]!=null){msg(p,"这个半格已占用；请瞄准另半格。");return InteractionResult.FAIL;}
        if(!l.isUnobstructed(null,half(e.facing(),i,compactHeight(id)).move(pos.getX(),pos.getY(),pos.getZ())))return InteractionResult.FAIL;
        e.units[i]=new WxEntity.Unit(id);e.sync();if(!p.hasInfiniteMaterials())item.shrink(1);msg(p,i==0?"已放置于左半格。":"已放置于右半格。" );return InteractionResult.SUCCESS;
    }
    static InteractionResult accessory(UseOnContext c,String id){
        if(c.getLevel().isClientSide())return InteractionResult.SUCCESS;
        if(!(c.getLevel() instanceof ServerLevel l)||!(c.getPlayer() instanceof ServerPlayer p))return InteractionResult.FAIL;
        var e=root(l,c.getClickedPos());if(!authorized(p,e))return InteractionResult.FAIL;
        int i=slot(e,new BlockHitResult(c.getClickLocation(),c.getClickedFace(),c.getClickedPos(),false),true);var u=e.units[i];if(u==null)return InteractionResult.FAIL;
        if(id.startsWith("feed_")){
            if(!u.model().feeder()||!u.feed.isEmpty()){msg(p,"只可装在空置的抛物面馈源位。");return InteractionResult.FAIL;}
            u.feed=id;
        }else{
            int next=-1;for(int k=0;k<u.model().ports().size();k++)if(Wiring.plug(id,u.model().ports().get(k).plug())!=null&&!u.links.containsKey(k)&&!u.adapters.containsKey(k)){next=k;break;}
            if(next<0){msg(p,"没有适用的空闲同轴口。");return InteractionResult.FAIL;}u.adapters.put(next,id);msg(p,"已装至 "+u.model().ports().get(next).label());
        }
        if(!p.hasInfiniteMaterials())c.getItemInHand().shrink(1);e.sync();return InteractionResult.SUCCESS;
    }
    @Override protected InteractionResult useItemOn(ItemStack it,BlockState s,Level l,BlockPos p,Player player,InteractionHand h,BlockHitResult r){
        if(it.getItem() instanceof WxMod.Gear||radio.WxParent.reelType(it)>0)return InteractionResult.PASS;
        if(player.isShiftKeyDown()&&it.is(Items.IRON_INGOT)&&player instanceof ServerPlayer sp){var e=root(sp.level(),p);if(e!=null&&e.access(sp)){
            var u=e.units[slot(e,r,true)];if(u!=null&&u.failed){u.failed=false;if(!sp.hasInfiniteMaterials())it.shrink(1);e.sync();msg(sp,"已修复，保留接线。");return InteractionResult.SUCCESS;}
        }}return InteractionResult.TRY_WITH_EMPTY_HAND;
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level l,BlockPos p,Player player,BlockHitResult r){
        if(player instanceof ServerPlayer sp){
            var e=root(sp.level(),p);if(!authorized(sp,e))return InteractionResult.FAIL;int i=slot(e,r,true);var u=e.units[i];
            if(sp.isShiftKeyDown()&&sp.getMainHandItem().isEmpty()){
                if(u!=null&&(i!=WxEntity.MAIN)){Wiring.remove(sp.level(),e,i);dropExtras(sp.level(),p,u);sp.getInventory().placeItemBackInInventory(new ItemStack(WxMod.ITEMS.get(u.id)));e.units[i]=null;
                    if(e.getBlockState().is(WxMod.HALF)&&e.units[0]==null&&e.units[1]==null)sp.level().removeBlock(e.getBlockPos(),false);else e.sync();msg(sp,"设备已单独拆下，线材不退还。");return InteractionResult.SUCCESS;}
                if(u!=null&&!u.feed.isEmpty()){sp.getInventory().placeItemBackInInventory(new ItemStack(WxMod.ITEMS.get(u.feed)));u.feed="";e.sync();return InteractionResult.SUCCESS;}
            }
            if(e.units[WxEntity.MAIN]!=null&&e.units[WxEntity.MAIN].id.equals("station_pc"))Station.open(sp,e,WxEntity.MAIN);else if(u!=null)Station.open(sp,e,i);else msg(sp,"此半格没有设备。");
        }return InteractionResult.SUCCESS;
    }
}
