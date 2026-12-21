// P3/P4 ARM64 memory profiler & sustained thermal/battery benchmark for
// OpenCV 5.1.0 ENGINE_OPENCV + native TNMX E axial head.
//
// Modes:
//   --mode profile   : Stage-by-stage PSS breakdown (all-resident vs sequential+malloc_trim vs rec batch)
//   --mode sustained : Multi-page / time-bounded run with periodic latency, thermal-zone+type,
//                      per-core CPU frequency, PSS/VmHWM, and battery telemetry JSONL.
//
// Legacy positional form still works:
//   bench_ocria_sustained <models_dir> <num_threads> <num_pages> [with_layout:0|1]

#include <opencv2/core.hpp>
#include <opencv2/core/utils/logger.hpp>
#include <opencv2/dnn.hpp>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <numeric>
#include <sstream>
#include <string>
#include <vector>

#if defined(__ANDROID__) || defined(__linux__)
#include <malloc.h>
#endif

#include "tnet_axial_ref.hpp"

using Clock = std::chrono::steady_clock;

static double msSince(Clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
}

static long readFirstLong(const std::string& path) {
    std::ifstream f(path);
    long v = -1;
    if (f) f >> v;
    return v;
}

static std::string readFirstLine(const std::string& path) {
    std::ifstream f(path);
    std::string s;
    if (f) std::getline(f, s);
    return s;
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

static long readHeapBytes() {
#if defined(__ANDROID__) || defined(__linux__)
    return static_cast<long>(mallinfo2().uordblks);
#else
    return -1;
#endif
}

static void trimHeap() {
#if defined(__ANDROID__) && defined(M_PURGE)
    mallopt(M_PURGE, 0);
#elif defined(__linux__) && defined(__GLIBC__)
    malloc_trim(0);
#endif
}

struct ThermalSnap {
    double maxTempC = -1.0;
    std::string maxZoneType;
    int maxZoneIdx = -1;
    double cpuMaxC = -1.0;
    double skinC = -1.0;
    double batteryC = -1.0;
};

static ThermalSnap readThermals() {
    ThermalSnap snap;
    for (int i = 0; i < 80; ++i) {
        std::string base = "/sys/class/thermal/thermal_zone" + std::to_string(i);
        std::string zt = readFirstLine(base + "/type");
        if (zt.empty()) continue;
        // Skip static hardware trip-point thresholds (e.g. cpu-hw-trip-0 = 95C)
        if (zt.find("trip") != std::string::npos || zt.find("TRIP") != std::string::npos) continue;
        long raw = readFirstLong(base + "/temp");
        if (raw <= 1000 || raw >= 150000) continue;
        double c = raw / 1000.0;
        if (c > snap.maxTempC) {
            snap.maxTempC = c;
            snap.maxZoneType = zt;
            snap.maxZoneIdx = i;
        }
        if (zt.find("cpu") != std::string::npos || zt.find("CPU") != std::string::npos ||
            zt.find("cpuss") != std::string::npos || zt.find("tsens") != std::string::npos) {
            snap.cpuMaxC = std::max(snap.cpuMaxC, c);
        }
        if (zt.find("skin") != std::string::npos || zt.find("quiet") != std::string::npos ||
            zt.find("xo-therm") != std::string::npos || zt.find("shell") != std::string::npos) {
            snap.skinC = std::max(snap.skinC, c);
        }
        if (zt.find("battery") != std::string::npos || zt.find("batt") != std::string::npos) {
            snap.batteryC = std::max(snap.batteryC, c);
        }
    }
    return snap;
}

static std::string readCpuFreqsJson() {
    std::ostringstream oss;
    oss << "[";
    bool first = true;
    for (int c = 0; c < 12; ++c) {
        long f = readFirstLong("/sys/devices/system/cpu/cpu" + std::to_string(c) + "/cpufreq/scaling_cur_freq");
        if (f <= 0) break;
        if (!first) oss << ",";
        first = false;
        oss << f;
    }
    oss << "]";
    return oss.str();
}

static void fillDeterministic(cv::Mat& m, float seed) {
    float* p = m.ptr<float>();
    size_t n = m.total();
    for (size_t i = 0; i < n; ++i) {
        p[i] = std::sin(seed + static_cast<float>(i & 1023) * 0.0173f);
    }
}

static cv::dnn::Net loadNet(const std::string& p) {
    cv::dnn::Net net = cv::dnn::readNetFromONNX(p, cv::dnn::ENGINE_OPENCV);
    net.setPreferableBackend(cv::dnn::DNN_BACKEND_OPENCV);
    net.setPreferableTarget(cv::dnn::DNN_TARGET_CPU);
    return net;
}

static void printStagePss(const std::string& label, long pss0Kb) {
    long pss = readSmapsPssKb();
    long hwm = readProcKb("VmHWM:");
    long heap = readHeapBytes();
    std::cout << std::fixed << std::setprecision(2)
              << "{\"stage\":\"" << label << "\""
              << ",\"pss_mib\":" << (pss / 1024.0)
              << ",\"pss_delta_mib\":" << ((pss - pss0Kb) / 1024.0)
              << ",\"vm_hwm_mib\":" << (hwm / 1024.0)
              << ",\"heap_uordblks_mib\":" << (heap / (1024.0 * 1024.0))
              << "}\n";
    std::cout.flush();
}

static int runProfileMode(const std::string& dir, int threads, int recBatch, int detH, int detW, bool sequential) {
    cv::setNumThreads(threads);
    const long pss0 = readSmapsPssKb();
    printStagePss("baseline", pss0);

    const std::vector<cv::String> detNames{"prob"}, rtrNames{"group", "flip"}, recNames{"ids", "conf"},
        tnNames{"node", "pair", "cls", "order", "x"};
    const int detDims[] = {1, 3, detH, detW};
    const int rtrDims[] = {std::min(16, recBatch * 2), 1, 32, 384};
    const int recDims[] = {recBatch, 1, 48, 384};
    const int N = 48;
    const int fDims[] = {1, N, 68};
    const int pDims[] = {1, N, N, 2};
    const int iDims[] = {1, 1, 768, 768};
    const int bDims[] = {1, N, 4};

    cv::Mat detIn(4, detDims, CV_32F), rtrIn(4, rtrDims, CV_32F), recIn(4, recDims, CV_32F);
    fillDeterministic(detIn, 0.1f);
    fillDeterministic(rtrIn, 0.2f);
    fillDeterministic(recIn, 0.3f);
    cv::Mat tnFeats(3, fDims, CV_32F), tnPairf(4, pDims, CV_32F), tnImg(4, iDims, CV_32F), tnBoxes(3, bDims, CV_32F);
    cv::Mat tnMask(std::vector<int>{1, N}, CV_8U, cv::Scalar(1));
    cv::Mat tnValid(std::vector<int>{1, 2}, CV_32F, cv::Scalar(1.0f));
    fillDeterministic(tnFeats, 0.4f);
    fillDeterministic(tnPairf, 0.5f);
    fillDeterministic(tnImg, 0.6f);
    fillDeterministic(tnBoxes, 0.7f);
    std::vector<float> axFeats(static_cast<size_t>(6 * 4 * 263), 0.1f), mr, md, hd;
    std::vector<cv::Mat> outs;

    auto t0 = Clock::now();
    if (sequential) {
        {
            cv::dnn::Net det = loadNet(dir + "/det.onnx");
            printStagePss("seq_load_det", pss0);
            det.setInput(detIn, "x");
            det.forward(outs, detNames);
            printStagePss("seq_run_det", pss0);
            outs.clear();
            outs.shrink_to_fit();
        }
        trimHeap();
        printStagePss("seq_after_release_det", pss0);
        {
            cv::dnn::Net router = loadNet(dir + "/router.onnx");
            router.setInput(rtrIn, "x");
            router.forward(outs, rtrNames);
            printStagePss("seq_run_router", pss0);
            outs.clear();
            outs.shrink_to_fit();
        }
        trimHeap();
        {
            cv::dnn::Net recLatin = loadNet(dir + "/rec_latin.onnx");
            printStagePss("seq_load_rec_latin", pss0);
            recLatin.setInput(recIn, "x");
            recLatin.forward(outs, recNames);
            printStagePss("seq_run_rec_latin", pss0);
            outs.clear();
            outs.shrink_to_fit();
        }
        trimHeap();
        printStagePss("seq_after_release_rec_latin", pss0);
        {
            cv::dnn::Net recWorld = loadNet(dir + "/rec_world.onnx");
            printStagePss("seq_load_rec_world", pss0);
            recWorld.setInput(recIn, "x");
            recWorld.forward(outs, recNames);
            printStagePss("seq_run_rec_world", pss0);
            outs.clear();
            outs.shrink_to_fit();
        }
        trimHeap();
        printStagePss("seq_after_release_rec_world", pss0);
        {
            cv::dnn::Net tablenet = loadNet(dir + "/tablenet_E_attn_ffn_int8_v152.onnx");
            printStagePss("seq_load_tablenet", pss0);
            tablenet.setInput(tnFeats, "feats");
            tablenet.setInput(tnMask, "mask");
            tablenet.setInput(tnPairf, "pairf");
            tablenet.setInput(tnImg, "image");
            tablenet.setInput(tnBoxes, "boxes");
            tablenet.setInput(tnValid, "valid");
            tablenet.forward(outs, tnNames);
            printStagePss("seq_run_tablenet", pss0);
            outs.clear();
            outs.shrink_to_fit();
        }
        trimHeap();
        printStagePss("seq_after_release_tablenet", pss0);
        {
            ocria::native::AxialGridHeadCpp axial;
            axial.load(dir + "/tablenet_axial_E_keep_heads_proj_v152.tnmx");
            axial.forward(axFeats.data(), 6, 4, mr, md, hd);
            printStagePss("seq_run_axial", pss0);
        }
        trimHeap();
        printStagePss("seq_after_release_all", pss0);
    } else {
        auto det = loadNet(dir + "/det.onnx");
        printStagePss("sim_load_det", pss0);
        auto router = loadNet(dir + "/router.onnx");
        printStagePss("sim_load_router", pss0);
        auto recLatin = loadNet(dir + "/rec_latin.onnx");
        printStagePss("sim_load_rec_latin", pss0);
        auto recWorld = loadNet(dir + "/rec_world.onnx");
        printStagePss("sim_load_rec_world", pss0);
        auto tablenet = loadNet(dir + "/tablenet_E_attn_ffn_int8_v152.onnx");
        printStagePss("sim_load_tablenet", pss0);
        ocria::native::AxialGridHeadCpp axial;
        axial.load(dir + "/tablenet_axial_E_keep_heads_proj_v152.tnmx");
        printStagePss("sim_load_axial", pss0);

        det.setInput(detIn, "x");
        det.forward(outs, detNames);
        printStagePss("sim_run_det", pss0);

        router.setInput(rtrIn, "x");
        router.forward(outs, rtrNames);
        printStagePss("sim_run_router", pss0);

        recLatin.setInput(recIn, "x");
        recLatin.forward(outs, recNames);
        printStagePss("sim_run_rec_latin", pss0);

        recWorld.setInput(recIn, "x");
        recWorld.forward(outs, recNames);
        printStagePss("sim_run_rec_world", pss0);

        tablenet.setInput(tnFeats, "feats");
        tablenet.setInput(tnMask, "mask");
        tablenet.setInput(tnPairf, "pairf");
        tablenet.setInput(tnImg, "image");
        tablenet.setInput(tnBoxes, "boxes");
        tablenet.setInput(tnValid, "valid");
        tablenet.forward(outs, tnNames);
        printStagePss("sim_run_tablenet", pss0);

        axial.forward(axFeats.data(), 6, 4, mr, md, hd);
        printStagePss("sim_run_axial", pss0);
    }
    double totalMs = msSince(t0);
    std::cout << std::fixed << std::setprecision(2)
              << "{\"summary\":true,\"policy\":\"" << (sequential ? "sequential" : "simultaneous")
              << "\",\"threads\":" << threads
              << ",\"rec_batch\":" << recBatch
              << ",\"det_h\":" << detH << ",\"det_w\":" << detW
              << ",\"total_ms\":" << totalMs
              << ",\"final_pss_mib\":" << (readSmapsPssKb() / 1024.0)
              << ",\"vm_hwm_mib\":" << (readProcKb("VmHWM:") / 1024.0)
              << "}\n";
    return 0;
}

static int runSustained(
    const std::string& dir,
    int threads,
    int pages,
    double minSeconds,
    bool withLayout,
    bool sequential,
    int recBatch,
    int detH,
    int detW,
    int logEvery
) {
    cv::setNumThreads(threads);
    const long pss0 = readSmapsPssKb();
    const long heap0 = readHeapBytes();
    const long charge0 = readFirstLong("/sys/class/power_supply/battery/charge_counter");
    const long battTemp0 = readFirstLong("/sys/class/power_supply/battery/temp");
    const ThermalSnap th0 = readThermals();

    const std::vector<cv::String> detNames{"prob"}, rtrNames{"group", "flip"}, recNames{"ids", "conf"},
        tnNames{"node", "pair", "cls", "order", "x"};
    const int detDims[] = {1, 3, detH, detW};
    const int rtrDims[] = {std::min(16, recBatch * 2), 1, 32, 384};
    const int recDims[] = {recBatch, 1, 48, 384};
    const int N = 48;
    const int fDims[] = {1, N, 68};
    const int pDims[] = {1, N, N, 2};
    const int iDims[] = {1, 1, 768, 768};
    const int bDims[] = {1, N, 4};

    cv::Mat detIn(4, detDims, CV_32F), rtrIn(4, rtrDims, CV_32F), recIn(4, recDims, CV_32F);
    fillDeterministic(detIn, 0.1f);
    fillDeterministic(rtrIn, 0.2f);
    fillDeterministic(recIn, 0.3f);
    cv::Mat tnFeats(3, fDims, CV_32F), tnPairf(4, pDims, CV_32F), tnImg(4, iDims, CV_32F), tnBoxes(3, bDims, CV_32F);
    cv::Mat tnMask(std::vector<int>{1, N}, CV_8U, cv::Scalar(1));
    cv::Mat tnValid(std::vector<int>{1, 2}, CV_32F, cv::Scalar(1.0f));
    fillDeterministic(tnFeats, 0.4f);
    fillDeterministic(tnPairf, 0.5f);
    fillDeterministic(tnImg, 0.6f);
    fillDeterministic(tnBoxes, 0.7f);
    std::vector<float> axFeats(static_cast<size_t>(6 * 4 * 263), 0.1f), mr, md, hd;

    auto tLoad = Clock::now();
    cv::dnn::Net det, router, recLatin, recWorld, tablenet;
    ocria::native::AxialGridHeadCpp axial;
    if (!sequential) {
        det = loadNet(dir + "/det.onnx");
        router = loadNet(dir + "/router.onnx");
        recLatin = loadNet(dir + "/rec_latin.onnx");
        recWorld = loadNet(dir + "/rec_world.onnx");
        if (withLayout) {
            tablenet = loadNet(dir + "/tablenet_E_attn_ffn_int8_v152.onnx");
            axial.load(dir + "/tablenet_axial_E_keep_heads_proj_v152.tnmx");
        }
    }
    const double loadMs = msSince(tLoad);
    const long pssLoad = readSmapsPssKb();

    std::vector<cv::Mat> detOut, rtrOut, latOut, wldOut, tnOut;
    std::vector<double> pageMs, winMs;
    double detSum = 0, rtrSum = 0, latSum = 0, wldSum = 0, tnSum = 0, axSum = 0;
    double maxTemp = th0.maxTempC;
    std::string maxZone = th0.maxZoneType;
    bool allFinite = true;
    auto tRunStart = Clock::now();
    int p = 0;

    while (p < pages || (minSeconds > 0.0 && msSince(tRunStart) / 1000.0 < minSeconds)) {
        auto tp = Clock::now();
        if (sequential) {
            {
                auto d = loadNet(dir + "/det.onnx");
                auto t = Clock::now(); d.setInput(detIn, "x"); d.forward(detOut, detNames); detSum += msSince(t);
                detOut.clear(); detOut.shrink_to_fit();
            }
            trimHeap();
            {
                auto r = loadNet(dir + "/router.onnx");
                auto t = Clock::now(); r.setInput(rtrIn, "x"); r.forward(rtrOut, rtrNames); rtrSum += msSince(t);
                rtrOut.clear(); rtrOut.shrink_to_fit();
            }
            trimHeap();
            {
                auto rl = loadNet(dir + "/rec_latin.onnx");
                auto t = Clock::now(); rl.setInput(recIn, "x"); rl.forward(latOut, recNames); latSum += msSince(t);
                latOut.clear(); latOut.shrink_to_fit();
            }
            trimHeap();
            {
                auto rw = loadNet(dir + "/rec_world.onnx");
                auto t = Clock::now(); rw.setInput(recIn, "x"); rw.forward(wldOut, recNames); wldSum += msSince(t);
                wldOut.clear(); wldOut.shrink_to_fit();
            }
            trimHeap();
            if (withLayout) {
                {
                    auto tn = loadNet(dir + "/tablenet_E_attn_ffn_int8_v152.onnx");
                    auto t = Clock::now();
                    tn.setInput(tnFeats, "feats"); tn.setInput(tnMask, "mask");
                    tn.setInput(tnPairf, "pairf"); tn.setInput(tnImg, "image");
                    tn.setInput(tnBoxes, "boxes"); tn.setInput(tnValid, "valid");
                    tn.forward(tnOut, tnNames);
                    tnSum += msSince(t);
                    tnOut.clear(); tnOut.shrink_to_fit();
                }
                trimHeap();
                {
                    ocria::native::AxialGridHeadCpp ax;
                    ax.load(dir + "/tablenet_axial_E_keep_heads_proj_v152.tnmx");
                    auto t = Clock::now(); ax.forward(axFeats.data(), 6, 4, mr, md, hd); axSum += msSince(t);
                    for (float v : mr) allFinite = allFinite && std::isfinite(v);
                }
            }
        } else {
            auto t = Clock::now(); det.setInput(detIn, "x"); det.forward(detOut, detNames); detSum += msSince(t);
            t = Clock::now(); router.setInput(rtrIn, "x"); router.forward(rtrOut, rtrNames); rtrSum += msSince(t);
            t = Clock::now(); recLatin.setInput(recIn, "x"); recLatin.forward(latOut, recNames); latSum += msSince(t);
            t = Clock::now(); recWorld.setInput(recIn, "x"); recWorld.forward(wldOut, recNames); wldSum += msSince(t);
            if (withLayout) {
                t = Clock::now();
                tablenet.setInput(tnFeats, "feats"); tablenet.setInput(tnMask, "mask");
                tablenet.setInput(tnPairf, "pairf"); tablenet.setInput(tnImg, "image");
                tablenet.setInput(tnBoxes, "boxes"); tablenet.setInput(tnValid, "valid");
                tablenet.forward(tnOut, tnNames);
                tnSum += msSince(t);
                t = Clock::now(); axial.forward(axFeats.data(), 6, 4, mr, md, hd); axSum += msSince(t);
                for (float v : mr) allFinite = allFinite && std::isfinite(v);
            }
        }

        double dt = msSince(tp);
        pageMs.push_back(dt);
        winMs.push_back(dt);
        ++p;

        if (logEvery > 0 && (p % logEvery == 0)) {
            ThermalSnap ts = readThermals();
            if (ts.maxTempC > maxTemp) { maxTemp = ts.maxTempC; maxZone = ts.maxZoneType; }
            std::vector<double> ws = winMs;
            std::sort(ws.begin(), ws.end());
            double wmed = ws[ws.size() / 2];
            double wp95 = ws[std::min(ws.size() - 1, static_cast<size_t>(ws.size() * 0.95))];
            double elapsedS = msSince(tRunStart) / 1000.0;
            std::cout << std::fixed << std::setprecision(2)
                      << "{\"sample\":true,\"page\":" << p
                      << ",\"elapsed_s\":" << elapsedS
                      << ",\"win_med_ms\":" << wmed
                      << ",\"win_p95_ms\":" << wp95
                      << ",\"win_pages_per_s\":" << (winMs.size() / std::max(std::accumulate(winMs.begin(), winMs.end(), 0.0) / 1000.0, 1e-6))
                      << ",\"pss_mib\":" << (readSmapsPssKb() / 1024.0)
                      << ",\"vm_hwm_mib\":" << (readProcKb("VmHWM:") / 1024.0)
                      << ",\"max_temp_c\":" << ts.maxTempC
                      << ",\"max_zone\":\"" << ts.maxZoneType << "\""
                      << ",\"cpu_max_c\":" << ts.cpuMaxC
                      << ",\"skin_c\":" << ts.skinC
                      << ",\"batt_c\":" << ts.batteryC
                      << ",\"cpu_freqs_khz\":" << readCpuFreqsJson()
                      << ",\"charge_uah\":" << readFirstLong("/sys/class/power_supply/battery/charge_counter")
                      << "}\n";
            std::cout.flush();
            winMs.clear();
        }
    }

    const long pssEnd = readSmapsPssKb();
    const long hwmKb = readProcKb("VmHWM:");
    const long heapEnd = readHeapBytes();
    const long chargeEnd = readFirstLong("/sys/class/power_supply/battery/charge_counter");
    const long battTempEnd = readFirstLong("/sys/class/power_supply/battery/temp");
    const ThermalSnap thEnd = readThermals();
    if (thEnd.maxTempC > maxTemp) { maxTemp = thEnd.maxTempC; maxZone = thEnd.maxZoneType; }

    std::vector<double> warm(pageMs.begin() + std::min<size_t>(1, pageMs.size() - 1), pageMs.end());
    std::sort(warm.begin(), warm.end());
    double firstMs = pageMs.front();
    double lastMs = pageMs.back();
    double medMs = warm[warm.size() / 2];
    double meanMs = std::accumulate(warm.begin(), warm.end(), 0.0) / std::max<size_t>(warm.size(), 1);
    double p95Ms = warm[std::min(warm.size() - 1, static_cast<size_t>(warm.size() * 0.95))];
    double totalSec = std::accumulate(pageMs.begin(), pageMs.end(), 0.0) / 1000.0;
    // Compare last 10% median vs first 10% warm median for stable throttle ratio
    size_t n10 = std::max<size_t>(1, (pageMs.size() - 1) / 10);
    std::vector<double> head(pageMs.begin() + std::min<size_t>(1, pageMs.size() - 1),
                             pageMs.begin() + std::min(pageMs.size(), 1 + n10));
    std::vector<double> tail(pageMs.end() - n10, pageMs.end());
    std::sort(head.begin(), head.end());
    std::sort(tail.begin(), tail.end());
    double headMed = head[head.size() / 2];
    double tailMed = tail[tail.size() / 2];
    double throttleRatio = tailMed / std::max(headMed, 1e-3);

    std::cout << std::fixed << std::setprecision(2)
              << "{\"summary\":true"
              << ",\"threads\":" << threads
              << ",\"pages\":" << p
              << ",\"policy\":\"" << (sequential ? "sequential" : "resident") << "\""
              << ",\"rec_batch\":" << recBatch
              << ",\"det_h\":" << detH << ",\"det_w\":" << detW
              << ",\"with_layout\":" << (withLayout ? "true" : "false")
              << ",\"all_finite\":" << (allFinite ? "true" : "false")
              << ",\"load_ms\":" << loadMs
              << ",\"cold_page_ms\":" << firstMs
              << ",\"warm_med_ms\":" << medMs
              << ",\"warm_mean_ms\":" << meanMs
              << ",\"warm_p95_ms\":" << p95Ms
              << ",\"head10_med_ms\":" << headMed
              << ",\"tail10_med_ms\":" << tailMed
              << ",\"last_page_ms\":" << lastMs
              << ",\"throttle_ratio\":" << throttleRatio
              << ",\"total_s\":" << totalSec
              << ",\"pages_per_s\":" << (p / std::max(totalSec, 1e-6))
              << ",\"avg_det_ms\":" << (detSum / p)
              << ",\"avg_router_ms\":" << (rtrSum / p)
              << ",\"avg_rec_latin_ms\":" << (latSum / p)
              << ",\"avg_rec_world_ms\":" << (wldSum / p)
              << ",\"avg_tablenet_ms\":" << (tnSum / p)
              << ",\"avg_axial_ms\":" << (axSum / p)
              << ",\"pss_before_mib\":" << (pss0 / 1024.0)
              << ",\"pss_load_mib\":" << (pssLoad / 1024.0)
              << ",\"pss_end_mib\":" << (pssEnd / 1024.0)
              << ",\"vm_hwm_mib\":" << (hwmKb / 1024.0)
              << ",\"heap_delta_mb\":" << ((heapEnd - heap0) / (1024.0 * 1024.0))
              << ",\"temp_start_c\":" << th0.maxTempC
              << ",\"temp_max_c\":" << maxTemp
              << ",\"max_zone\":\"" << maxZone << "\""
              << ",\"temp_end_c\":" << thEnd.maxTempC
              << ",\"batt_temp_start_c\":" << (battTemp0 > 0 ? battTemp0 / 10.0 : -1.0)
              << ",\"batt_temp_end_c\":" << (battTempEnd > 0 ? battTempEnd / 10.0 : -1.0)
              << ",\"charge_start_uah\":" << charge0
              << ",\"charge_end_uah\":" << chargeEnd
              << ",\"charge_delta_uah\":" << ((charge0 > 0 && chargeEnd > 0) ? (charge0 - chargeEnd) : -1)
              << ",\"end_cpu_freqs_khz\":" << readCpuFreqsJson()
              << "}\n";
    return allFinite ? 0 : 2;
}

int main(int argc, char** argv) {
    cv::utils::logging::setLogLevel(cv::utils::logging::LOG_LEVEL_ERROR);
    if (argc < 2) {
        std::cerr << "Usage: " << argv[0] << " <models_dir> [--mode profile|sustained] ...\n";
        return 1;
    }
    const std::string dir = argv[1];
    // Legacy positional mode check
    if (argc >= 4 && std::string(argv[2]).rfind("--", 0) != 0) {
        int threads = std::stoi(argv[2]);
        int pages = std::stoi(argv[3]);
        bool withLayout = (argc >= 5) ? (std::stoi(argv[4]) != 0) : true;
        return runSustained(dir, threads, pages, 0.0, withLayout, false, 8, 1280, 960, 10);
    }

    std::string mode = "sustained";
    int threads = 4, pages = 100, recBatch = 8, detH = 1280, detW = 960, logEvery = 10;
    double minSeconds = 0.0;
    bool withLayout = true, sequential = false;
    for (int i = 2; i < argc; ++i) {
        std::string a = argv[i];
        auto nextStr = [&]() -> std::string { return (i + 1 < argc) ? argv[++i] : ""; };
        if (a == "--mode") mode = nextStr();
        else if (a == "--threads") threads = std::stoi(nextStr());
        else if (a == "--pages") pages = std::stoi(nextStr());
        else if (a == "--min-seconds") minSeconds = std::stod(nextStr());
        else if (a == "--with-layout") withLayout = std::stoi(nextStr()) != 0;
        else if (a == "--policy") sequential = (nextStr() == "sequential");
        else if (a == "--rec-batch") recBatch = std::stoi(nextStr());
        else if (a == "--det-h") detH = std::stoi(nextStr());
        else if (a == "--det-w") detW = std::stoi(nextStr());
        else if (a == "--log-every") logEvery = std::stoi(nextStr());
    }
    if (mode == "profile") {
        return runProfileMode(dir, threads, recBatch, detH, detW, sequential);
    }
    return runSustained(dir, threads, pages, minSeconds, withLayout, sequential, recBatch, detH, detW, logEvery);
}
