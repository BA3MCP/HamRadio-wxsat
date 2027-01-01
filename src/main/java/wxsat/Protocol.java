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

import com.google.gson.Gson;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;

public final class Protocol {
    public static final Gson JSON=new Gson();
    public record Command(String op,String arg) implements CustomPacketPayload {
        public static final Type<Command> TYPE=new Type<>(WxMod.id("command"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Command> CODEC=StreamCodec.of((b,x)->{b.writeUtf(x.op,24);b.writeUtf(x.arg,96);},b->new Command(b.readUtf(24),b.readUtf(96)));
        @Override public Type<Command> type(){return TYPE;}
    }
    public record State(String op,String json) implements CustomPacketPayload {
        public static final Type<State> TYPE=new Type<>(WxMod.id("state"));
        public static final StreamCodec<RegistryFriendlyByteBuf,State> CODEC=StreamCodec.of((b,x)->{b.writeUtf(x.op,24);b.writeUtf(x.json,32_000);},b->new State(b.readUtf(24),b.readUtf(32_000)));
        @Override public Type<State> type(){return TYPE;}
    }
    /** Binary image chunk packet: bypasses the 32,000-character UTF JSON cap. */
    public record ImageChunk(String transfer,String meta,int part,int total,byte[] data) implements CustomPacketPayload {
        public static final Type<ImageChunk> TYPE=new Type<>(WxMod.id("image_chunk"));
        public static final StreamCodec<RegistryFriendlyByteBuf,ImageChunk> CODEC=StreamCodec.of(
            (b,x)->{b.writeUtf(x.transfer,48);b.writeUtf(x.meta,ImageTransfer.MAX_META_CHARS);b.writeVarInt(x.part);b.writeVarInt(x.total);b.writeByteArray(x.data);},
            b->new ImageChunk(b.readUtf(48),b.readUtf(ImageTransfer.MAX_META_CHARS),b.readVarInt(),b.readVarInt(),b.readByteArray(ImageTransfer.CHUNK_BYTES)));
        @Override public Type<ImageChunk> type(){return TYPE;}
    }
    public record Audio(byte[] sample,int percent) implements CustomPacketPayload {
        public static final Type<Audio> TYPE=new Type<>(WxMod.id("monitor"));
        public static final StreamCodec<RegistryFriendlyByteBuf,Audio> CODEC=StreamCodec.of((b,x)->{b.writeByteArray(x.sample);b.writeVarInt(x.percent);},b->new Audio(b.readByteArray(4800),b.readVarInt()));
        @Override public Type<Audio> type(){return TYPE;}
    }
    static void register(){
        PayloadTypeRegistry.serverboundPlay().register(Command.TYPE,Command.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(State.TYPE,State.CODEC);PayloadTypeRegistry.clientboundPlay().register(Audio.TYPE,Audio.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ImageChunk.TYPE,ImageChunk.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Command.TYPE,(packet,context)->Station.command(context.player(),packet));
    }
    static boolean state(ServerPlayer p,String op,Object data){
        if(!ServerPlayNetworking.canSend(p,State.TYPE))return false;String s=JSON.toJson(data);if(s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>32_000)return false;
        ServerPlayNetworking.send(p,new State(op,s));return true;
    }
    static void audio(ServerPlayer p,byte[] pcm,int percent){if(percent>0&&ServerPlayNetworking.canSend(p,Audio.TYPE))ServerPlayNetworking.send(p,new Audio(pcm,percent));}
    private Protocol(){}
}
