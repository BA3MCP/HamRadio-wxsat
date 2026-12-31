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
import java.util.function.Consumer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.*;
import net.minecraft.core.registries.*;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.*;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.PushReaction;

public final class WxMod implements ModInitializer {
    public static final String ID="hamradio_wxsat";
    public static final Map<String,Item> ITEMS=new LinkedHashMap<>();
    public static final Map<String,WxBlock> BLOCKS=new LinkedHashMap<>();
    public static WxBlock HALF, PART;
    public static BlockEntityType<WxEntity> ENTITY;
    public static Identifier id(String s){return Identifier.fromNamespaceAndPath(ID,s);}
    static WxBlock block(String n){return Registry.register(BuiltInRegistries.BLOCK,id(n),new WxBlock(n,
        BlockBehaviour.Properties.of().strength(1.35f,4).noOcclusion().dynamicShape().pushReaction(PushReaction.BLOCK).setId(ResourceKey.create(Registries.BLOCK,id(n)))));}
    @Override public void onInitialize(){
        HALF=block("compact_mount");PART=block("antenna_part");
        for(var m:Catalog.MODELS.values()){
            var p=new Item.Properties().setId(ResourceKey.create(Registries.ITEM,id(m.id())));
            if(m.id().equals("hardline_reel")||m.id().equals("headphones"))p.stacksTo(1);
            if(!m.itemOnly()&&!m.compact())BLOCKS.put(m.id(),block(m.id()));
            Item item=m.itemOnly()||m.compact()?new Gear(m,p):new PlacedGear(m,BLOCKS.get(m.id()),p.useBlockDescriptionPrefix());
            ITEMS.put(m.id(),Registry.register(BuiltInRegistries.ITEM,id(m.id()),item));
        }
        var all=new HashSet<Block>(BLOCKS.values());all.add(HALF);all.add(PART);
        ENTITY=Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE,id("equipment"),new BlockEntityType<>(WxEntity::new,all));
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB,id("equipment"),FabricCreativeModeTab.builder().title(Component.translatable("itemGroup.hamradio_wxsat.equipment"))
            .icon(()->new ItemStack(ITEMS.get("station_pc"))).displayItems((p,o)->ITEMS.values().forEach(o::accept)).build());
        Protocol.register();
        PlayerBlockBreakEvents.BEFORE.register(WxBlock::breakOne);
        ServerLifecycleEvents.SERVER_STARTED.register(Station::start);
        ServerLifecycleEvents.SERVER_STOPPING.register(Station::stop);
        ServerTickEvents.END_SERVER_TICK.register(Station::tick);
        ServerTickEvents.END_SERVER_TICK.register(Export::tick);
        ServerPlayConnectionEvents.DISCONNECT.register((handler,server)->{Wiring.cancel(handler.player);Wiring.forget(handler.player.getUUID());Station.close(handler.player);});
    }
    static void tip(Catalog.Model m,ItemStack stack,Consumer<Component> out){
        if(!m.ports().isEmpty())out.accept(Component.literal(String.join(" · ",m.ports().stream().map(p->p.label()+" ["+p.plug()+"]").toList())));
        if(m.watts()>0)out.accept(Component.literal(m.watts()+" W"));
        if(m.antenna())out.accept(Component.literal(m.lowMHz()+"–"+m.highMHz()+" MHz · "+m.polar()+" · "+m.width()+"×"+m.depth()+"×"+m.height()));
        if(m.compact())out.accept(Component.translatable("tip.hamradio_wxsat.compact"));
        if(m.id().equals("hardline_reel"))out.accept(Component.translatable("tip.hamradio_wxsat.metres",Wiring.hardline(stack)));
    }
    static final class Gear extends Item {
        final Catalog.Model model;
        Gear(Catalog.Model m,Properties p){super(p);model=m;}
        @Override public InteractionResult useOn(UseOnContext c){
            if(model.compact())return WxBlock.compact(c,model.id());
            if(Catalog.CABLES.contains(model.id()))return Wiring.item(c,model.id());
            if(Catalog.ADAPTERS.contains(model.id())||model.id().startsWith("feed_"))return WxBlock.accessory(c,model.id());
            return InteractionResult.PASS;
        }
        @Override public void appendHoverText(ItemStack s,TooltipContext t,TooltipDisplay d,Consumer<Component> out,TooltipFlag f){tip(model,s,out);}
    }
    static final class PlacedGear extends BlockItem {
        final Catalog.Model model;
        PlacedGear(Catalog.Model m,Block b,Properties p){super(b,p);model=m;}
        @Override public void appendHoverText(ItemStack s,TooltipContext t,TooltipDisplay d,Consumer<Component> out,TooltipFlag f){tip(model,s,out);}
    }
}
