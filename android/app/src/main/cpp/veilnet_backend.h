#pragma once

#include <algorithm>
#include <cctype>
#include <string>

namespace veilframe {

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
