// MD5 (RFC 1321) with OpenSSL's names. The engine needs only file checksums, not a crypto library.
#pragma once
#include <cstdint>
#include <cstring>
#include <cmath>
#define MD5_DIGEST_LENGTH 16
struct MD5_CTX { uint32_t s[4]; uint64_t n; unsigned char b[64]; };
namespace lantern_md5 {
inline void block(uint32_t* s, const unsigned char* p) {
    static const int r[64] = {7,12,17,22,7,12,17,22,7,12,17,22,7,12,17,22,5,9,14,20,5,9,14,20,5,9,14,20,5,9,14,20,4,11,16,23,4,11,16,23,4,11,16,23,4,11,16,23,6,10,15,21,6,10,15,21,6,10,15,21,6,10,15,21};
    uint32_t w[16]; std::memcpy(w, p, 64);
    uint32_t a = s[0], b = s[1], c = s[2], d = s[3];
    for (int i = 0; i < 64; ++i) {
        uint32_t f; int g;
        if (i < 16) { f = (b & c) | (~b & d); g = i; } else if (i < 32) { f = (d & b) | (~d & c); g = (5 * i + 1) & 15; }
        else if (i < 48) { f = b ^ c ^ d; g = (3 * i + 5) & 15; } else { f = c ^ (b | ~d); g = (7 * i) & 15; }
        const uint32_t k = (uint32_t) std::floor(std::fabs(std::sin((double) (i + 1))) * 4294967296.0);
        f += a + k + w[g]; a = d; d = c; c = b; b += (f << r[i]) | (f >> (32 - r[i]));
    }
    s[0] += a; s[1] += b; s[2] += c; s[3] += d;
}
}
inline int MD5_Init(MD5_CTX* c) { c->s[0] = 0x67452301; c->s[1] = 0xefcdab89; c->s[2] = 0x98badcfe; c->s[3] = 0x10325476; c->n = 0; return 1; }
inline int MD5_Update(MD5_CTX* c, const void* data, size_t len) {
    auto* p = (const unsigned char*) data;
    while (len) { size_t o = c->n & 63, t = 64 - o < len ? 64 - o : len; std::memcpy(c->b + o, p, t); c->n += t; p += t; len -= t; if ((c->n & 63) == 0) lantern_md5::block(c->s, c->b); }
    return 1;
}
inline int MD5_Final(unsigned char* out, MD5_CTX* c) {
    uint64_t bits = c->n * 8; unsigned char x = 0x80; MD5_Update(c, &x, 1); x = 0; while ((c->n & 63) != 56) MD5_Update(c, &x, 1);
    MD5_Update(c, &bits, 8); std::memcpy(out, c->s, 16); return 1;
}
