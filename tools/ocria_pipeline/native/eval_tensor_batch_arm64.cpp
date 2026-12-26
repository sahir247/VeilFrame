// Persistent ARM64 batch executor for OpenCV 5.1.0 ENGINE_OPENCV + TNMX E axial head.
// Accepts binary/line protocol over a manifest file so Python golden_ref feeds exact
// preprocessed tensors to the real patched ARM64 device with ZERO preprocessing drift
// and ZERO model reload overhead across the full v4 corpus.
//
// Manifest commands (space-separated lines):
//   LOAD <slot: det|router|rec_latin|rec_world|tablenet|axial> <model_path>
//   RUN_REC <slot: rec_latin|rec_world> <id> <W> <in_bin>
//   RUN_DET <id> <H> <W> <in_bin> <out_bin>
//   RUN_ROUTER <id> <B> <H> <W> <in_bin>
//   RUN_AXIAL <id> <R> <C> <D> <in_bin> <out_bin>
//   RUN_TABLENET <id> <N> <feats_bin> <mask_bin> <pairf_bin> <img_bin> <boxes_bin> <valid_bin> <out_prefix>

#include <opencv2/core.hpp>
#include <opencv2/core/utils/logger.hpp>
#include <opencv2/dnn.hpp>

#include <chrono>
#include <cmath>
#include <cstdint>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

#include "tnet_axial_ref.hpp"

static bool readAll(const std::string& path, void* dst, size_t nbytes) {
    std::ifstream f(path, std::ios::binary);
    if (!f) return false;
    f.read(reinterpret_cast<char*>(dst), static_cast<std::streamsize>(nbytes));
    return static_cast<bool>(f);
}

static bool writeAll(const std::string& path, const void* src, size_t nbytes) {
    std::ofstream f(path, std::ios::binary);
    if (!f) return false;
    f.write(reinterpret_cast<const char*>(src), static_cast<std::streamsize>(nbytes));
    return static_cast<bool>(f);
}

int main(int argc, char** argv) {
    if (argc < 2) {
        std::cerr << "Usage: " << argv[0] << " <manifest.txt> [threads=4]\n";
        return 1;
    }
    cv::utils::logging::setLogLevel(cv::utils::logging::LOG_LEVEL_ERROR);
    int threads = (argc >= 3) ? std::stoi(argv[2]) : 4;
    cv::setNumThreads(threads);

    std::ifstream mf(argv[1]);
    if (!mf) {
        std::cerr << "Cannot open manifest " << argv[1] << "\n";
        return 2;
    }

    std::map<std::string, cv::dnn::Net> nets;
    ocria::native::AxialGridHeadCpp axial;
    bool axialLoaded = false;

    std::string line;
    while (std::getline(mf, line)) {
        if (line.empty()) continue;
        std::istringstream iss(line);
        std::string cmd;
        iss >> cmd;
        if (cmd == "LOAD") {
            std::string slot, path;
            iss >> slot >> path;
            if (slot == "axial") {
                axial.load(path);
                axialLoaded = true;
            } else {
                cv::dnn::Net n = cv::dnn::readNetFromONNX(path, cv::dnn::ENGINE_OPENCV);
                n.setPreferableBackend(cv::dnn::DNN_BACKEND_OPENCV);
                n.setPreferableTarget(cv::dnn::DNN_TARGET_CPU);
                nets[slot] = std::move(n);
            }
            std::cout << "{\"ok\":true,\"cmd\":\"LOAD\",\"slot\":\"" << slot << "\"}\n";
        } else if (cmd == "RUN_REC") {
            std::string slot, id, inBin;
            int W = 0;
            iss >> slot >> id >> W >> inBin;
            int dims[] = {1, 1, 48, W};
            cv::Mat x(4, dims, CV_32F);
            if (!readAll(inBin, x.data, x.total() * sizeof(float))) {
                std::cerr << "read fail " << inBin << "\n";
                return 3;
            }
            auto& net = nets.at(slot);
            auto t0 = std::chrono::steady_clock::now();
            net.setInput(x, "x");
            std::vector<cv::Mat> outs;
            std::vector<cv::String> names{"ids", "conf"};
            net.forward(outs, names);
            double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            const int64_t* ids = outs[0].ptr<int64_t>();
            const float* cf = outs[1].ptr<float>();
            size_t T = outs[0].total();
            std::cout << "{\"cmd\":\"REC\",\"id\":\"" << id << "\",\"slot\":\"" << slot
                      << "\",\"ms\":" << std::fixed << std::setprecision(2) << ms << ",\"ids\":[";
            for (size_t i = 0; i < T; ++i) { if (i) std::cout << ","; std::cout << ids[i]; }
            std::cout << "],\"conf\":[";
            for (size_t i = 0; i < T; ++i) { if (i) std::cout << ","; std::cout << std::setprecision(5) << cf[i]; }
            std::cout << "]}\n";
        } else if (cmd == "RUN_DET") {
            std::string id, inBin, outBin;
            int H = 0, W = 0;
            iss >> id >> H >> W >> inBin >> outBin;
            int dims[] = {1, 3, H, W};
            cv::Mat x(4, dims, CV_32F);
            if (!readAll(inBin, x.data, x.total() * sizeof(float))) return 3;
            auto& net = nets.at("det");
            auto t0 = std::chrono::steady_clock::now();
            net.setInput(x, "x");
            cv::Mat prob = net.forward("prob");
            double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            if (!prob.isContinuous()) prob = prob.clone();
            if (!writeAll(outBin, prob.data, prob.total() * prob.elemSize())) return 4;
            std::cout << "{\"cmd\":\"DET\",\"id\":\"" << id << "\",\"ms\":" << std::fixed << std::setprecision(2) << ms
                      << ",\"shape\":[";
            for (int d = 0; d < prob.dims; ++d) { if (d) std::cout << ","; std::cout << prob.size[d]; }
            std::cout << "]}\n";
        } else if (cmd == "RUN_ROUTER") {
            std::string id, inBin;
            int B = 0, H = 0, W = 0;
            iss >> id >> B >> H >> W >> inBin;
            int dims[] = {B, 1, H, W};
            cv::Mat x(4, dims, CV_32F);
            if (!readAll(inBin, x.data, x.total() * sizeof(float))) return 3;
            auto& net = nets.at("router");
            net.setInput(x, "x");
            std::vector<cv::Mat> outs;
            std::vector<cv::String> names{"group", "flip"};
            net.forward(outs, names);
            const float* g = outs[0].ptr<float>();
            const float* fl = outs[1].ptr<float>();
            std::cout << "{\"cmd\":\"ROUTER\",\"id\":\"" << id << "\",\"group\":[";
            for (size_t i = 0; i < outs[0].total(); ++i) { if (i) std::cout << ","; std::cout << std::setprecision(6) << g[i]; }
            std::cout << "],\"flip\":[";
            for (size_t i = 0; i < outs[1].total(); ++i) { if (i) std::cout << ","; std::cout << std::setprecision(6) << fl[i]; }
            std::cout << "]}\n";
        } else if (cmd == "RUN_TABLENET") {
            std::string id, fBin, mBin, pBin, iBin, bBin, vBin, outPref;
            int N = 0;
            iss >> id >> N >> fBin >> mBin >> pBin >> iBin >> bBin >> vBin >> outPref;
            int fd[] = {1, N, 68}, pd[] = {1, N, N, 2}, idm[] = {1, 1, 768, 768}, bd[] = {1, N, 4};
            cv::Mat feats(3, fd, CV_32F), pairf(4, pd, CV_32F), img(4, idm, CV_32F), boxes(3, bd, CV_32F);
            cv::Mat mask(std::vector<int>{1, N}, CV_8U), valid(std::vector<int>{1, 2}, CV_32F);
            if (!readAll(fBin, feats.data, feats.total() * 4)) return 3;
            if (!readAll(mBin, mask.data, mask.total())) return 3;
            if (!readAll(pBin, pairf.data, pairf.total() * 4)) return 3;
            if (!readAll(iBin, img.data, img.total() * 4)) return 3;
            if (!readAll(bBin, boxes.data, boxes.total() * 4)) return 3;
            if (!readAll(vBin, valid.data, valid.total() * 4)) return 3;
            auto& net = nets.at("tablenet");
            net.setInput(feats, "feats");
            net.setInput(mask, "mask");
            net.setInput(pairf, "pairf");
            net.setInput(img, "image");
            net.setInput(boxes, "boxes");
            net.setInput(valid, "valid");
            std::vector<cv::Mat> outs;
            std::vector<cv::String> names{"node", "pair", "cls", "order", "x"};
            auto t0 = std::chrono::steady_clock::now();
            net.forward(outs, names);
            double ms = std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
            for (size_t k = 0; k < names.size(); ++k) {
                cv::Mat c = outs[k].isContinuous() ? outs[k] : outs[k].clone();
                if (!writeAll(outPref + "_" + names[k] + ".bin", c.data, c.total() * c.elemSize())) return 4;
            }
            std::cout << "{\"cmd\":\"TABLENET\",\"id\":\"" << id << "\",\"ms\":" << std::fixed << std::setprecision(2) << ms
                      << ",\"cls_shape\":[" << outs[2].size[0] << "," << outs[2].size[1] << "," << outs[2].size[2] << "]}\n";
        } else if (cmd == "RUN_AXIAL") {
            if (!axialLoaded) return 5;
            std::string id, inBin, outBin;
            int R = 0, C = 0, D = 0;
            iss >> id >> R >> C >> D >> inBin >> outBin;
            std::vector<float> feats(static_cast<size_t>(R) * C * D);
            if (!readAll(inBin, feats.data(), feats.size() * sizeof(float))) return 3;
            std::vector<float> mr, md, hd;
            axial.forward(feats.data(), R, C, mr, md, hd);
            std::vector<float> packed;
            packed.reserve(mr.size() + md.size() + hd.size());
            packed.insert(packed.end(), mr.begin(), mr.end());
            packed.insert(packed.end(), md.begin(), md.end());
            packed.insert(packed.end(), hd.begin(), hd.end());
            if (!writeAll(outBin, packed.data(), packed.size() * sizeof(float))) return 4;
            std::cout << "{\"cmd\":\"AXIAL\",\"id\":\"" << id << "\",\"total\":" << packed.size() << "}\n";
        }
    }
    return 0;
}
