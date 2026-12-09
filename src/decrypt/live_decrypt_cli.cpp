// 纯 C++ 央视直播 H5E 解密 CLI
// 编译: g++ -std=c++17 -O2 -o live_decrypt_cli live_decrypt_cli.cpp
// 用法: ./live_decrypt_cli input.ts output.ts [--pid 0x100]
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#define CCTV_H5E_IMPLEMENTATION
#include "cctv_h5e_decrypt_live.hpp"

static std::vector<uint8_t> read_all(const char* path) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return {};
    return std::vector<uint8_t>((std::istreambuf_iterator<char>(f)),
                                std::istreambuf_iterator<char>());
}

static uint16_t detect_video_pid(const std::vector<uint8_t>& d) {
    auto pid_of = [](const uint8_t* p) -> uint16_t {
        return (uint16_t)(((p[1] & 0x1f) << 8) | p[2]);
    };
    const uint8_t* pat = nullptr;
    for (size_t i = 0; i + 188 <= d.size(); i += 188) {
        if (d[i] == 0x47 && pid_of(d.data() + i) == 0) { pat = d.data() + i; break; }
    }
    if (!pat) return 0x100;
    size_t off = 4;
    int afc = (pat[3] & 0x30) >> 4;
    if (afc == 2 || afc == 3) off += 1 + pat[4];
    const uint8_t* t = pat + off;
    t += 1 + t[0];
    uint16_t pmt_pid = (uint16_t)(((t[10] & 0x1f) << 8) | t[11]);
    const uint8_t* pmt = nullptr;
    for (size_t i = 0; i + 188 <= d.size(); i += 188) {
        if (d[i] == 0x47 && pid_of(d.data() + i) == pmt_pid) { pmt = d.data() + i; break; }
    }
    if (!pmt) return 0x100;
    off = 4;
    afc = (pmt[3] & 0x30) >> 4;
    if (afc == 2 || afc == 3) off += 1 + pmt[4];
    t = pmt + off;
    t += 1 + t[0];
    int sec_len = ((t[1] & 0x0f) << 8) | t[2];
    int pi_len = ((t[10] & 0x0f) << 8) | t[11];
    int i = 12 + pi_len;
    while (i < sec_len + 3 && i + 5 < 188) {
        uint8_t stype = t[i];
        uint16_t ep = (uint16_t)(((t[i + 1] & 0x1f) << 8) | t[i + 2]);
        int es_len = ((t[i + 3] & 0x0f) << 8) | t[i + 4];
        if (stype == 0x1b) return ep;
        i += 5 + es_len;
    }
    return 0x100;
}

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: %s <enc.ts> <out.ts> [--pid 0x100]\n", argv[0]);
        return 1;
    }
    auto in = read_all(argv[1]);
    if (in.empty()) { std::fprintf(stderr, "cannot read %s\n", argv[1]); return 1; }
    uint16_t vpid = detect_video_pid(in);
    for (int i = 3; i + 1 < argc; i++) {
        if (std::string(argv[i]) == "--pid") vpid = (uint16_t)std::strtoul(argv[++i], nullptr, 0);
    }
    std::fprintf(stderr, "video PID = 0x%04x\n", vpid);
    auto out = cctv_h5e::decrypt_ts_live(in.data(), in.size(), vpid);
    std::ofstream of(argv[2], std::ios::binary);
    if (!of) { std::fprintf(stderr, "cannot write %s\n", argv[2]); return 1; }
    of.write(reinterpret_cast<const char*>(out.data()), (std::streamsize)out.size());
    std::fprintf(stderr, "ok: %zu -> %zu bytes\n", in.size(), out.size());
    return 0;
}
