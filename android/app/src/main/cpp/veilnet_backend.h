#pragma once

#include <algorithm>
#include <cctype>
#include <string>

namespace veilframe {

// CPU convolution scratch space grows with the padded tile area. A 1024
// core with the default halo has four times the area of a 480 core.
// Keep small images (up to 512² pixels) eligible for a single pass.
inline int veilnet_core_size(bool vulkan, int requested, int width, int height) {
    constexpr int cpu_core = 480;
    const int core = requested > 0 && requested <= 2048 ? requested : cpu_core;
    if (vulkan || static_cast<long long>(width) * height <= 512 * 512) return core;
    return std::min(core, cpu_core);
}

// NCNN GpuInfo::type() uses 3 for a CPU device. Some virtual adapters
// wrap a software renderer and advertise a virtual or integrated GPU.
inline bool veilnet_software_vulkan(int type, const char* device, const char* driver) {
    if (type == 3) return true;
    const auto software_name = [](const char* value) {
        if (!value) return false;
        std::string name(value);
        std::transform(name.begin(), name.end(), name.begin(),
                       [](unsigned char ch) { return static_cast<char>(std::tolower(ch)); });
        return name.find("swiftshader") != std::string::npos ||
               name.find("llvmpipe") != std::string::npos ||
               name.find("lavapipe") != std::string::npos;
    };
    return software_name(device) || software_name(driver);
}

} // namespace veilframe
