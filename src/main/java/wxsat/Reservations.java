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

import java.nio.file.*;
import java.io.IOException;
import java.util.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

final class Reservations {
    record Request(UUID owner,String dimension,long pos,UUID unit,int satellite,Reception.Tune tune,long rise,long set){}
    private static Path path(MinecraftServer s){return s.getWorldPath(LevelResource.ROOT).resolve("hamradio-wxsat").resolve("reservations.json");}
    static List<Request> load(MinecraftServer server){
        Path path=path(server);
        try{
            if(!Files.isRegularFile(path)||Files.size(path)>30_000)return List.of();
            var arr=Protocol.JSON.fromJson(Files.readString(path),Request[].class);return arr==null?List.of():Arrays.stream(arr).filter(Objects::nonNull).limit(16).toList();
        }catch(IOException|RuntimeException e){System.err.println("[HamRadio-wxsat] 本世界的预约队列无法读取。");return List.of();}
    }
    static void save(MinecraftServer server,List<Request> q){
        Path p=path(server),tmp=p.resolveSibling("reservations.tmp");
        try{Files.createDirectories(p.getParent());Files.writeString(tmp,Protocol.JSON.toJson(q));
            try{Files.move(tmp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(tmp,p,StandardCopyOption.REPLACE_EXISTING);}
        }catch(IOException e){System.err.println("[HamRadio-wxsat] 本世界的预约队列无法写入。");}
    }
    static boolean eligible(Request q,long now){
        return q.owner!=null&&q.unit!=null&&q.dimension!=null&&q.tune!=null&&q.tune.hz()>=24_000_000L&&q.tune.hz()<=1_800_000_000L
            &&q.tune.rate()>=48_000&&q.tune.rate()<=6_000_000&&q.tune.gain()>=0&&q.tune.gain()<=48
            &&q.tune.polar()!=null&&Set.of("RHCP","LHCP","LINEAR").contains(q.tune.polar())&&q.tune.sdr()>=0&&q.tune.sdr()<=3
            &&q.rise<=now+30*86400&&q.set>Math.max(now,q.rise)&&q.set-q.rise<=7200;
    }
    private Reservations(){}
}
