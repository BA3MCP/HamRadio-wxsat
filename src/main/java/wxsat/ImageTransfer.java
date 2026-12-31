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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;

/**
 * Pure Java chunked binary transfer codec for full preview products.
 * Avoids the 32,000-char writeUtf cap and Base64 overhead; bounds all allocations
 * so untrusted or corrupted network data cannot cause zip bombs or memory exhaustion.
 */
public final class ImageTransfer {
    public static final int CHUNK_BYTES = 16 * 1024;
    public static final int MAX_PARTS = 64;
    public static final int MAX_META_CHARS = 4096;
    public static final int MAX_SIDE_PIXELS = 131_072;
    public static final long TIMEOUT_MS = 15_000L;

    private ImageTransfer() {}

    public static byte[] pack(byte[] visible, byte[] infrared, byte[] land, byte[] cloud) throws IOException {
        if (visible == null || infrared == null || land == null || cloud == null) throw new IllegalArgumentException("null channel");
        int n = visible.length;
        if (n <= 0 || n > MAX_SIDE_PIXELS || infrared.length != n || land.length != n || cloud.length != n) {
            throw new IllegalArgumentException("channel length mismatch");
        }
        var bos = new ByteArrayOutputStream(Math.max(256, n));
        var def = new Deflater(Deflater.BEST_SPEED);
        try (var dout = new DeflaterOutputStream(bos, def)) {
            dout.write(visible);
            dout.write(infrared);
            dout.write(land);
            dout.write(cloud);
            dout.finish();
        } finally {
            def.end();
        }
        return bos.toByteArray();
    }

    /** Inflates to exactly 4 channels of length n = expectedRawLength / 4, never exceeding expectedRawLength output bytes. */
    public static byte[][] unpack(byte[] packed, int expectedRawLength) throws IOException {
        if (packed == null || packed.length == 0 || expectedRawLength <= 0 || expectedRawLength % 4 != 0 || expectedRawLength / 4 > MAX_SIDE_PIXELS) {
            throw new IllegalArgumentException("invalid expected image size");
        }
        byte[] out = new byte[expectedRawLength];
        Inflater inf = new Inflater();
        try {
            inf.setInput(packed);
            int off = 0;
            while (!inf.finished()) {
                if (off >= expectedRawLength) throw new IOException("decompressed image exceeds expected size");
                int k = inf.inflate(out, off, expectedRawLength - off);
                if (k > 0) { off += k; continue; }
                if (inf.finished()) break;
                if (inf.needsDictionary() || inf.needsInput()) throw new IOException("truncated compressed image");
                throw new IOException("deflate stream stalled");
            }
            if (off != expectedRawLength) throw new IOException("decompressed image size mismatch");
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("corrupt compressed image", e);
        } finally {
            inf.end();
        }
        int n = expectedRawLength / 4;
        return new byte[][] {
                Arrays.copyOfRange(out, 0, n),
                Arrays.copyOfRange(out, n, 2 * n),
                Arrays.copyOfRange(out, 2 * n, 3 * n),
                Arrays.copyOfRange(out, 3 * n, 4 * n)
        };
    }

    /** Splits packed bytes into canonical chunks: all non-last parts are exactly CHUNK_BYTES, last part in 1..CHUNK_BYTES. */
    public static List<byte[]> split(byte[] packed) {
        if (packed == null || packed.length == 0) throw new IllegalArgumentException("empty payload");
        List<byte[]> parts = new ArrayList<>();
        for (int off = 0; off < packed.length; off += CHUNK_BYTES) {
            parts.add(Arrays.copyOfRange(packed, off, Math.min(packed.length, off + CHUNK_BYTES)));
        }
        if (parts.size() > MAX_PARTS) throw new IllegalArgumentException("payload exceeds maximum part count");
        return parts;
    }

    public record Assembly(boolean complete, String meta, byte[] packed) {
        static final Assembly WAITING = new Assembly(false, "", null);
    }

    private static final class Slot {
        final String meta;
        final int total;
        final long createdMs;
        final byte[][] parts;
        final boolean[] seen;
        int count;

        Slot(String meta, int total, long nowMs) {
            this.meta = meta; this.total = total; this.createdMs = nowMs;
            this.parts = new byte[total][]; this.seen = new boolean[total];
        }
    }

    /** Thread-confined assembler (client tick thread). Handles out-of-order parts, duplicate parts and stale-slot eviction. */
    public static final class Assembler {
        private final Map<String, Slot> slots = new HashMap<>();

        public void clear() { slots.clear(); }

        public int pendingCount() { return slots.size(); }

        public Assembly accept(String transfer, String meta, int part, int total, byte[] data, long nowMs) {
            prune(nowMs);
            if (transfer == null || transfer.isEmpty() || transfer.length() > 48) throw new IllegalArgumentException("bad transfer id");
            if (total < 1 || total > MAX_PARTS || part < 0 || part >= total) throw new IllegalArgumentException("bad part index/count");
            if (meta == null || meta.isEmpty() || meta.length() > MAX_META_CHARS) throw new IllegalArgumentException("bad meta length");
            if (data == null || data.length < 1 || data.length > CHUNK_BYTES) throw new IllegalArgumentException("bad chunk size");
            if (part < total - 1 && data.length != CHUNK_BYTES) throw new IllegalArgumentException("non-final chunk must be full size");

            Slot s = slots.get(transfer);
            if (s == null) {
                s = new Slot(meta, total, nowMs);
                slots.put(transfer, s);
            } else if (s.total != total || !s.meta.equals(meta)) {
                throw new IllegalArgumentException("inconsistent chunk header for transfer");
            }
            if (!s.seen[part]) {
                s.seen[part] = true;
                s.parts[part] = data.clone();
                s.count++;
            }
            if (s.count < s.total) return Assembly.WAITING;

            long sum = 0;
            for (byte[] p : s.parts) sum += p.length;
            if (sum <= 0 || sum > (long) CHUNK_BYTES * MAX_PARTS) {
                slots.remove(transfer);
                throw new IllegalArgumentException("assembled payload size out of range");
            }
            byte[] all = new byte[(int) sum];
            int off = 0;
            for (byte[] p : s.parts) { System.arraycopy(p, 0, all, off, p.length); off += p.length; }
            slots.remove(transfer);
            return new Assembly(true, s.meta, all);
        }

        private void prune(long nowMs) {
            Iterator<Map.Entry<String, Slot>> it = slots.entrySet().iterator();
            while (it.hasNext()) {
                Slot s = it.next().getValue();
                if (nowMs - s.createdMs > TIMEOUT_MS) it.remove();
            }
            while (slots.size() > 32) {
                String oldest = null;
                long minT = Long.MAX_VALUE;
                for (var e : slots.entrySet()) if (e.getValue().createdMs < minT) { minT = e.getValue().createdMs; oldest = e.getKey(); }
                if (oldest == null) break;
                slots.remove(oldest);
            }
        }
    }
}
