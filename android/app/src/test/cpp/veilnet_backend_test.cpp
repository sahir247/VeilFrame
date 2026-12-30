#include "veilnet_backend.h"

#include <cassert>

int main() {
    using veilframe::veilnet_core_size;
    for (int request : {480, 960, 1024, 2048}) {
        assert(veilnet_core_size(false, request, 3072, 4096) == 480);
        assert(veilnet_core_size(true, request, 3072, 4096) == request);
    }
    assert(veilnet_core_size(false, 320, 4096, 3072) == 320);
    assert(veilnet_core_size(false, 1024, 513, 512) == 480);
    assert(veilnet_core_size(false, 1024, 65536, 65536) == 480);
    assert(veilnet_core_size(true, 2049, 3072, 4096) == 480);
    assert(veilnet_core_size(false, 0, 512, 512) == 480);
    // The seam regression must compare four tiles against one real reference tile.
    assert(veilnet_core_size(false, 480, 517, 503) == 480);
    assert(veilnet_core_size(false, 517, 517, 503) == 517);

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
