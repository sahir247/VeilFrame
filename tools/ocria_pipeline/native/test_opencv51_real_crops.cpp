// Real-crop ARM64 parity + thread-scaling benchmark for OpenCV 5.1 ENGINE_OPENCV on CPH2767.
#include <opencv2/core.hpp>
#include <opencv2/core/utils/logger.hpp>
#include <opencv2/dnn.hpp>
#include <algorithm>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <vector>

static double ms(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}

static cv::Mat loadTensor(const std::string& p, int W) {
    std::ifstream f(p, std::ios::binary);
    if (!f) throw std::runtime_error("cannot open " + p);
    std::vector<int> dims{1, 1, 48, W};
    cv::Mat m(4, dims.data(), CV_32F);
    f.read(reinterpret_cast<char*>(m.data), static_cast<std::streamsize>(m.total() * sizeof(float)));
    if (!f) throw std::runtime_error("short read " + p);
    return m;
}

int main(int argc, char** argv) {
    if (argc < 4) return 1;
    cv::utils::logging::setLogLevel(cv::utils::logging::LOG_LEVEL_ERROR);
    std::string model = argv[1];
    std::string xbin = argv[2];
    int W = std::stoi(argv[3]);
    cv::Mat x = loadTensor(xbin, W);

    for (int nt : {1, 2, 4, 8}) {
        cv::setNumThreads(nt);
        cv::dnn::Net net = cv::dnn::readNetFromONNX(model, cv::dnn::ENGINE_OPENCV);
        net.setPreferableBackend(cv::dnn::DNN_BACKEND_OPENCV);
        net.setPreferableTarget(cv::dnn::DNN_TARGET_CPU);
        net.setInput(x, "x");
        std::vector<cv::Mat> outs;
        std::vector<cv::String> outNames{"ids", "conf"};
        auto t0 = std::chrono::steady_clock::now();
        net.forward(outs, outNames);
        double cold = ms(t0);
        std::vector<double> ts;
        for (int i = 0; i < 5; ++i) {
            net.setInput(x, "x");
            auto t1 = std::chrono::steady_clock::now();
            net.forward(outs, outNames);
            ts.push_back(ms(t1));
        }
        std::sort(ts.begin(), ts.end());
        std::cout << "threads=" << nt << " cold_ms=" << cold << " warm_med_ms=" << ts[ts.size() / 2];
        if (nt == 4) {
            const int64_t* ids = outs[0].ptr<int64_t>();
            const float* cf = outs[1].ptr<float>();
            std::cout << " T=" << outs[0].total() << " ids=[";
            for (size_t i = 0; i < outs[0].total(); ++i) { if (i) std::cout << ","; std::cout << ids[i]; }
            std::cout << "] conf0=" << cf[0] << " conf_end=" << cf[outs[1].total() - 1];
        }
        std::cout << "\n";
    }
    return 0;
}
