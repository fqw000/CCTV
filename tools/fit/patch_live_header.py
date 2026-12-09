from pathlib import Path

src = Path('/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d91-b59374dc3000/CCTVVideoDownloader/src/core/src/crypto/cctv_h5e_decrypt.hpp').read_text()
inc = Path('/workspace/live_stride_generated.inc').read_text()

# 1) 在 namespace 内引入生成的 stride 分类器
src = src.replace(
    'namespace cctv_h5e {\n',
    'namespace cctv_h5e {\n\n' + inc + '\n',
    1,
)

# 2) 在 MPEG-TS 段之前插入直播专用解密函数与会话
live_block = r'''
// ===== Live H5E profile =====
// 直播 wasm 实测：type1/type5 都从 RBSP[32] 起建立网格；type5 key@5 (TEA)，
// type1 G/flip mask 与 VOD 的 type1_flip_mask_from_header 一致；无 type25 门控。
// stride 由 live_stride_generated.inc 中的经验分类器给出（wasm oracle 拟合）。
inline size_t decrypt_type5_live(uint8_t* nal, size_t len, uint32_t stride) {
    if (!nal || len < 21 || stride < 8) return len;
    std::vector<size_t> epbs;
    std::vector<size_t> r2e;
    collect_epb_positions(nal, len, epbs);
    build_rbsp_map(nal, len, r2e);
    const size_t rbsp_len = r2e.size();
    if (rbsp_len < 21) return len;
    uint8_t key[16];
    for (size_t b = 0; b < 16; b++) key[b] = nal[r2e[5 + b]];
    uint8_t tmp[8];
    bool anyCell = false;
    for (size_t k = 0;; k++) {
        size_t o = 32 + k * (size_t)stride;
        if (o + kGridTailGuard > rbsp_len || o + 8 > rbsp_len) break;
        for (size_t b = 0; b < 8; b++) tmp[b] = nal[r2e[o + b]];
        tea_decrypt_block(tmp, tmp, key);
        for (size_t b = 0; b < 8; b++) nal[r2e[o + b]] = tmp[b];
        anyCell = true;
    }
    if (epbs.empty() || !anyCell) return len;
    return drop_epb_03(nal, len, epbs, false);
}

struct LiveSession {
    size_t type1_min_len = 129;

    void on_nal(uint8_t* nal, size_t* io_len) const {
        if (!nal || !io_len || *io_len < 1) return;
        size_t len = *io_len;
        const int ntype = nal[0] & 0x1f;
        if (ntype == 5) {
            uint32_t S = live_type5_stride(nal);
            if (S >= 8) *io_len = decrypt_type5_live(nal, len, S);
            return;
        }
        if (ntype == 1) {
            if (len < type1_min_len) return;
            uint32_t S = live_type1_stride(nal);
            if (S >= 4) *io_len = decrypt_type1_new(nal, len, S, 32, kGridTailGuard);
            return;
        }
        // 直播 wasm 也会调用 SPS(type7) 等 NAL，但实际载荷改写集中在 1/5；
        // 这里保持其它 NAL 直通，避免破坏 SPS/PPS。
    }
    void on_nal(uint8_t* nal, size_t len) const {
        size_t n = len;
        on_nal(nal, &n);
    }
};

inline size_t decrypt_ts_live_inplace(uint8_t* data, size_t len, uint16_t vpid) {
    LiveSession session;
    return decrypt_ts_inplace(data, len, session, vpid);
}

inline std::vector<uint8_t> decrypt_ts_live(const uint8_t* data, size_t len, uint16_t vpid) {
    std::vector<uint8_t> out(data, data + len);
    decrypt_ts_live_inplace(out.data(), out.size(), vpid);
    return out;
}

'''
src = src.replace(
    'inline size_t decrypt_ts_inplace(uint8_t* data, size_t len, Session& session,\n',
    'template <typename SessionT>\ninline size_t decrypt_ts_inplace(uint8_t* data, size_t len, SessionT& session,\n',
    1,
)
src = src.replace('// Copy-based decrypt: returns plaintext TS.\n', live_block + '// Copy-based decrypt: returns plaintext TS.\n', 1)

out = Path('/workspace/cctv_h5e_decrypt_live.hpp')
out.write_text(src)
print('written', out, len(src), 'bytes')
