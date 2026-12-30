"""Offline regression tests. No FODB data, pretrained models or CUDA needed."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import numpy as np
import torch
from torch import nn

import train_v21 as lab
from prnu_eval import evaluate_corpus_prnu
from train_lab import _ncnn_forward, _run_ncnn_tiled


CPU = torch.device("cpu")
MODEL = dict(channels=4, max_eps=8 / 255, bound_delta=True, flat_floor=0.85, midtone_floor=0.55)


class Distance(nn.Module):
    def forward(self, x, y):
        return (x - y).abs().mean(dim=(1, 2, 3))


class SmallCritic(nn.Module):
    def forward(self, x):
        features = x.mean((2, 3))
        return features[:, :2], features


class TrainingTest(unittest.TestCase):
    def setUp(self):
        torch.manual_seed(13)

    def test_original_history_and_thresholds(self):
        path = Path(__file__).parent / "reports/veilnet_v21_train_history.json"
        history = json.loads(path.read_text())
        self.assertEqual([r["epoch"] for r in history if lab.V21.accepts(r)], [1])
        self.assertFalse(any(lab.V22.accepts(r) for r in history))
        row = dict(psnr=36.5, ssim=0.95, lpips=0.05)
        self.assertTrue(lab.V22.accepts(row))
        for metric, bad in (("psnr", 36.49), ("ssim", 0.9499), ("lpips", 0.0501)):
            self.assertFalse(lab.V22.accepts({**row, metric: bad}))

    def test_each_patch_pays_for_its_own_error(self):
        mse = torch.tensor([0.0, 0.0004], requires_grad=True)
        ssim = torch.tensor([1.0, 0.92], requires_grad=True)
        loss = lab.quality_penalty(mse, ssim, torch.zeros(2), lab.V22)
        loss.backward()
        self.assertEqual(mse.grad[0], 0)
        self.assertGreater(mse.grad[1], 0)
        self.assertLess(ssim.grad[1], ssim.grad[0])

    def test_dark_images_and_odd_sized_db4_backward(self):
        x = torch.zeros(2, 3, 63, 65)
        x[1].uniform_()
        torch.testing.assert_close(lab.DiffSSIM()(x, x, per_image=True), torch.ones(2))
        out = x.clone().requires_grad_()
        sum(lab.Db4FlatPrnuLoss()(out, x)).backward()
        self.assertTrue(torch.isfinite(out.grad).all())

    def test_v22_rounding_and_bound(self):
        x = torch.randint(0, 256, (1, 3, 45, 37)).float() / 255
        vn = lab.VeilNetV2(**MODEL)
        with torch.no_grad():
            vn.hf_tail.weight.mul_(500)
            vn.mf_tail.weight.mul_(500)
            vn.gate_tail.bias.fill_(20)
        y = lab.stage1(vn, x, lab.V22)
        self.assertEqual(x.shape, y.shape)
        torch.testing.assert_close(y * 255, torch.round(y * 255))
        self.assertLessEqual(float((y.detach() - x).abs().max()), 8 / 255 + 1e-6)

    def test_validation_weights_samples_not_batches(self):
        # Use a pointwise transform so the model itself has exactly the same
        # output regardless of the convolution algorithm chosen for each batch.
        x = torch.randint(0, 96, (3, 3, 32, 32), dtype=torch.uint8)
        x[-1] += 155
        y = torch.tensor([0, 0, 1])
        model = nn.Hardtanh(0, 0.5)
        args = (model, {"critic": SmallCritic()}, Distance(), lab.Db4FlatPrnuLoss())
        a = lab.eval_val(*args, [(x, y)], CPU)
        b = lab.eval_val(*args, [(x[:2], y[:2]), (x[2:], y[2:])], CPU)
        self.assertGreater(b["psnr"], 65.)
        for k in a:
            if isinstance(a[k], dict):
                self.assertEqual(a[k], b[k])
            else:
                self.assertAlmostEqual(a[k], b[k], places=5)
        with self.assertRaisesRegex(ValueError, "Empty validation"):
            lab.eval_val(*args, [], CPU)

    def test_training_checkpoint_and_failed_run_isolation(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            cache = base / "patch_cache"
            cache.mkdir()
            for name in ("train", "val"):
                torch.save(dict(labels=torch.tensor([0, 1]), num_classes=2,
                                patches=torch.randint(0, 256, (2, 3, 32, 32), dtype=torch.uint8)),
                           cache / f"{name}_p256.pt")
            manifest = base / "dataset/split_manifest.json"
            manifest.parent.mkdir()
            manifest.write_text("{}")
            original = base / "weights/veilnet_v21_best.pth"
            original.parent.mkdir()
            original.write_bytes(b"keep")
            accuracy = {k: 25.0 for k, v in lab.CRITIC_SPECS.items() if v[0] == "A"}
            good = dict(psnr=37., ssim=.96, lpips=.04, acc_raw=accuracy, acc_jpg85=accuracy,
                        db4_flat_zncc2=.5, db4_flat_eratio=.7)
            bad = {**good, "ssim": .92, "db4_flat_zncc2": .1}
            run = base / "runs/one"
            fail = base / "runs/two"

            def train(folder, epochs):
                lab.train(base, folder, lab.V22, MODEL, CPU, epochs, steps_per_epoch=1,
                          batch_size=1, grad_accum=2)

            with (patch.object(lab, "load_critic", return_value=SmallCritic()),
                  patch.object(lab.lpips, "LPIPS", return_value=Distance()),
                  patch.object(lab, "eval_val", side_effect=[good, bad, bad])):
                train(run, 2)
                model, meta = lab.load_candidate(run, lab.V22)
                self.assertEqual(meta["validation"]["epoch"], 1)
                self.assertTrue(model.bound_delta)
                self.assertEqual(model.max_eps, 8 / 255)
                with self.assertRaises(ValueError):
                    lab.load_candidate(run, lab.V21)
                with self.assertRaises(FileExistsError):
                    train(run, 1)
                with self.assertRaisesRegex(RuntimeError, "No epoch passed"):
                    train(fail, 1)
                self.assertFalse((fail / "two_best.pth").exists())
                self.assertTrue((fail / "two_train_history.json").exists())
                self.assertEqual(original.read_bytes(), b"keep")
                manifest.write_text('{"different": true}')
                with self.assertRaisesRegex(ValueError, "manifest changed"):
                    lab.export_and_eval(base, run, lab.V22, CPU, original.parent, MODEL, 8)


class EvaluationTest(unittest.TestCase):
    def test_all_phones_contribute_all_three_probes(self):
        devices = [f"d{i}" for i in range(27)]
        manifest = dict(devices=devices, train=[], val=[], flat=[], test=[])
        for idx, device in enumerate(devices):
            for i in range(19):
                manifest["flat" if i < 16 else "test"].append(
                    dict(path=f"{device}/{i}.jpg", label=idx, device=device))
        report = dict(visual={}, prnu={})
        summary = {"auc": .5, "tpr_at_fpr5": .05, "mean_scale_search_spce": 0.}
        def variants(im, models, seed):
            return {"clean": im, "v22_stage1": im + seed}

        with (patch.object(lab, "load_rgb_u8", return_value=np.zeros((1, 1, 3))),
              patch.object(lab, "center_crop_pad", side_effect=lambda im, h, w: im),
              patch.object(lab, "estimate_fingerprint_from_flats"),
              patch.object(lab, "variants", side_effect=variants),
              patch.object(lab, "_visual_metrics", side_effect=lambda x, y, *args: {"psnr": float(y.mean())}),
              patch.object(lab, "evaluate_corpus_prnu", return_value=summary)):
            lab.evaluate_photos(report, manifest, {}, None, CPU)
        self.assertEqual(report["visual_probe_count"], 81)
        self.assertEqual(report["visual"]["v22_stage1"]["psnr"], 41.)
        self.assertEqual(report["visual_per_device"]["d26"]["v22_stage1"]["psnr"], 80.)
        manifest["train"].append(manifest["test"][0])
        with self.assertRaisesRegex(ValueError, "Repeated image"):
            lab.probe_paths(manifest)

    def test_all_impostors(self):
        rng = np.random.default_rng(17)
        refs = {i: rng.normal(size=(128, 128)) for i in range(5)}
        probes = {i: [rng.integers(0, 256, (128, 128, 3), dtype=np.uint8)] for i in refs}
        result = evaluate_corpus_prnu(refs, probes, crop_hw=(128, 128), all_impostors=True)
        self.assertEqual((result["n_same"], result["n_diff"]), (5, 20))

    def test_adaptive_preprocessing_uses_same_pixels(self):
        data = torch.randint(0, 256, (2, 3, 32, 32), dtype=torch.uint8)
        nets = {"v21": (None, 25), "v22": (None, 25)}
        with patch.object(lab, "_run_ncnn_tiled", side_effect=lambda net, im, **kwargs: im):
            full = lab.patch_variants(data, nets, 999)
            subset = lab.patch_variants(data, {"v22": nets["v22"]}, 999, references=False)
        self.assertEqual(set(subset), {"v22_stage1", "v22_stage1_jpg85", "v22_full_s1s2"})
        for key, pixels in subset.items():
            torch.testing.assert_close(pixels, full[key])
            torch.testing.assert_close(pixels, full[key.replace("v22", "v21")])

    def test_export_rejects_excessive_numeric_drift(self):
        with patch.object(lab, "_ncnn_forward", side_effect=lambda net, x: x + 1.0 / 255):
            with self.assertRaisesRegex(RuntimeError, "parity failed"):
                lab.check_parity(nn.Identity(), None)

    def test_tile_rounding_matches_jni(self):
        x = np.zeros((2, 3, 3), np.uint8)
        with patch("train_lab._ncnn_forward", side_effect=lambda net, tile: np.full_like(tile, 2.5 / 255)):
            result = _run_ncnn_tiled(None, x, core=2, halo=25)
        np.testing.assert_array_equal(result, np.full_like(x, 3))

    def test_ncnn_failure_and_invalid_output(self):
        x = np.ones((3, 8, 8), np.float32)
        net = Mock()
        ex = net.create_extractor.return_value
        for inp, status, output in [(1, 0, x), (0, 1, x), (0, 0, x[:1]), (0, 0, x * np.nan)]:
            ex.input.return_value = inp
            ex.extract.return_value = status, output
            with self.assertRaises(RuntimeError):
                _ncnn_forward(net, x)


if __name__ == "__main__":
    unittest.main()
