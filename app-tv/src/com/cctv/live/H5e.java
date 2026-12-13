package com.cctv.live;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * 纯 Java 移植的央视直播 H5E 解密内核（无 NDK / 无 ABI 依赖，API23 兼容）。
 *
 * 对应 C++ 版本 cctv_h5e_decrypt_live.hpp + live_stride_generated.inc：
 *  - TEA-16 (type5, 8 字节 cell, key@RBSP[5:21])
 *  - type1 G 变换 + header flip mask (4 字节 cell)
 *  - 起点 RBSP[32]，EPB(00 00 03) 网格对齐 + 去 03
 *  - stride 由 wasm oracle 拟合的决策树给出（直播无 type25 门控）
 *  - MPEG-TS：按 video PID 收集 PES，逐 NAL 解密，AF stuffing 吸收长度收缩
 *
 * 研究/逆向产物，仅供学习与本地播放研究使用。
 */
public final class H5e {
    private H5e() {}

    /* ==================== stride 决策树（wasm oracle 拟合） ==================== */

    static int liveType1Stride(byte[] nal) {
        int b0 = nal[0] & 0xFF, b1 = nal[1] & 0xFF, b2 = nal[2] & 0xFF, b3 = nal[3] & 0xFF;
        int b4 = nal[4] & 0xFF, b5 = nal[5] & 0xFF, b6 = nal[6] & 0xFF, b7 = nal[7] & 0xFF;
        if (b3 <= 8) {
            return 198;
        } else {
            if (b2 <= 94) {
                if (b5 <= 247) {
                    if (b2 <= 36) {
                        if (b6 <= 246) {
                            if (b7 <= 18) {
                                if (b4 <= 75) return 207;
                                else {
                                    if (b5 <= 111) return 142;
                                    else return 224;
                                }
                            } else return 224;
                        } else {
                            if (b2 <= 20) return 141;
                            else {
                                if (b5 <= 63) return 205;
                                else return 206;
                            }
                        }
                    } else {
                        if (b4 <= 134) {
                            if (b3 <= 217) return 224;
                            else return 168;
                        } else return 224;
                    }
                } else return 136;
            } else {
                if (b3 <= 187) {
                    if (b0 <= 33) {
                        if (b3 <= 140) {
                            if (b3 <= 76) return 140;
                            else return 224;
                        } else return 140;
                    } else {
                        if (b3 <= 106) return 224;
                        else {
                            if (b7 <= 109) return 224;
                            else return 168;
                        }
                    }
                } else {
                    if (b0 <= 33) {
                        if (b6 <= 15) return 200;
                        else return 168;
                    } else return 171;
                }
            }
        }
    }

    static int liveType5Stride(byte[] nal) {
        int k0 = nal[5] & 0xFF, k1 = nal[6] & 0xFF, k2 = nal[7] & 0xFF, k3 = nal[8] & 0xFF;
        int k4 = nal[9] & 0xFF, k5 = nal[10] & 0xFF, k6 = nal[11] & 0xFF, k7 = nal[12] & 0xFF;
        int k8 = nal[13] & 0xFF, k9 = nal[14] & 0xFF, k10 = nal[15] & 0xFF, k11 = nal[16] & 0xFF;
        int k12 = nal[17] & 0xFF, k13 = nal[18] & 0xFF, k14 = nal[19] & 0xFF, k15 = nal[20] & 0xFF;
        if (k3 <= 138) {
            if (k0 <= 254) {
                if (k6 <= 74) return 224;
                else {
                    if (k14 <= 133) return 116;
                    else return 170;
                }
            } else return 256;
        } else {
            if (k10 <= 24) return 219;
            else {
                if (k8 <= 7) return 242;
                else {
                    if (k11 <= 21) return 224;
                    else {
                        if (k5 <= 27) return 165;
                        else {
                            if (k8 <= 24) return 159;
                            else return 160;
                        }
                    }
                }
            }
        }
    }

    /* ==================== TEA-16 ==================== */

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8)
             | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
    private static void putLe32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >>> 8);
        b[o + 2] = (byte) (v >>> 16); b[o + 3] = (byte) (v >>> 24);
    }

    private static void teaDecryptBlock(byte[] out, int outOff, byte[] in, int inOff, byte[] key) {
        int v0 = le32(in, inOff), v1 = le32(in, inOff + 4);
        int k0 = le32(key, 0), k1 = le32(key, 4), k2 = le32(key, 8), k3 = le32(key, 12);
        final int delta = 0x9E3779B9;
        int sum = delta * 16;
        for (int i = 0; i < 16; i++) {
            v1 -= ((v0 << 4) + k2) ^ (v0 + sum) ^ ((v0 >>> 5) + k3);
            v0 -= ((v1 << 4) + k0) ^ (v1 + sum) ^ ((v1 >>> 5) + k1);
            sum -= delta;
        }
        putLe32(out, outOff, v0);
        putLe32(out, outOff + 4, v1);
    }

    /* ==================== RBSP/EPB 网格 ==================== */

    private static final int kGridTailGuard = 17;
    private static final int kType1MinLen = 129;

    /** rbsp index -> ebsp index */
    private static int[] buildRbspMap(byte[] nal, int len) {
        int[] tmp = new int[len];
        int n = 0;
        for (int i = 0; i < len; ) {
            if (i + 2 < len && nal[i] == 0 && nal[i + 1] == 0 && nal[i + 2] == 3) {
                tmp[n++] = i; tmp[n++] = i + 1; i += 3;
            } else {
                tmp[n++] = i; i++;
            }
        }
        return Arrays.copyOf(tmp, n);
    }

    private static int[] collectEpb(byte[] nal, int len) {
        if (nal == null || len < 3) return new int[0];
        int[] tmp = new int[len];
        int n = 0;
        for (int i = 0; i + 2 < len; i++) {
            if (nal[i] == 0 && nal[i + 1] == 0 && nal[i + 2] == 3) tmp[n++] = i;
        }
        return Arrays.copyOf(tmp, n);
    }

    /** 从后往前删除每个 EPB 的 0x03，返回新长度 */
    private static int dropEpb03(byte[] nal, int len, int[] epbs) {
        int nlen = len;
        for (int i = epbs.length - 1; i >= 0; i--) {
            int e = epbs[i];
            if (e + 2 >= nlen) continue;
            System.arraycopy(nal, e + 3, nal, e + 2, nlen - (e + 3));
            nlen--;
        }
        return nlen;
    }

    /* ==================== type1 G 变换 ==================== */

    private static int type1Fbit(int W) {
        int w0 = W & 1, w8 = (W >> 8) & 1, w15 = (W >> 15) & 1;
        int w19 = (W >> 19) & 1, w25 = (W >> 25) & 1, w30 = (W >>> 30) & 1, w31 = (W >>> 31) & 1;
        int t = w0 | w8;
        return (w31 ^ w15 ^ t
                ^ (w8 & w19)
                ^ (w25 & (w0 ^ w19))
                ^ (w0 & (1 ^ w8) & w30)
                ^ ((1 ^ w0) & w19 & w30)
                ^ (w25 & w30 & (w8 ^ w19))) & 1;
    }

    private static boolean type1IsBStep(int s) {
        return s == 2 || s == 8 || s == 9 || s == 10;
    }

    private static int type1FlipMask(byte[] hdr) {
        final int b0 = hdr[0] & 0xFF, b1 = hdr[1] & 0xFF, b2 = hdr[2] & 0xFF;
        int m = 0;
        if (b0 == 0x01 && b1 == 0xA8) {
            if (((b2 >> 7) & 1) != 0) m |= 1 << 0;
            if (((b2 >> 6) & 1) != 0) m |= 1 << 1;
            if ((1 ^ ((b2 >> 5) & 1)) != 0) m |= 1 << 2;
            if (((b2 >> 4) & 1) != 0) m |= 1 << 3;
            if (((b2 >> 3) & 1) != 0) m |= 1 << 4;
            if (((b2 >> 1) & 1) != 0) m |= 1 << 6;
            if ((b2 & 1) != 0) m |= 1 << 7;
            m |= 1 << 9; m |= 1 << 12;
            return m & 0xFFFF;
        }
        if (b0 == 0x61) {
            if (((b2 >> 1) & 1) != 0) m |= 1 << 0;
            if ((b2 & 1) != 0) m |= 1 << 1;
            if ((1 ^ ((b2 >> 5) & 1)) != 0) m |= 1 << 2;
            if (((b2 >> 3) & 1) != 0) m |= 1 << 4;
            if (((b2 >> 2) & 1) != 0) m |= 1 << 5;
            if (((b2 >> 1) & 1) != 0) m |= 1 << 6;
            if ((b2 & 1) != 0) m |= 1 << 7;
            if (((b2 >> 3) & 1) != 0) m |= 1 << 14;
            if (((b2 >> 2) & 1) != 0) m |= 1 << 15;
            return m & 0xFFFF;
        }
        if ((b0 & 0x1F) == 1 && (b1 & 0xF0) == 0x90) {
            int t = (b1 >> 2) & 1;
            if (((b2 >> 7) & 1) != 0) m |= 1 << 0;
            if (((b2 >> 6) & 1) != 0) m |= 1 << 1;
            int s2 = (b0 & 1) ^ ((b2 >> 5) & 1);
            if (t == 0) s2 = 1 ^ ((b2 >> 5) & 1);
            if (s2 != 0) m |= 1 << 2;
            if (((b2 >> 4) & 1) != 0) m |= 1 << 3;
            if (((b2 >> 3) & 1) != 0) m |= 1 << 4;
            if (((b2 >> 2) & 1) != 0) m |= 1 << 5;
            if (((b2 >> 1) & 1) != 0) m |= 1 << 6;
            if ((b2 & 1) != 0) m |= 1 << 7;
            if (t != 0) {
                if ((b0 & 1) != 0) {
                    m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14;
                }
                m |= 1 << 13;
            } else {
                m |= 1 << 9; m |= 1 << 10; m |= 1 << 11; m |= 1 << 12; m |= 1 << 14;
            }
            if ((b1 & 1) != 0) m |= 1 << 15;
            return m & 0xFFFF;
        }
        if (b0 == 0x41 && b1 == 0x88) {
            if (((b2 >> 7) & 1) != 0) m |= 1 << 0;
            if (((b2 >> 6) & 1) != 0) m |= 1 << 1;
            if ((1 ^ ((b2 >> 5) & 1)) != 0) m |= 1 << 2;
            if (((b2 >> 4) & 1) != 0) m |= 1 << 3;
            if (((b2 >> 3) & 1) != 0) m |= 1 << 4;
            if (((b2 >> 2) & 1) != 0) m |= 1 << 5;
            if (((b2 >> 1) & 1) != 0) m |= 1 << 6;
            if ((b2 & 1) != 0) m |= 1 << 7;
            m |= 1 << 9; m |= 1 << 10; m |= 1 << 12;
            if ((b1 & 1) != 0) m |= 1 << 15;
            return m & 0xFFFF;
        }
        return 0;
    }

    private static int type1GFlips(int X, int Y, int flipMask) {
        int W = (X & 0xFFFF) | ((Y & 0xFFFF) << 16);
        int P1 = 0;
        for (int s = 0; s < 16; s++) {
            int fv = type1Fbit(W) ^ ((flipMask >> s) & 1);
            int b = fv ^ (type1IsBStep(s) ? 1 : 0);
            P1 |= b << (15 - s);
            W = ((W << 1) | b) & 0xFFFFFFFF;
        }
        return P1 & 0xFFFF;
    }

    private static void type1DecryptBlockNal(byte[] blk, byte[] hdr, int flipMask) {
        int X = (blk[0] & 0xFF) | ((blk[1] & 0xFF) << 8);
        int Y = (blk[2] & 0xFF) | ((blk[3] & 0xFF) << 8);
        int P1 = type1GFlips(X, Y, flipMask);
        blk[0] = (byte) (P1 & 0xFF);
        blk[1] = (byte) ((P1 >> 8) & 0xFF);
        blk[2] = (byte) (X & 0xFF);
        blk[3] = (byte) ((X >> 8) & 0xFF);
    }

    /* ==================== NAL 解密 ==================== */

    private static int decryptType5Live(byte[] nal, int len, int stride) {
        if (len < 21 || stride < 8) return len;
        int[] epbs = collectEpb(nal, len);
        int[] r2e = buildRbspMap(nal, len);
        int rbspLen = r2e.length;
        if (rbspLen < 21) return len;
        byte[] key = new byte[16];
        for (int b = 0; b < 16; b++) key[b] = nal[r2e[5 + b]];
        byte[] tmp = new byte[8];
        boolean anyCell = false;
        for (int k = 0; ; k++) {
            int o = 32 + k * stride;
            if (o + kGridTailGuard > rbspLen || o + 8 > rbspLen) break;
            for (int b = 0; b < 8; b++) tmp[b] = nal[r2e[o + b]];
            teaDecryptBlock(tmp, 0, tmp, 0, key);
            for (int b = 0; b < 8; b++) nal[r2e[o + b]] = tmp[b];
            anyCell = true;
        }
        if (epbs.length == 0 || !anyCell) return len;
        return dropEpb03(nal, len, epbs);
    }

    private static int decryptType1New(byte[] nal, int len, int stride) {
        if (stride < 4 || len < kType1MinLen) return len;
        byte[] hdr = new byte[]{nal[0], nal[1], nal[2]};
        final int flipMask = type1FlipMask(hdr);
        int[] epbs = collectEpb(nal, len);
        int[] r2e = buildRbspMap(nal, len);
        int rbspLen = r2e.length;
        for (int k = 0; ; k++) {
            int o = 32 + k * stride;
            if (o + kGridTailGuard > rbspLen || o + 4 > rbspLen) break;
            byte[] blk = new byte[]{nal[r2e[o]], nal[r2e[o + 1]], nal[r2e[o + 2]], nal[r2e[o + 3]]};
            type1DecryptBlockNal(blk, hdr, flipMask);
            nal[r2e[o]] = blk[0]; nal[r2e[o + 1]] = blk[1];
            nal[r2e[o + 2]] = blk[2]; nal[r2e[o + 3]] = blk[3];
        }
        if (epbs.length == 0) return len;
        return dropEpb03(nal, len, epbs);
    }

    /** 解密单个 NAL（原地），返回新长度 */
    public static int onNal(byte[] nal, int len) {
        if (nal == null || len < 1) return len;
        int ntype = nal[0] & 0x1F;
        if (ntype == 5) {
            int S = liveType5Stride(nal);
            if (S >= 8) return decryptType5Live(nal, len, S);
            return len;
        }
        if (ntype == 1) {
            if (len < kType1MinLen) return len;
            int S = liveType1Stride(nal);
            if (S >= 4) return decryptType1New(nal, len, S);
            return len;
        }
        return len;
    }

    /* ==================== TS 层 PES 重组 ==================== */

    private static int expandAfSteal(byte[] data, int len, int pktOff, int need) {
        if (need == 0 || pktOff + 188 > len) return 0;
        int afc = (data[pktOff + 3] & 0x30) >> 4;
        if (afc == 1) {
            if (need < 1) return 0;
            int afLen = need - 1;
            if (afLen > 182) afLen = 182;
            int steal = 1 + afLen;
            byte[] old = new byte[184];
            System.arraycopy(data, pktOff + 4, old, 0, 184);
            data[pktOff + 3] = (byte) ((data[pktOff + 3] & 0xCF) | 0x30);
            data[pktOff + 4] = (byte) afLen;
            if (afLen > 0) {
                data[pktOff + 5] = 0x00;
                for (int i = 1; i < afLen; i++) data[pktOff + 5 + i] = (byte) 0xFF;
            }
            int newPl = 184 - steal;
            System.arraycopy(old, 0, data, pktOff + 5 + afLen, newPl);
            return steal;
        }
        if (afc == 2 || afc == 3) {
            int afLen = data[pktOff + 4] & 0xFF;
            int pi = 5 + afLen;
            if (pi >= 188) return 0;
            int oldPayloadLen = 188 - pi;
            int add = need < oldPayloadLen ? need : oldPayloadLen;
            if (add == 0) return 0;
            if (afLen + add > 182) {
                add = 182 - afLen;
                if (add == 0) return 0;
            }
            int newAfLen = afLen + add;
            byte[] old = new byte[oldPayloadLen];
            System.arraycopy(data, pktOff + pi, old, 0, oldPayloadLen);
            for (int i = 0; i < add; i++) data[pktOff + 5 + afLen + i] = (byte) 0xFF;
            data[pktOff + 4] = (byte) newAfLen;
            int newPl = oldPayloadLen - add;
            System.arraycopy(old, 0, data, pktOff + 5 + newAfLen, newPl);
            if (newPl == 0) data[pktOff + 3] = (byte) ((data[pktOff + 3] & 0xCF) | 0x20);
            else data[pktOff + 3] = (byte) ((data[pktOff + 3] & 0xCF) | 0x30);
            return add;
        }
        return 0;
    }

    private static final class TsCtx {
        byte[] data;
        ByteArrayOutputStream pes = new ByteArrayOutputStream();
        ArrayList<int[]> spans = new ArrayList<int[]>(); // {pktOff, payloadStart, payloadLen}
        int[] nalCount = new int[1];
    }

    private static void flush(TsCtx c) {
        byte[] pesArr = c.pes.toByteArray();
        if (pesArr.length == 0) return;
        int baseSkip = 0;
        if (pesArr.length >= 9 && pesArr[0] == 0 && pesArr[1] == 0 && pesArr[2] == 1) {
            baseSkip = 9 + (pesArr[8] & 0xFF);
        }
        if (baseSkip > pesArr.length) {
            c.pes.reset(); c.spans.clear(); return;
        }
        byte[] pesHdr = Arrays.copyOfRange(pesArr, 0, baseSkip);
        byte[] es = Arrays.copyOfRange(pesArr, baseSkip, pesArr.length);

        ArrayList<int[]> starts = new ArrayList<int[]>();
        int i = 0;
        while (i + 3 < es.length) {
            if (i + 4 <= es.length && es[i] == 0 && es[i + 1] == 0 && es[i + 2] == 0 && es[i + 3] == 1) {
                starts.add(new int[]{i, 4}); i += 4;
            } else if (es[i] == 0 && es[i + 1] == 0 && es[i + 2] == 1) {
                starts.add(new int[]{i, 3}); i += 3;
            } else i++;
        }

        ByteArrayOutputStream newEs = new ByteArrayOutputStream();
        int cursor = 0;
        for (int idx = 0; idx < starts.size(); idx++) {
            int pos = starts.get(idx)[0], sc = starts.get(idx)[1];
            int end = (idx + 1 < starts.size()) ? starts.get(idx + 1)[0] : es.length;
            if (cursor < pos) newEs.write(es, cursor, pos - cursor);
            newEs.write(es, pos, sc);
            if (pos + sc >= end) { cursor = end; continue; }
            int nalLen = end - (pos + sc);
            byte[] nal = Arrays.copyOfRange(es, pos + sc, end);
            int nlen = onNal(nal, nalLen);
            c.nalCount[0]++;
            newEs.write(nal, 0, nlen);
            cursor = end;
        }
        if (cursor < es.length) newEs.write(es, cursor, es.length - cursor);

        byte[] newEsArr = newEs.toByteArray();
        byte[] newPes = new byte[pesHdr.length + newEsArr.length];
        System.arraycopy(pesHdr, 0, newPes, 0, pesHdr.length);
        System.arraycopy(newEsArr, 0, newPes, pesHdr.length, newEsArr.length);
        // 解密去掉 EPB 后 ES 变短：同步更新 PES_packet_length（若原本非 0）。
        // 否则 demuxer 按旧长度读取会报 "PES packet size mismatch"，
        // 小米 libvlc 2.7 对此敏感，会导致视频包被丢弃（只有首帧）。
        if (pesHdr.length >= 6 && pesHdr[0] == 0 && pesHdr[1] == 0 && pesHdr[2] == 1) {
            int oldLen = ((pesHdr[4] & 0xFF) << 8) | (pesHdr[5] & 0xFF);
            if (oldLen > 0) {
                // PES_packet_length = 该字段之后的字节数 = 新PES总长 - 6
                int newLen = newPes.length - 6;
                if (newLen > 0 && newLen <= 0xFFFF) {
                    newPes[4] = (byte) ((newLen >> 8) & 0xFF);
                    newPes[5] = (byte) (newLen & 0xFF);
                }
            }
        }

        int capacity = 0;
        for (int[] sp : c.spans) capacity += sp[2];
        if (capacity > newPes.length) {
            int remaining = capacity - newPes.length;
            for (int k = c.spans.size() - 1; k >= 0 && remaining > 0; k--) {
                int got = expandAfSteal(c.data, c.data.length, c.spans.get(k)[0], remaining);
                remaining -= got;
            }
            ArrayList<int[]> ns = new ArrayList<int[]>();
            for (int[] sp : c.spans) {
                int pktOff = sp[0];
                int afc = (c.data[pktOff + 3] & 0x30) >> 4;
                if (afc == 0 || afc == 2) continue;
                int pi = (afc == 1) ? 4 : (5 + (c.data[pktOff + 4] & 0xFF));
                if (pi >= 188) continue;
                ns.add(new int[]{pktOff, pi, 188 - pi});
            }
            c.spans = ns;
        }

        int off = 0;
        for (int[] sp : c.spans) {
            int pktOff = sp[0], pi = sp[1], pl = sp[2];
            int chunk = off < newPes.length ? newPes.length - off : 0;
            if (chunk > pl) chunk = pl;
            if (chunk > 0) System.arraycopy(newPes, off, c.data, pktOff + pi, chunk);
            if (chunk < pl) Arrays.fill(c.data, pktOff + pi + chunk, pktOff + pi + pl, (byte) 0xFF);
            off += pl;
        }
        c.pes.reset();
        c.spans.clear();
    }

    /** 解密整段 TS（原地修改 data），返回处理的 NAL 数 */
    public static int decryptTsInplace(byte[] data, int vpid) {
        if (data == null || data.length < 188) return 0;
        TsCtx c = new TsCtx();
        c.data = data;
        int len = data.length;
        for (int off = 0; off + 188 <= len; off += 188) {
            if (data[off] != 0x47) continue;
            int pid = ((data[off + 1] & 0x1F) << 8) | (data[off + 2] & 0xFF);
            if (pid != vpid) continue;
            boolean pusi = (data[off + 1] & 0x40) != 0;
            int afc = (data[off + 3] & 0x30) >> 4;
            if (afc == 0 || afc == 2) continue;
            int pi = (afc == 1) ? 4 : (5 + (data[off + 4] & 0xFF));
            if (pi >= 188) continue;
            int payloadLen = 188 - pi;
            if (pusi) flush(c);
            c.pes.write(data, off + pi, payloadLen);
            c.spans.add(new int[]{off, pi, payloadLen});
        }
        flush(c);
        return c.nalCount[0];
    }

    /** 自动从 PMT 检测视频 PID，失败返回 0x100 */
    public static int detectVideoPid(byte[] d) {
        try {
            int patOff = -1;
            for (int off = 0; off + 188 <= d.length; off += 188) {
                if (d[off] == 0x47) {
                    int pid = ((d[off + 1] & 0x1F) << 8) | (d[off + 2] & 0xFF);
                    if (pid == 0) { patOff = off; break; }
                }
            }
            if (patOff < 0) return 0x100;
            int off = 4;
            int afc = (d[patOff + 3] & 0x30) >> 4;
            if (afc == 2 || afc == 3) off += 1 + (d[patOff + 4] & 0xFF);
            int t = patOff + off;
            t += 1 + (d[t] & 0xFF);
            int pmtPid = ((d[t + 10] & 0x1F) << 8) | (d[t + 11] & 0xFF);
            int pmtOff = -1;
            for (int o = 0; o + 188 <= d.length; o += 188) {
                if (d[o] == 0x47) {
                    int pid = ((d[o + 1] & 0x1F) << 8) | (d[o + 2] & 0xFF);
                    if (pid == pmtPid) { pmtOff = o; break; }
                }
            }
            if (pmtOff < 0) return 0x100;
            off = 4;
            afc = (d[pmtOff + 3] & 0x30) >> 4;
            if (afc == 2 || afc == 3) off += 1 + (d[pmtOff + 4] & 0xFF);
            t = pmtOff + off;
            t += 1 + (d[t] & 0xFF);
            int secLen = ((d[t + 1] & 0x0F) << 8) | (d[t + 2] & 0xFF);
            int piLen = ((d[t + 10] & 0x0F) << 8) | (d[t + 11] & 0xFF);
            int k = 12 + piLen;
            while (k < secLen + 3 && k + 5 < 188) {
                int stype = d[t + k] & 0xFF;
                int ep = ((d[t + k + 1] & 0x1F) << 8) | (d[t + k + 2] & 0xFF);
                int esLen = ((d[t + k + 3] & 0x0F) << 8) | (d[t + k + 4] & 0xFF);
                if (stype == 0x1B) return ep;
                k += 5 + esLen;
            }
        } catch (Exception e) {
            return 0x100;
        }
        return 0x100;
    }

    /* ==================== TS 时间戳重写（治 picture too late） ==================== */

    private static final long TS_PTS_MASK = 0x1FFFFFFFFL; // 33 bit

    private static long tsRead33(byte[] b, int o) {
        return (((long) ((b[o] >> 1) & 0x07)) << 30)
             | (((long) (b[o + 1] & 0xFF)) << 22)
             | (((long) ((b[o + 2] >> 1) & 0x7F)) << 15)
             | (((long) (b[o + 3] & 0xFF)) << 7)
             | ((long) ((b[o + 4] >> 1) & 0x7F));
    }

    private static void tsWrite33(byte[] b, int o, long v, int prefix) {
        v &= TS_PTS_MASK;
        b[o]     = (byte) ((prefix << 4) | (((v >> 30) & 0x07) << 1) | 1);
        b[o + 1] = (byte) (v >> 22);
        b[o + 2] = (byte) ((((v >> 15) & 0x7F) << 1) | 1);
        b[o + 3] = (byte) (v >> 7);
        b[o + 4] = (byte) (((v & 0x7F) << 1) | 1);
    }

    private static long tsReadPcr(byte[] b, int o) {
        return (((long) (b[o] & 0xFF)) << 25)
             | (((long) (b[o + 1] & 0xFF)) << 17)
             | (((long) (b[o + 2] & 0xFF)) << 9)
             | (((long) (b[o + 3] & 0xFF)) << 1)
             | ((b[o + 4] >> 7) & 1);
    }

    private static void tsWritePcr(byte[] b, int o, long v) {
        v &= TS_PTS_MASK;
        int extMsb = b[o + 4] & 1; // 保留原 extension 最高位
        b[o]     = (byte) (v >> 25);
        b[o + 1] = (byte) (v >> 17);
        b[o + 2] = (byte) (v >> 9);
        b[o + 3] = (byte) (v >> 1);
        b[o + 4] = (byte) (((v & 1) << 7) | 0x7E | extMsb); // reserved 6bit 全 1
    }

    /**
     * 把分片 TS 的绝对 PCR/PTS/DTS 平移到从 2 秒起步的小基准。
     * CCTV 直播流的 PTS 绝对值约 69431 秒（19 小时），MiPlayer/Amlogic
     * 用它对齐墙钟会判定所有帧迟到（picture is too late, missing 6003ms）
     * 而持续丢帧——只剩首帧 + 声音。TiviMate 播的明文 IPTV 源时间戳从 0
     * 开始，所以正常。这里做等价的平移，不改变任何帧的相对时序/音画同步。
     *
     * baseHolder[0] < 0 时自动从本分片最小 PTS 建立基准；跨分片沿用同一
     * 基准，保证时间轴连续不回跳。
     */
    public static void retimestampTs(byte[] ts, long[] baseHolder) {
        if (ts == null || ts.length < 188) return;

        if (baseHolder[0] < 0) {
            long min = Long.MAX_VALUE;
            for (int o = 0; o + 188 <= ts.length; o += 188) {
                if ((ts[o] & 0xFF) != 0x47) continue;
                int afc = (ts[o + 3] & 0x30) >> 4;
                if ((afc & 1) == 0) continue;
                int p = o + 4;
                if ((afc & 2) != 0) {
                    if (p >= o + 188) continue;
                    p += 1 + (ts[p] & 0xFF);
                }
                if (p + 14 > o + 188) continue;
                if ((ts[p] & 0xFF) != 0 || (ts[p + 1] & 0xFF) != 0 || (ts[p + 2] & 0xFF) != 1) continue;
                int f = (ts[p + 7] & 0xFF) >> 6;
                if (f == 2 || f == 3) {
                    long v = tsRead33(ts, p + 9);
                    if (v < min) min = v;
                }
            }
            if (min == Long.MAX_VALUE || min > (1L << 33)) return;
            long base = min - 2 * 90000L; // 留 2 秒起步余量
            if (base < 0) base = 0;
            baseHolder[0] = base;
        }

        final long base = baseHolder[0];
        for (int o = 0; o + 188 <= ts.length; o += 188) {
            if ((ts[o] & 0xFF) != 0x47) continue;
            int afc = (ts[o + 3] & 0x30) >> 4;
            int p = o + 4;
            if ((afc & 2) != 0) {
                if (p >= o + 188) continue;
                int afLen = ts[p] & 0xFF;
                if (p + 1 + afLen > o + 188) continue;
                if (afLen >= 7 && (ts[p + 1] & 0x10) != 0) {
                    long pcr = tsReadPcr(ts, p + 2);
                    tsWritePcr(ts, p + 2, (pcr - base) & TS_PTS_MASK);
                }
                p += 1 + afLen;
            }
            if ((afc & 1) == 0) continue;
            if (p + 9 > o + 188) continue;
            if ((ts[p] & 0xFF) != 0 || (ts[p + 1] & 0xFF) != 0 || (ts[p + 2] & 0xFF) != 1) continue;
            int f = (ts[p + 7] & 0xFF) >> 6;
            if (f == 2 && p + 14 <= o + 188) {
                long pts = tsRead33(ts, p + 9);
                tsWrite33(ts, p + 9, (pts - base) & TS_PTS_MASK, 0x2);
            } else if (f == 3 && p + 19 <= o + 188) {
                long pts = tsRead33(ts, p + 9);
                long dts = tsRead33(ts, p + 14);
                tsWrite33(ts, p + 9, (pts - base) & TS_PTS_MASK, 0x3);
                tsWrite33(ts, p + 14, (dts - base) & TS_PTS_MASK, 0x1);
            }
        }
    }
}
