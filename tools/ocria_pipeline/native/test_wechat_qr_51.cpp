// Live CPH2767 ARM64 verification of OpenCV 5.1.0 WeChatQRCode (ONNX models).
#include <opencv2/core.hpp>
#include <opencv2/core/utils/logger.hpp>
#include <opencv2/imgcodecs.hpp>
#include <opencv2/wechat_qrcode.hpp>
#include <chrono>
#include <iostream>
#include <string>
#include <vector>

static double msSince(std::chrono::steady_clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - t0).count();
}

int main(int argc, char** argv) {
    if (argc < 4) {
        std::cerr << "Usage: " << argv[0] << " <detect.onnx> <sr.onnx> <imgs_dir>\n";
        return 1;
    }
    cv::utils::logging::setLogLevel(cv::utils::logging::LOG_LEVEL_WARNING);
    auto t0 = std::chrono::steady_clock::now();
    cv::wechat_qrcode::WeChatQRCode qr(argv[1], argv[2]);
    std::cout << "WeChatQRCode ONNX init_ms=" << msSince(t0) << "\n";

    std::string dir = argv[3];
    const std::string stdPayload = "https://veilframe.app/qr-test?id=48291&mode=parity";
    const std::string densePayload = "VEILFRAME-DENSE-" + std::string(12, ' ');
    std::string dFull = "VEILFRAME-DENSE-";
    for (int i = 0; i < 12; ++i) dFull += "0123456789ABCDEF";
    (void)densePayload;

    struct Case { std::string file; std::string expected; };
    std::vector<Case> cases = {
        {"clean_256.png", stdPayload},
        {"small_80.png", stdPayload},
        {"tiny_48_in_640.png", stdPayload},
        {"blur_gauss7.png", stdPayload},
        {"rot_37deg.png", stdPayload},
        {"dense_512.png", dFull},
        {"damaged_15pct.png", stdPayload},
        {"oversized_2400.png", stdPayload},
    };
    int pass = 0;
    for (const auto& c : cases) {
        cv::Mat img = cv::imread(dir + "/" + c.file, cv::IMREAD_GRAYSCALE);
        if (img.empty()) {
            std::cout << "  MISSING " << c.file << "\n";
            continue;
        }
        std::vector<cv::Mat> pts;
        auto ts = std::chrono::steady_clock::now();
        auto res = qr.detectAndDecode(img, pts);
        double dt = msSince(ts);
        bool ok = (!res.empty() && res[0] == c.expected);
        if (ok) ++pass;
        std::cout << "  " << c.file << " (" << img.cols << "x" << img.rows << "): ok=" << ok
                  << " ms=" << dt << " n=" << res.size()
                  << " decoded=" << (res.empty() ? "<NONE>" : res[0].substr(0, 48)) << "\n";
    }
    std::cout << "SUMMARY: " << pass << "/" << cases.size() << " PASSED\n";
    return pass == static_cast<int>(cases.size()) ? 0 : 2;
}
