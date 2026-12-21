#pragma once

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <limits>
#include <stdexcept>
#include <string>
#include <unordered_map>
#include <vector>

namespace ocria::native {

struct TensorView {
    std::vector<int64_t> shape;
    std::vector<float> data;
    std::string storage_dtype;
    std::string compute_dtype;
};

struct LinearLayer {
    int64_t in_dim = 0;
    int64_t out_dim = 0;
    std::vector<float> weight;  // [out_dim, in_dim]
    std::vector<float> bias;    // [out_dim]

    void forward(const float* x, int64_t rows, float* y) const {
        for (int64_t r = 0; r < rows; ++r) {
            const float* xr = x + r * in_dim;
            float* yr = y + r * out_dim;
            int64_t o = 0;
            // 4-row output tiling cuts xr loads 4x while preserving exact inner i accumulation order.
            for (; o + 3 < out_dim; o += 4) {
                const float* w0 = weight.data() + (o + 0) * in_dim;
                const float* w1 = weight.data() + (o + 1) * in_dim;
                const float* w2 = weight.data() + (o + 2) * in_dim;
                const float* w3 = weight.data() + (o + 3) * in_dim;
                float a0 = bias.empty() ? 0.0f : bias[o + 0];
                float a1 = bias.empty() ? 0.0f : bias[o + 1];
                float a2 = bias.empty() ? 0.0f : bias[o + 2];
                float a3 = bias.empty() ? 0.0f : bias[o + 3];
                for (int64_t i = 0; i < in_dim; ++i) {
                    const float xv = xr[i];
                    a0 += xv * w0[i];
                    a1 += xv * w1[i];
                    a2 += xv * w2[i];
                    a3 += xv * w3[i];
                }
                yr[o + 0] = a0;
                yr[o + 1] = a1;
                yr[o + 2] = a2;
                yr[o + 3] = a3;
            }
            for (; o < out_dim; ++o) {
                const float* wo = weight.data() + o * in_dim;
                float acc = bias.empty() ? 0.0f : bias[o];
                for (int64_t i = 0; i < in_dim; ++i) {
                    acc += xr[i] * wo[i];
                }
                yr[o] = acc;
            }
        }
    }
};

struct LayerNormLayer {
    int64_t d = 0;
    std::vector<float> gamma;
    std::vector<float> beta;

    void forward(const float* x, int64_t rows, float* y) const {
        for (int64_t r = 0; r < rows; ++r) {
            const float* xr = x + r * d;
            float* yr = y + r * d;
            double sum = 0.0;
            for (int64_t k = 0; k < d; ++k) sum += static_cast<double>(xr[k]);
            double mean = sum / static_cast<double>(d);
            double var = 0.0;
            for (int64_t k = 0; k < d; ++k) {
                double diff = static_cast<double>(xr[k]) - mean;
                var += diff * diff;
            }
            double inv = 1.0 / std::sqrt(var / static_cast<double>(d) + 1e-5);
            for (int64_t k = 0; k < d; ++k) {
                yr[k] = static_cast<float>((static_cast<double>(xr[k]) - mean) * inv) * gamma[k] + beta[k];
            }
        }
    }
};

struct AxialBlockCpp {
    LayerNormLayer rn;
    LinearLayer ra_in;
    LinearLayer ra_out;
    LayerNormLayer cn;
    LinearLayer ca_in;
    LinearLayer ca_out;
    LayerNormLayer fn_norm;
    LinearLayer ff0;
    LinearLayer ff2;
    int64_t heads = 4;

    static void mha_1d(const LinearLayer& in_proj, const LinearLayer& out_proj, int64_t heads,
                       const float* x, int64_t len, int64_t d, float* out) {
        const int64_t hd = d / heads;
        const float scale = 1.0f / std::sqrt(static_cast<float>(hd));
        std::vector<float> qkv(static_cast<size_t>(len * 3 * d));
        in_proj.forward(x, len, qkv.data());

        std::vector<float> ctx(static_cast<size_t>(len * d), 0.0f);
        std::vector<float> scores(static_cast<size_t>(len * len));
        for (int64_t h = 0; h < heads; ++h) {
            for (int64_t i = 0; i < len; ++i) {
                const float* qi = qkv.data() + i * (3 * d) + h * hd;
                float mx = -std::numeric_limits<float>::infinity();
                for (int64_t j = 0; j < len; ++j) {
                    const float* kj = qkv.data() + j * (3 * d) + d + h * hd;
                    float dot = 0.0f;
                    for (int64_t k = 0; k < hd; ++k) dot += qi[k] * kj[k];
                    dot *= scale;
                    scores[static_cast<size_t>(i * len + j)] = dot;
                    if (dot > mx) mx = dot;
                }
                double z = 0.0;
                for (int64_t j = 0; j < len; ++j) {
                    float e = std::exp(scores[static_cast<size_t>(i * len + j)] - mx);
                    scores[static_cast<size_t>(i * len + j)] = e;
                    z += e;
                }
                const float inv_z = static_cast<float>(1.0 / z);
                for (int64_t j = 0; j < len; ++j) {
                    const float w = scores[static_cast<size_t>(i * len + j)] * inv_z;
                    const float* vj = qkv.data() + j * (3 * d) + 2 * d + h * hd;
                    float* dst = ctx.data() + i * d + h * hd;
                    for (int64_t k = 0; k < hd; ++k) dst[k] += w * vj[k];
                }
            }
        }
        out_proj.forward(ctx.data(), len, out);
    }

    void forward(std::vector<float>& x, int64_t n_rows, int64_t n_cols, int64_t d) const {
        const int64_t total = n_rows * n_cols;
        std::vector<float> h(static_cast<size_t>(total * d));

        rn.forward(x.data(), total, h.data());
        std::vector<float> row_out(static_cast<size_t>(n_cols * d));
        for (int64_t r = 0; r < n_rows; ++r) {
            const int64_t off = r * n_cols * d;
            mha_1d(ra_in, ra_out, heads, h.data() + off, n_cols, d, row_out.data());
            for (int64_t i = 0; i < n_cols * d; ++i) x[static_cast<size_t>(off + i)] += row_out[static_cast<size_t>(i)];
        }

        cn.forward(x.data(), total, h.data());
        std::vector<float> col_in(static_cast<size_t>(n_rows * d));
        std::vector<float> col_out(static_cast<size_t>(n_rows * d));
        for (int64_t c = 0; c < n_cols; ++c) {
            for (int64_t r = 0; r < n_rows; ++r) {
                std::memcpy(col_in.data() + r * d, h.data() + (r * n_cols + c) * d, static_cast<size_t>(d) * sizeof(float));
            }
            mha_1d(ca_in, ca_out, heads, col_in.data(), n_rows, d, col_out.data());
            for (int64_t r = 0; r < n_rows; ++r) {
                float* dst = x.data() + (r * n_cols + c) * d;
                const float* src = col_out.data() + r * d;
                for (int64_t k = 0; k < d; ++k) dst[k] += src[k];
            }
        }

        fn_norm.forward(x.data(), total, h.data());
        std::vector<float> mid(static_cast<size_t>(total * ff0.out_dim));
        std::vector<float> f_out(static_cast<size_t>(total * d));
        ff0.forward(h.data(), total, mid.data());
        for (float& v : mid) v = std::max(0.0f, v);
        ff2.forward(mid.data(), total, f_out.data());
        for (size_t i = 0; i < x.size(); ++i) x[i] += f_out[i];
    }
};

inline uint16_t read_u16_le(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

inline uint32_t read_u32_le(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) | (static_cast<uint32_t>(p[3]) << 24);
}

// Exact IEEE 754 binary16 -> binary32 decode (handles normals, subnormals, zero, inf, NaN)
inline float fp16_to_fp32(uint16_t h) {
    const uint32_t sign = static_cast<uint32_t>(h & 0x8000u) << 16;
    const uint32_t exp = (h >> 10) & 0x1Fu;
    const uint32_t mant = h & 0x03FFu;
    uint32_t out = 0;
    if (exp == 0) {
        if (mant == 0) {
            out = sign;
        } else {
            uint32_t m = mant;
            int32_t e = -14;
            while ((m & 0x0400u) == 0) {
                m <<= 1;
                --e;
            }
            m &= 0x03FFu;
            out = sign | (static_cast<uint32_t>(e + 127) << 23) | (m << 13);
        }
    } else if (exp == 31) {
        out = sign | 0x7F800000u | (mant << 13);
    } else {
        out = sign | ((exp + 112u) << 23) | (mant << 13);
    }
    float f = 0.0f;
    std::memcpy(&f, &out, sizeof(float));
    return f;
}

inline size_t find_json_value_start(const std::string& scope, const std::string& key) {
    const std::string needle = "\"" + key + "\"";
    size_t search = 0;
    while (search < scope.size()) {
        size_t pos = scope.find(needle, search);
        if (pos == std::string::npos) return std::string::npos;
        size_t after = pos + needle.size();
        while (after < scope.size() && (scope[after] == ' ' || scope[after] == '\t' || scope[after] == '\r' || scope[after] == '\n')) {
            ++after;
        }
        if (after < scope.size() && scope[after] == ':') {
            ++after;
            while (after < scope.size() && (scope[after] == ' ' || scope[after] == '\t' || scope[after] == '\r' || scope[after] == '\n')) {
                ++after;
            }
            return after;
        }
        search = pos + 1;
    }
    return std::string::npos;
}

inline int64_t find_json_int(const std::string& scope, const std::string& key, int64_t def) {
    size_t pos = find_json_value_start(scope, key);
    if (pos == std::string::npos || pos >= scope.size()) return def;
    char* endp = nullptr;
    errno = 0;
    long long v = std::strtoll(scope.c_str() + pos, &endp, 10);
    if (errno != 0 || endp == scope.c_str() + pos) return def;
    return static_cast<int64_t>(v);
}

inline std::string find_json_str(const std::string& scope, const std::string& key, const std::string& def) {
    size_t pos = find_json_value_start(scope, key);
    if (pos == std::string::npos || pos >= scope.size() || scope[pos] != '"') return def;
    std::string out;
    for (size_t i = pos + 1; i < scope.size(); ++i) {
        char c = scope[i];
        if (c == '\\' && i + 1 < scope.size()) {
            char next = scope[++i];
            switch (next) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                default: out.push_back(next); break;
            }
        } else if (c == '"') {
            return out;
        } else {
            out.push_back(c);
        }
    }
    return def;
}

// Loads `TNET` (FP32), `TN16` (FP16), or `TNMX` (mixed INT8-per-row / FP16 / FP32) strictly with bounds checks.
inline std::unordered_map<std::string, TensorView> load_axial_archive(
    const std::string& path,
    std::string& format_out,
    int64_t& heads_out,
    int64_t& d_out,
    int64_t& layers_out) {
    std::ifstream f(path, std::ios::binary | std::ios::ate);
    if (!f) throw std::runtime_error("Cannot open axial archive: " + path);
    const std::streampos end_pos = f.tellg();
    if (end_pos < 8 || end_pos > static_cast<std::streampos>(128LL * 1024 * 1024)) {
        throw std::runtime_error("Invalid or oversized axial archive: " + path);
    }
    const size_t fsize = static_cast<size_t>(end_pos);
    f.seekg(0);
    std::vector<uint8_t> raw(fsize);
    if (!f.read(reinterpret_cast<char*>(raw.data()), static_cast<std::streamsize>(fsize)) ||
        static_cast<size_t>(f.gcount()) != fsize) {
        throw std::runtime_error("Failed reading axial archive: " + path);
    }

    const bool is_tnet = (std::memcmp(raw.data(), "TNET", 4) == 0);
    const bool is_tn16 = (std::memcmp(raw.data(), "TN16", 4) == 0);
    const bool is_tnmx = (std::memcmp(raw.data(), "TNMX", 4) == 0);
    if (!is_tnet && !is_tn16 && !is_tnmx) {
        throw std::runtime_error("Unsupported axial archive magic (expected TNET/TN16/TNMX): " + path);
    }
    format_out = is_tnet ? "TNET" : (is_tn16 ? "TN16" : "TNMX");

    const uint32_t hlen = read_u32_le(raw.data() + 4);
    if (hlen > fsize - 8) throw std::runtime_error("Header exceeds archive size");
    const std::string hdr(reinterpret_cast<const char*>(raw.data() + 8), hlen);
    const uint8_t* payload = raw.data() + 8 + hlen;
    const size_t payload_len = fsize - (8 + hlen);

    size_t ax_pos = hdr.find("\"axial\"");
    std::string ax_scope = ax_pos == std::string::npos ? hdr : hdr.substr(ax_pos, std::min<size_t>(160, hdr.size() - ax_pos));
    d_out = find_json_int(ax_scope, "d", 128);
    layers_out = find_json_int(ax_scope, "layers", 2);
    heads_out = find_json_int(ax_scope, "heads", 4);
    if (d_out <= 0 || layers_out <= 0 || layers_out > 64 || heads_out <= 0 || (d_out % heads_out) != 0) {
        throw std::runtime_error("Invalid axial hyperparameters in header");
    }

    size_t tpos = hdr.find("\"tensors\"");
    if (tpos == std::string::npos) throw std::runtime_error("Missing tensors array");
    size_t cur = hdr.find('[', tpos);
    if (cur == std::string::npos) throw std::runtime_error("Malformed tensors array");

    std::unordered_map<std::string, TensorView> out;
    while (true) {
        size_t obj_b = hdr.find('{', cur);
        if (obj_b == std::string::npos) break;
        size_t obj_e = hdr.find('}', obj_b);
        if (obj_e == std::string::npos) throw std::runtime_error("Unterminated tensor entry");
        const std::string obj = hdr.substr(obj_b, obj_e - obj_b + 1);
        cur = obj_e + 1;

        std::string name = find_json_str(obj, "name", "");
        if (name.empty()) continue;

        size_t s_k = obj.find("\"shape\"");
        if (s_k == std::string::npos) throw std::runtime_error("Missing shape for " + name);
        size_t sb = obj.find('[', s_k);
        if (sb == std::string::npos) throw std::runtime_error("Malformed shape for " + name);
        size_t se = obj.find(']', sb);
        if (se == std::string::npos || se <= sb) throw std::runtime_error("Unterminated shape for " + name);
        std::string s_str = obj.substr(sb + 1, se - sb - 1);
        std::vector<int64_t> shape;
        size_t numel = 1;
        size_t p = 0;
        while (p < s_str.size()) {
            while (p < s_str.size() && (s_str[p] == ' ' || s_str[p] == ',')) ++p;
            if (p >= s_str.size()) break;
            char* endp = nullptr;
            errno = 0;
            int64_t val = std::strtoll(s_str.c_str() + p, &endp, 10);
            if (errno != 0 || endp == s_str.c_str() + p || val <= 0) {
                throw std::runtime_error("Invalid dim in shape for " + name);
            }
            const size_t uval = static_cast<size_t>(val);
            if (numel > (std::numeric_limits<size_t>::max() / uval) ||
                numel * uval > static_cast<size_t>(16 * 1024 * 1024)) {
                throw std::runtime_error("Tensor numel overflow for " + name);
            }
            shape.push_back(val);
            numel *= uval;
            p = static_cast<size_t>(endp - s_str.c_str());
        }
        if (shape.empty()) throw std::runtime_error("Empty shape for " + name);

        TensorView tv;
        tv.shape = shape;
        tv.data.resize(numel);

        if (is_tnet || is_tn16) {
            const int64_t raw_off_i = find_json_int(obj, "offset", 0);
            if (raw_off_i < 0) throw std::runtime_error("Negative offset for " + name);
            const size_t raw_off = static_cast<size_t>(raw_off_i);
            size_t byte_off = raw_off;
            if (is_tn16) {
                if (obj.find("\"f16_offset\"") != std::string::npos) {
                    const int64_t f16_off_i = find_json_int(obj, "f16_offset", -1);
                    if (f16_off_i < 0) throw std::runtime_error("Negative f16_offset for " + name);
                    byte_off = static_cast<size_t>(f16_off_i);
                } else {
                    byte_off = raw_off / 2;
                }
            }
            const size_t elem_bytes = is_tn16 ? 2 : 4;
            if (numel > payload_len / elem_bytes || byte_off > payload_len - numel * elem_bytes) {
                throw std::runtime_error("Out of bounds tensor: " + name);
            }
            if (is_tnet) {
                std::memcpy(tv.data.data(), payload + byte_off, numel * sizeof(float));
                tv.storage_dtype = "float32";
            } else {
                for (size_t i = 0; i < numel; ++i) {
                    tv.data[i] = fp16_to_fp32(read_u16_le(payload + byte_off + i * 2));
                }
                tv.storage_dtype = "float16";
            }
            tv.compute_dtype = find_json_str(hdr, "compute_dtype", "float32");
        } else {
            // TNMX container
            const std::string sdt = find_json_str(obj, "storage_dtype", "float32");
            tv.storage_dtype = sdt;
            tv.compute_dtype = find_json_str(obj, "compute_dtype", "float32");
            const int64_t off_i = find_json_int(obj, "offset", -1);
            const int64_t blen_i = find_json_int(obj, "byte_len", -1);
            if (off_i < 0 || blen_i < 0) throw std::runtime_error("Negative TNMX offset/len for " + name);
            const size_t off = static_cast<size_t>(off_i);
            const size_t blen = static_cast<size_t>(blen_i);
            if (off > payload_len || blen > payload_len - off) throw std::runtime_error("TNMX data OOB for " + name);

            if (sdt == "float32") {
                if (blen != numel * 4) throw std::runtime_error("TNMX f32 length mismatch for " + name);
                std::memcpy(tv.data.data(), payload + off, blen);
            } else if (sdt == "float16") {
                if (blen != numel * 2) throw std::runtime_error("TNMX f16 length mismatch for " + name);
                for (size_t i = 0; i < numel; ++i) {
                    tv.data[i] = fp16_to_fp32(read_u16_le(payload + off + i * 2));
                }
            } else if (sdt == "int8_per_row") {
                if (blen != numel || shape.size() < 2) throw std::runtime_error("TNMX int8_per_row invalid for " + name);
                const int64_t axis = find_json_int(obj, "quant_axis", 0);
                if (axis != 0) throw std::runtime_error("TNMX currently expects quant_axis=0 for " + name);
                const size_t n_rows = static_cast<size_t>(shape[0]);
                const size_t row_stride = numel / n_rows;
                const int64_t s_off_i = find_json_int(obj, "scale_offset", -1);
                const int64_t s_len_i = find_json_int(obj, "scale_len", -1);
                if (s_off_i < 0 || s_len_i < 0) throw std::runtime_error("TNMX negative scale offset/len for " + name);
                const size_t s_off = static_cast<size_t>(s_off_i);
                const size_t s_len = static_cast<size_t>(s_len_i);
                if (s_len != n_rows * 4 || s_off > payload_len || s_len > payload_len - s_off) {
                    throw std::runtime_error("TNMX scale OOB for " + name);
                }
                const int64_t z_off_i = find_json_int(obj, "zp_offset", 0);
                const int64_t z_len_i = find_json_int(obj, "zp_len", 0);
                const bool has_zp = (z_off_i >= 0 && z_len_i >= 0 &&
                    static_cast<size_t>(z_len_i) == n_rows &&
                    static_cast<size_t>(z_off_i) <= payload_len &&
                    static_cast<size_t>(z_len_i) <= payload_len - static_cast<size_t>(z_off_i));
                const int8_t* qptr = reinterpret_cast<const int8_t*>(payload + off);
                const int8_t* zptr = has_zp ? reinterpret_cast<const int8_t*>(payload + static_cast<size_t>(z_off_i)) : nullptr;
                for (size_t r = 0; r < n_rows; ++r) {
                    float scale = 0.0f;
                    std::memcpy(&scale, payload + s_off + r * 4, sizeof(float));
                    if (!std::isfinite(scale) || scale <= 0.0f) throw std::runtime_error("Invalid scale in " + name);
                    const float zp = has_zp ? static_cast<float>(zptr[r]) : 0.0f;
                    for (size_t c = 0; c < row_stride; ++c) {
                        const size_t idx = r * row_stride + c;
                        tv.data[idx] = (static_cast<float>(qptr[idx]) - zp) * scale;
                    }
                }
            } else {
                throw std::runtime_error("Unknown TNMX storage_dtype: " + sdt);
            }
        }

        for (float v : tv.data) {
            if (!std::isfinite(v)) throw std::runtime_error("Non-finite decoded value in " + name);
        }
        out.emplace(std::move(name), std::move(tv));
    }
    return out;
}

class AxialGridHeadCpp {
  public:
    std::string loaded_format;
    int64_t input_dim() const { return cell_proj_.in_dim; }

    void load(const std::string& archive_path) {
        int64_t heads = 4, d = 128, layers = 2;
        auto ts = load_axial_archive(archive_path, loaded_format, heads, d, layers);
        d_ = d;

        auto make_lin = [&](const std::string& w_key, const std::string& b_key) {
            const auto& wt = ts.at(w_key);
            const auto& bt = ts.at(b_key);
            if (wt.shape.size() != 2 || bt.shape.size() != 1 || bt.shape[0] != wt.shape[0]) {
                throw std::runtime_error("Invalid linear layer shape for " + w_key);
            }
            LinearLayer l;
            l.out_dim = wt.shape[0];
            l.in_dim = wt.shape[1];
            l.weight = wt.data;
            l.bias = bt.data;
            return l;
        };
        auto make_ln = [&](const std::string& w_key, const std::string& b_key) {
            const auto& wt = ts.at(w_key);
            const auto& bt = ts.at(b_key);
            if (wt.shape.size() != 1 || bt.shape.size() != 1 || wt.shape[0] != bt.shape[0] || wt.shape[0] != d_) {
                throw std::runtime_error("Invalid LayerNorm shape for " + w_key);
            }
            LayerNormLayer ln;
            ln.d = wt.shape[0];
            ln.gamma = wt.data;
            ln.beta = bt.data;
            return ln;
        };

        cell_proj_ = make_lin("axial.cell_proj.weight", "axial.cell_proj.bias");
        if (cell_proj_.out_dim != d_ || cell_proj_.in_dim <= 0) {
            throw std::runtime_error("Invalid cell_proj dimensions");
        }
        blocks_.resize(static_cast<size_t>(layers));
        for (int64_t i = 0; i < layers; ++i) {
            std::string p = "axial.blocks." + std::to_string(i);
            auto& b = blocks_[static_cast<size_t>(i)];
            b.heads = heads;
            b.rn = make_ln(p + ".rn.weight", p + ".rn.bias");
            b.ra_in = make_lin(p + ".ra.in_proj_weight", p + ".ra.in_proj_bias");
            b.ra_out = make_lin(p + ".ra.out_proj.weight", p + ".ra.out_proj.bias");
            b.cn = make_ln(p + ".cn.weight", p + ".cn.bias");
            b.ca_in = make_lin(p + ".ca.in_proj_weight", p + ".ca.in_proj_bias");
            b.ca_out = make_lin(p + ".ca.out_proj.weight", p + ".ca.out_proj.bias");
            b.fn_norm = make_ln(p + ".fn.weight", p + ".fn.bias");
            b.ff0 = make_lin(p + ".ff.0.weight", p + ".ff.0.bias");
            b.ff2 = make_lin(p + ".ff.2.weight", p + ".ff.2.bias");
            if (b.ra_in.in_dim != d_ || b.ra_in.out_dim != 3 * d_ || b.ra_out.in_dim != d_ || b.ra_out.out_dim != d_ ||
                b.ca_in.in_dim != d_ || b.ca_in.out_dim != 3 * d_ || b.ca_out.in_dim != d_ || b.ca_out.out_dim != d_ ||
                b.ff0.in_dim != d_ || b.ff2.in_dim != b.ff0.out_dim || b.ff2.out_dim != d_) {
                throw std::runtime_error("Incompatible axial block dimensions at layer " + std::to_string(i));
            }
        }
        merge_r_ = make_lin("axial.merge_r.weight", "axial.merge_r.bias");
        merge_d_ = make_lin("axial.merge_d.weight", "axial.merge_d.bias");
        hdr_ = make_lin("axial.hdr.weight", "axial.hdr.bias");
        if (merge_r_.in_dim != 2 * d_ || merge_d_.in_dim != 2 * d_ || hdr_.in_dim != d_) {
            throw std::runtime_error("Incompatible axial output head dimensions");
        }
    }

    void forward(const float* grid_feats, int64_t n_rows, int64_t n_cols,
                 std::vector<float>& mr, std::vector<float>& md, std::vector<float>& hd) const {
        const int64_t total = n_rows * n_cols;
        std::vector<float> h(static_cast<size_t>(total * d_));
        cell_proj_.forward(grid_feats, total, h.data());
        for (const auto& blk : blocks_) blk.forward(h, n_rows, n_cols, d_);

        const int64_t nr = n_rows * (n_cols - 1);
        std::vector<float> cat_r(static_cast<size_t>(nr * 2 * d_));
        for (int64_t r = 0; r < n_rows; ++r) {
            for (int64_t c = 0; c < n_cols - 1; ++c) {
                float* dst = cat_r.data() + (r * (n_cols - 1) + c) * 2 * d_;
                std::memcpy(dst, h.data() + (r * n_cols + c) * d_, static_cast<size_t>(d_) * sizeof(float));
                std::memcpy(dst + d_, h.data() + (r * n_cols + c + 1) * d_, static_cast<size_t>(d_) * sizeof(float));
            }
        }
        mr.resize(static_cast<size_t>(nr));
        merge_r_.forward(cat_r.data(), nr, mr.data());

        const int64_t nd = (n_rows - 1) * n_cols;
        std::vector<float> cat_d(static_cast<size_t>(nd * 2 * d_));
        for (int64_t r = 0; r < n_rows - 1; ++r) {
            for (int64_t c = 0; c < n_cols; ++c) {
                float* dst = cat_d.data() + (r * n_cols + c) * 2 * d_;
                std::memcpy(dst, h.data() + (r * n_cols + c) * d_, static_cast<size_t>(d_) * sizeof(float));
                std::memcpy(dst + d_, h.data() + ((r + 1) * n_cols + c) * d_, static_cast<size_t>(d_) * sizeof(float));
            }
        }
        md.resize(static_cast<size_t>(nd));
        merge_d_.forward(cat_d.data(), nd, md.data());

        hd.resize(static_cast<size_t>(total));
        hdr_.forward(h.data(), total, hd.data());
    }

  private:
    int64_t d_ = 128;
    LinearLayer cell_proj_;
    std::vector<AxialBlockCpp> blocks_;
    LinearLayer merge_r_;
    LinearLayer merge_d_;
    LinearLayer hdr_;
};

}  // namespace ocria::native
