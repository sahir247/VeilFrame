"""Pre-download pretrained timm critic backbones and LPIPS AlexNet weights into local cache."""
import timm
import lpips

for arch in ("convnext_tiny", "efficientnet_b0", "resnet50", "densenet121"):
    print(f"Pre-warming {arch}...", flush=True)
    m = timm.create_model(arch, pretrained=True, num_classes=0)
    print(f"  OK {arch}: num_features={m.num_features}", flush=True)
    del m

print("Pre-warming LPIPS AlexNet...", flush=True)
lp = lpips.LPIPS(net="alex")
print("  OK LPIPS AlexNet", flush=True)
