data = open('/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d91-b59374dc3000/sample.ts','rb').read()
pkts = [data[i:i+188] for i in range(0, len(data), 188)]

def pid(p): return ((p[1]&0x1f)<<8) | p[2]
def pusi(p): return bool(p[1]&0x40)
def payload(p):
    afc = (p[3]>>4)&0x3
    off = 4
    if afc in (2,3): off += 1 + p[4]
    return p[off:]

# ---- PAT ----
pat = [p for p in pkts if pid(p)==0][0]
t = payload(pat)
t = t[1+t[0]:]
pmt_pid = ((t[10]&0x1f)<<8) | t[11]
print(f"PMT_PID = 0x{pmt_pid:04x}")

# ---- PMT ----
pmt = [p for p in pkts if pid(p)==pmt_pid][0]
t = payload(pmt)
t = t[1+t[0]:]
sec_len = ((t[1]&0x0f)<<8) | t[2]
pcr_pid = ((t[8]&0x1f)<<8) | t[9]
pi_len = ((t[10]&0x0f)<<8) | t[11]
print(f"PMT: sec_len={sec_len} PCR=0x{pcr_pid:04x} prog_info_len={pi_len}")
i = 12 + pi_len
ST = {0x1b:'H.264/AVC', 0x24:'H.265/HEVC', 0x03:'MP3', 0x0f:'AAC',
      0x11:'AAC', 0x02:'MPEG2-Video', 0x04:'MPEG2-Audio',
      0x06:'私有数据', 0x80:'私有(常为加密)', 0x81:'AC-3', 0xea:'AV1'}
print("ES streams:")
while i < len(t)-4 and i < sec_len+3:
    stype = t[i]
    ep = ((t[i+1]&0x1f)<<8) | t[i+2]
    eslen = ((t[i+3]&0x0f)<<8) | t[i+4]
    desc = t[i+5:i+5+eslen]
    print(f"  stream_type=0x{stype:02x} [{ST.get(stype,'?')}] PID=0x{ep:04x} desc={desc.hex()}")
    i += 5 + eslen

# ---- 加扰位 ----
from collections import Counter
sc = Counter((p[3]>>6)&0x3 for p in pkts)
print(f"\nTS scrambling bits: {dict(sc)}  (0=clear)")

# ---- 视频 NAL ----
vdata = b''.join(payload(p) for p in pkts if pid(p)==0x100)
print(f"\nvideo payload len: {len(vdata)}")
for probe in [b'\x00\x00\x00\x01', b'\x00\x00\x01']:
    print(f"  startcode {probe.hex()}: {vdata.count(probe)} times")
idx = vdata.find(b'\x00\x00\x00\x01')
if idx >= 0:
    print(f"  first NAL header: {vdata[idx:idx+8].hex()} -> nal_type={vdata[idx+4]&0x1f}")

# 熵: 检查视频payload是否看起来随机(加密) - 统计0x00/0xff比例和字节分布
zeros = vdata.count(0)
ffs = vdata.count(0xff)
print(f"\nbyte stats: 0x00={zeros} ({100*zeros/len(vdata):.1f}%), 0xff={ffs} ({100*ffs/len(vdata):.1f}%)")
# 简单熵估计
import math
freq = Counter(vdata[:100000])
ent = -sum((c/len(vdata[:100000]))*math.log2(c/len(vdata[:100000])) for c in freq.values())
print(f"shannon entropy (first 100KB): {ent:.2f} bits/byte (8.0=完全随机/疑似加密)")
