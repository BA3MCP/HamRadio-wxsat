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
import java.nio.file.*;
import java.io.*;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;

public final class Images {
    static final int N=Signal.SIZE;
    static final int LIMIT=8;
    public record Product(String id,String sat,long utc,int missingRows,int missingPixels,byte[] visible,byte[] infrared,byte[] land,String dropped){
        public int pixel(int mode,int index){
            if(index<0||index>=N*N)return 0;
            int row=index/N;return Signal.pixel(mode,Byte.toUnsignedInt(visible[index]),Byte.toUnsignedInt(infrared[index]),Byte.toUnsignedInt(land[index]),dropped.charAt(row)=='1');
        }
        public static int size(){return N;}
        boolean valid(){return visible!=null&&infrared!=null&&land!=null&&dropped!=null&&visible.length==N*N&&infrared.length==N*N&&land.length==N*N&&dropped.length()==N;}
    }
    static final class Scan {
        final UUID id=UUID.randomUUID();final BlockPos pos;final long started;
        final Signal.Frame[] capture=new Signal.Frame[N];
        final byte[] v=new byte[N],i=new byte[N],c=new byte[N];
        int row,col,bad;int sample;
        Scan(BlockPos pos,long utc){this.pos=pos;started=utc;}
        boolean full(){return row==N;}
        void step(ServerLevel l,Orbits.Sat sat,double snr,long millisLimit){
            long end=System.nanoTime()+millisLimit;int processed=0;
            while(col<N&&processed++<N&&System.nanoTime()<end){
                int x=pos.getX()+col-N/2,z=pos.getZ()+row-N/2;
                var base=new BlockPos(x,pos.getY(),z);
                byte vis=Signal.MISSING,ir=Signal.MISSING,lc=0;
                if(l.hasChunkAt(base)){
                    int y=l.getHeight(Heightmap.Types.WORLD_SURFACE,x,z)-1;
                    if(y>=l.getMinY()){
                        var p=new BlockPos(x,y,z);var s=l.getBlockState(p);
                        boolean fluid=!s.getFluidState().isEmpty();lc=(byte)(fluid?(s.is(Blocks.LAVA)?3:1):s.is(BlockTags.SNOW)?2:s.is(BlockTags.LEAVES)||s.is(Blocks.GRASS_BLOCK)?4:s.is(Blocks.SAND)||s.is(Blocks.RED_SAND)?5:0);
                        int value=s.getMapColor(l,p).col;
                        int lum=(int)(.2126*(value>>16&255)+.7152*(value>>8&255)+.0722*(value&255));
                        boolean dark=l.getSkyDarken()>=8;vis=(byte)Math.clamp(dark?lum/5:lum+(y-pos.getY())/4,0,254);
                        ir=(byte)Math.clamp(136-(y-64)/2+(lc==3?102:lc==2?-39:lc==5?24:0)-(l.isRaining()?12:0),0,254);
                    }
                }
                v[col]=vis;i[col]=ir;c[col]=lc;col++;
            }
            if(col==N){
                sample=Byte.toUnsignedInt(v[(row*13)%N]);
                var frame=Signal.transmit(Signal.encode(row,v.clone(),i.clone(),c.clone()),snr-sat.threshold(),id.getLeastSignificantBits()+row);
                capture[row]=frame;if(!Signal.valid(frame))bad++;
                row++;col=0;
            }
        }
        Product decode(String sat){
            var vis=new byte[N*N];var ir=new byte[N*N];var material=new byte[N*N];
            Arrays.fill(vis,Signal.MISSING);Arrays.fill(ir,Signal.MISSING);int missing=0,gaps=0;
            var dropped=new StringBuilder(N);
            for(int n=0;n<N;n++){
                Signal.Frame frame=capture[n];if(!Signal.valid(frame)||frame.row()!=n){gaps++;dropped.append('1');continue;}
                System.arraycopy(frame.visible(),0,vis,n*N,N);System.arraycopy(frame.infrared(),0,ir,n*N,N);System.arraycopy(frame.color(),0,material,n*N,N);
                for(byte x:frame.visible())if(x==Signal.MISSING)missing++;dropped.append('0');
            }
            return new Product(id.toString(),sat,started,gaps,missing,vis,ir,material,dropped.toString());
        }
    }
    static Path gallery(MinecraftServer server,UUID owner){return server.getWorldPath(LevelResource.ROOT).resolve("hamradio-wxsat").resolve("gallery").resolve(owner.toString());}
    record Card(String id,String sat,long utc,int missingRows,int missingPixels){}
    static List<Card> cards(MinecraftServer server,UUID owner){
        var p=gallery(server,owner);if(!Files.isDirectory(p))return List.of();
        try(var list=Files.list(p)){return list.filter(q->q.getFileName().toString().endsWith(".json")).sorted(Comparator.comparingLong(Images::modified).reversed()).limit(LIMIT)
            .map(Images::read).filter(Objects::nonNull).map(x->new Card(x.id,x.sat,x.utc,x.missingRows,x.missingPixels)).toList();}catch(IOException e){return List.of();}
    }
    static Product get(MinecraftServer server,UUID owner,String token){try{return read(gallery(server,owner).resolve(UUID.fromString(token)+".json"));}catch(IllegalArgumentException e){return null;}}
    private static Product read(Path path){
        try{if(Files.size(path)>140_000)return null;var p=Protocol.JSON.fromJson(Files.readString(path),Product.class);return p!=null&&p.valid()?p:null;}
        catch(IOException|RuntimeException e){return null;}
    }
    private static long modified(Path path){try{return Files.getLastModifiedTime(path).toMillis();}catch(IOException e){return 0;}}
    static boolean save(MinecraftServer server,UUID owner,Product product){
        Path dir=gallery(server,owner);
        try{
            Files.createDirectories(dir);var path=dir.resolve(product.id+".json");Files.writeString(path,Protocol.JSON.toJson(product),StandardOpenOption.CREATE_NEW);
            try(var ls=Files.list(dir)){for(var q:ls.filter(x->x.getFileName().toString().endsWith(".json")).sorted(Comparator.comparingLong(Images::modified).reversed()).skip(LIMIT).toList())Files.deleteIfExists(q);}
            return true;
        }catch(IOException e){return false;}
    }
    static Map<String,Object> packet(Product p){
        Base64.Encoder enc=Base64.getEncoder();return Map.of("id",p.id,"sat",p.sat,"utc",p.utc,"rows",p.missingRows,"pixels",p.missingPixels,"visible",enc.encodeToString(p.visible),"infrared",enc.encodeToString(p.infrared),"land",enc.encodeToString(p.land),"drops",p.dropped);
    }
    private Images(){}
}
