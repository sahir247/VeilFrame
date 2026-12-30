#include "tnet_axial_ref.hpp"

#include <chrono>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <vector>

int main(int argc, char** argv) {
    if (argc < 6) {
        std::cerr << "Usage: test_tnet_axial <archive.(bin|tn16|tnmx)> <grid_feats.f32> <R> <C> <out.f32>\n";
        return 2;
    }
    const std::string arch_path = argv[1];
    const std::string feats_path = argv[2];
    const int64_t R = std::stoll(argv[3]);
    const int64_t C = std::stoll(argv[4]);
    const std::string out_path = argv[5];

    ocria::native::AxialGridHeadCpp head;
    head.load(arch_path);

    std::ifstream fin(feats_path, std::ios::binary | std::ios::ate);
    if (!fin) {
        std::cerr << "Failed to open grid feats: " << feats_path << "\n";
        return 1;
    }
    const size_t bytes = static_cast<size_t>(fin.tellg());
    fin.seekg(0);
    std::vector<float> gf(bytes / sizeof(float));
    fin.read(reinterpret_cast<char*>(gf.data()), static_cast<std::streamsize>(bytes));

    std::vector<float> mr, md, hd;
    const auto t0 = std::chrono::steady_clock::now();
    head.forward(gf.data(), R, C, mr, md, hd);
    const auto t1 = std::chrono::steady_clock::now();
    const double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();

    std::ofstream fout(out_path, std::ios::binary);
    fout.write(reinterpret_cast<const char*>(mr.data()), static_cast<std::streamsize>(mr.size() * sizeof(float)));
    fout.write(reinterpret_cast<const char*>(md.data()), static_cast<std::streamsize>(md.size() * sizeof(float)));
    fout.write(reinterpret_cast<const char*>(hd.data()), static_cast<std::streamsize>(hd.size() * sizeof(float)));
    std::cout << "CPP_AXIAL_OK fmt=" << head.loaded_format
              << " R=" << R << " C=" << C
              << " mr=" << mr.size() << " md=" << md.size() << " hdr=" << hd.size()
              << " ms=" << ms << "\n";
    return 0;
}
