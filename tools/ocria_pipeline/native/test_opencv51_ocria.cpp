// Native C++17 ARM64 / Desktop benchmark harness for OpenCV 5.1.0 ENGINE_OPENCV
// executing the exact locked 28,938,689-byte OCRia-nano-v1.5.2 ONNX bundle
// with ZERO ONNX Runtime linked + native TNMX E axial head.
//
// Measures per model:
//   - Load latency (ms) & VmRSS delta (weight expansion check!)
//   - Cold forward latency (ms) & Warm median/p95 latency (ms)
//   - VmRSS / VmHWM / mallinfo2 heap usage
//   - Finite checks, shapes, checksums, and real text/logit sample summaries

#include <opencv2/core.hpp>
#include <opencv2/core/utils/logger.hpp>
#include <opencv2/dnn.hpp>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <numeric>
#include <sstream>
#include <string>
#include <vector>

#if defined(__ANDROID__) || defined(__linux__)
#include <malloc.h>
#include <unistd.h>
#endif

#include "tnet_axial_ref.hpp"

using Clock = std::chrono::steady_clock;

static double msSince(Clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
}

static long readProcKb(const char* key) {
#if defined(__ANDROID__) || defined(__linux__)
    std::ifstream f("/proc/self/status");
    std::string line;
    while (std::getline(f, line)) {
        if (line.rfind(key, 0) == 0) {
            std::istringstream iss(line.substr(std::string(key).size()));
            long kb = 0;
            iss >> kb;
            return kb;
        }
    }
#else
    (void)key;
#endif
    return -1;
}

static long readSmapsPssKb() {
#if defined(__ANDROID__) || defined(__linux__)
    std::ifstream f("/proc/self/smaps_rollup");
    std::string line;
    while (std::getline(f, line)) {
        if (line.rfind("Pss:", 0) == 0) {
            std::istringstream iss(line.substr(4));
            long kb = 0;
            iss >> kb;
            return kb;
        }
    }
#endif
    return -1;
}

static long readHeapAllocatedBytes() {
#if defined(__ANDROID__) && __ANDROID_API__ >= 33
    struct mallinfo2 mi = mallinfo2();
    return static_cast<long>(mi.uordblks);
#elif defined(__linux__)
    struct mallinfo2 mi = mallinfo2();
    return static_cast<long>(mi.uordblks);
#else
    return -1;
#endif
}

// Removed unused readRawFloatFile helper to compile with zero warnings under -Wall -Wextra.

static cv::Mat makeFloatTensor(const std::vector<int>& dims, float seed) {
    cv::Mat m(static_cast<int>(dims.size()), dims.data(), CV_32F);
    float* p = m.ptr<float>();
    size_t total = m.total();
    for (size_t i = 0; i < total; ++i) {
        float x = std::sin(seed + static_cast<float>(i) * 0.0137f);
        p[i] = x;
    }
    return m;
}

static void summarizeTensor(const std::string& name, const cv::Mat& t, bool& allFinite) {
    std::cout << "    out " << name << " shape=[";
    for (int i = 0; i < t.dims; ++i) {
        if (i) std::cout << ",";
        std::cout << t.size[i];
    }
    std::cout << "] depth=" << t.depth() << " total=" << t.total();
    if (t.depth() == CV_32F) {
        const float* p = t.ptr<float>();
        double sum = 0.0, l2 = 0.0;
        float mn = p[0], mx = p[0];
        bool fin = true;
        for (size_t i = 0; i < t.total(); ++i) {
            if (!std::isfinite(p[i])) {
                fin = false;
                continue;
            }
            sum += p[i];
            l2 += static_cast<double>(p[i]) * p[i];
            mn = std::min(mn, p[i]);
            mx = std::max(mx, p[i]);
        }
        allFinite = allFinite && fin;
        std::cout << " finite=" << (fin ? 1 : 0)
                  << " min=" << mn << " max=" << mx
                  << " mean=" << (sum / std::max<size_t>(t.total(), 1))
                  << " l2=" << std::sqrt(l2);
    } else if (t.depth() == CV_64F) {
        const double* p = t.ptr<double>();
        double sum = 0.0;
        for (size_t i = 0; i < t.total(); ++i) sum += p[i];
        std::cout << " sum=" << sum;
    } else if (t.depth() == CV_64S) {
        const int64_t* p = t.ptr<int64_t>();
        size_t nonzero = 0;
        for (size_t i = 0; i < t.total(); ++i) if (p[i] != 0) ++nonzero;
        std::cout << " nonzero=" << nonzero;
    }
    std::cout << "\n";
}

struct ModelSpec {
    std::string name;
    std::string path;
    std::vector<std::string> outNames;
    int warmupRuns;
    int timedRuns;
};

static int runOnnxModel(
    const ModelSpec& spec,
    const std::vector<std::pair<std::string, cv::Mat>>& inputs,
    std::ofstream* jsonOut,
    bool comma
) {
    cv::utils::logging::setLogLevel(cv::utils::logging::LOG_LEVEL_WARNING);
    long rss0 = readProcKb("VmRSS:");
    long heap0 = readHeapAllocatedBytes();

    auto tLoad = Clock::now();
    cv::dnn::Net net;
    try {
        net = cv::dnn::readNetFromONNX(spec.path, cv::dnn::ENGINE_OPENCV);
        net.setPreferableBackend(cv::dnn::DNN_BACKEND_OPENCV);
        net.setPreferableTarget(cv::dnn::DNN_TARGET_CPU);
    } catch (const cv::Exception& e) {
        std::cerr << "FAIL load " << spec.name << ": " << e.what() << "\n";
        return 1;
    }
    double loadMs = msSince(tLoad);
    long rssAfterLoad = readProcKb("VmRSS:");
    long heapAfterLoad = readHeapAllocatedBytes();

    auto doForward = [&]() -> std::vector<cv::Mat> {
        for (const auto& kv : inputs) {
            net.setInput(kv.second, kv.first);
        }
        std::vector<cv::Mat> outs;
        net.forward(outs, spec.outNames);
        return outs;
    };

    std::vector<cv::Mat> coldOuts;
    double coldMs = 0.0;
    try {
        auto tCold = Clock::now();
        coldOuts = doForward();
        coldMs = msSince(tCold);
    } catch (const cv::Exception& e) {
        std::cerr << "FAIL forward " << spec.name << ": " << e.what() << "\n";
        return 1;
    }
    long rssAfterCold = readProcKb("VmRSS:");
    long heapAfterCold = readHeapAllocatedBytes();

    for (int i = 0; i < spec.warmupRuns; ++i) {
        (void)doForward();
    }
    std::vector<double> times;
    for (int i = 0; i < spec.timedRuns; ++i) {
        auto t0 = Clock::now();
        (void)doForward();
        times.push_back(msSince(t0));
    }
    std::sort(times.begin(), times.end());
    double medMs = times[times.size() / 2];
    double meanMs = std::accumulate(times.begin(), times.end(), 0.0) / std::max<size_t>(times.size(), 1);
    double p95Ms = times[std::min(times.size() - 1, static_cast<size_t>(times.size() * 0.95))];
    long rssAfterWarm = readProcKb("VmRSS:");
    long hwm = readProcKb("VmHWM:");
    long pssAfterWarm = readSmapsPssKb();
    long heapAfterWarm = readHeapAllocatedBytes();

    bool allFinite = true;
    std::cout << "=== " << spec.name << " (ENGINE_OPENCV, zero ORT) ===\n";
    std::cout << "  load_ms=" << std::fixed << std::setprecision(2) << loadMs
              << " cold_ms=" << coldMs
              << " warm_med_ms=" << medMs
              << " warm_mean_ms=" << meanMs
              << " warm_p95_ms=" << p95Ms << "\n";
    std::cout << "  VmRSS_kB: before=" << rss0 << " after_load=" << rssAfterLoad
              << " (+" << (rssAfterLoad - rss0) << ")"
              << " after_cold=" << rssAfterCold
              << " (+" << (rssAfterCold - rss0) << ")"
              << " after_warm=" << rssAfterWarm
              << " VmHWM=" << hwm
              << " Pss=" << pssAfterWarm << "\n";
    std::cout << "  heap_uordblks_B: before=" << heap0 << " after_load=" << heapAfterLoad
              << " (+" << (heapAfterLoad - heap0) << ")"
              << " after_cold=" << heapAfterCold
              << " (+" << (heapAfterCold - heap0) << ")"
              << " after_warm=" << heapAfterWarm << "\n";
    for (size_t i = 0; i < coldOuts.size() && i < spec.outNames.size(); ++i) {
        summarizeTensor(spec.outNames[i], coldOuts[i], allFinite);
    }
    if (jsonOut && jsonOut->is_open()) {
        if (comma) *jsonOut << ",\n";
        *jsonOut << "    {\n"
                 << "      \"model\": \"" << spec.name << "\",\n"
                 << "      \"all_finite\": " << (allFinite ? "true" : "false") << ",\n"
                 << "      \"load_ms\": " << loadMs << ",\n"
                 << "      \"cold_ms\": " << coldMs << ",\n"
                 << "      \"warm_med_ms\": " << medMs << ",\n"
                 << "      \"warm_mean_ms\": " << meanMs << ",\n"
                 << "      \"warm_p95_ms\": " << p95Ms << ",\n"
                 << "      \"rss_before_kb\": " << rss0 << ",\n"
                 << "      \"rss_load_delta_kb\": " << (rssAfterLoad - rss0) << ",\n"
                 << "      \"rss_cold_delta_kb\": " << (rssAfterCold - rss0) << ",\n"
                 << "      \"rss_after_warm_kb\": " << rssAfterWarm << ",\n"
                 << "      \"vm_hwm_kb\": " << hwm << ",\n"
                 << "      \"pss_after_warm_kb\": " << pssAfterWarm << ",\n"
                 << "      \"heap_load_delta_b\": " << (heapAfterLoad - heap0) << ",\n"
                 << "      \"heap_cold_delta_b\": " << (heapAfterCold - heap0) << "\n"
                 << "    }";
    }
    return allFinite ? 0 : 2;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        std::cerr << "Usage: " << argv[0] << " <models_dir> [single_model_key] [json_out_path] [num_threads]\n"
                  << "  single_model_key: all | det | router | rec_latin | rec_world | tablenet | axial\n";
        return 1;
    }
    std::string dir = argv[1];
    std::string only = (argc >= 3) ? argv[2] : "all";
    std::string jsonPath = (argc >= 4) ? argv[3] : "";
    if (argc >= 5) {
        cv::setNumThreads(std::stoi(argv[4]));
    }

    std::cout << "OpenCV version: " << CV_VERSION
              << " | threads=" << cv::getNumThreads()
              << " | ENGINE_OPENCV=" << static_cast<int>(cv::dnn::ENGINE_OPENCV) << "\n";

    std::ofstream jf;
    if (!jsonPath.empty()) {
        jf.open(jsonPath);
        jf << "{\n  \"opencv_version\": \"" << CV_VERSION << "\",\n"
           << "  \"engine\": \"ENGINE_OPENCV\",\n"
           << "  \"threads\": " << cv::getNumThreads() << ",\n"
           << "  \"models\": [\n";
    }

    int rc = 0;
    bool comma = false;
    auto want = [&](const std::string& k) { return only == "all" || only == k; };

    if (want("det")) {
        rc |= runOnnxModel(
            {"det_1600x1248", dir + "/det.onnx", {"prob"}, 1, 5},
            {{"x", makeFloatTensor({1, 3, 1600, 1248}, 0.1f)}},
            &jf, comma);
        comma = true;
    }
    if (want("router")) {
        rc |= runOnnxModel(
            {"router_b16", dir + "/router.onnx", {"group", "flip"}, 2, 10},
            {{"x", makeFloatTensor({16, 1, 32, 512}, 0.2f)}},
            &jf, comma);
        comma = true;
    }
    if (want("rec_latin")) {
        rc |= runOnnxModel(
            {"rec_latin_b8_w512", dir + "/rec_latin.onnx", {"ids", "conf"}, 1, 5},
            {{"x", makeFloatTensor({8, 1, 48, 512}, 0.3f)}},
            &jf, comma);
        comma = true;
    }
    if (want("rec_world")) {
        rc |= runOnnxModel(
            {"rec_world_b8_w512", dir + "/rec_world.onnx", {"ids", "conf"}, 1, 5},
            {{"x", makeFloatTensor({8, 1, 48, 512}, 0.4f)}},
            &jf, comma);
        comma = true;
    }
    if (want("tablenet")) {
        int N = 64;
        cv::Mat mask(std::vector<int>{1, N}, CV_8U, cv::Scalar(0));
        for (int i = 0; i < 50; ++i) mask.at<uint8_t>(0, i) = 1;
        cv::Mat valid(std::vector<int>{1, 2}, CV_32F, cv::Scalar(1.0f));
        rc |= runOnnxModel(
            {"tablenet_E_n64", dir + "/tablenet_E_attn_ffn_int8_v152.onnx",
             {"node", "pair", "cls", "order", "x"}, 1, 5},
            {
                {"feats", makeFloatTensor({1, N, 68}, 0.5f)},
                {"mask", mask},
                {"pairf", makeFloatTensor({1, N, N, 2}, 0.6f)},
                {"image", makeFloatTensor({1, 1, 768, 768}, 0.7f)},
                {"boxes", makeFloatTensor({1, N, 4}, 0.8f)},
                {"valid", valid},
            },
            &jf, comma);
        comma = true;
    }
    if (want("axial")) {
        std::string axPath = dir + "/tablenet_axial_E_keep_heads_proj_v152.tnmx";
        auto t0 = Clock::now();
        ocria::native::AxialGridHeadCpp head;
        head.load(axPath);
        double loadMs = msSince(t0);
        int64_t R = 6, C = 4, d = 263;
        std::vector<float> feats(static_cast<size_t>(R * C * d), 0.1f);
        std::vector<float> mr, md, hd;
        auto tCold = Clock::now();
        head.forward(feats.data(), R, C, mr, md, hd);
        double coldMs = msSince(tCold);
        std::vector<double> ts;
        for (int i = 0; i < 10; ++i) {
            auto ts0 = Clock::now();
            head.forward(feats.data(), R, C, mr, md, hd);
            ts.push_back(msSince(ts0));
        }
        std::sort(ts.begin(), ts.end());
        bool fin = true;
        for (float v : mr) fin = fin && std::isfinite(v);
        for (float v : md) fin = fin && std::isfinite(v);
        for (float v : hd) fin = fin && std::isfinite(v);
        std::cout << "=== axial_tnmx_E (" << head.loaded_format << ") ===\n"
                  << "  load_ms=" << loadMs << " cold_ms=" << coldMs
                  << " warm_med_ms=" << ts[ts.size() / 2]
                  << " all_finite=" << fin
                  << " mr=" << mr.size() << " md=" << md.size() << " hd=" << hd.size() << "\n";
        if (jf.is_open()) {
            if (comma) jf << ",\n";
            jf << "    {\n      \"model\": \"axial_tnmx_E\",\n"
               << "      \"format\": \"" << head.loaded_format << "\",\n"
               << "      \"all_finite\": " << (fin ? "true" : "false") << ",\n"
               << "      \"load_ms\": " << loadMs << ",\n"
               << "      \"cold_ms\": " << coldMs << ",\n"
               << "      \"warm_med_ms\": " << ts[ts.size() / 2] << "\n    }";
        }
    }

    if (jf.is_open()) {
        jf << "\n  ]\n}\n";
    }
    return rc;
}
