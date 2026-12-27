#include "veilnet_backend.h"

#include <cassert>

int main() {
    using veilframe::veilnet_software_vulkan;
    assert(veilnet_software_vulkan(3, nullptr, nullptr));
    assert(veilnet_software_vulkan(2, "Android Emulator Vulkan (SwiftShader Device (Subzero))", nullptr));
    assert(veilnet_software_vulkan(1, "Virtual adapter", "SWIFTSHADER"));
    assert(veilnet_software_vulkan(2, "llvmpipe (LLVM 17.0.0)", "Mesa"));
    assert(veilnet_software_vulkan(2, nullptr, "lavapipe"));
    assert(!veilnet_software_vulkan(0, "Discrete GPU", nullptr));
    assert(!veilnet_software_vulkan(1, "Adreno (TM) 825", "Qualcomm"));
    assert(!veilnet_software_vulkan(1, "Mali-G715", "ARM"));
    assert(!veilnet_software_vulkan(2, "Android Emulator Vulkan (hardware passthrough)", nullptr));
}
