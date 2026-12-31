"""Host-only regression for raw50.cpp. Requires Python, NumPy and a C++17 compiler.

On Windows set ANDROID_NDK_HOME to use the NDK's clang and ld.lld for a
small host DLL without an MSVC installation. Optionally pass the directory
of private R22 oc08/oc09 diagnostic samples. No device access is needed.
"""
import argparse
import ctypes as ct
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory

import numpy as np

SOURCE = Path(__file__).resolve().parents[3] / "app/src/main/cpp"
BRIDGE = r"""
#define RAW50_HOST_TEST
#include "raw50.cpp"
#ifdef _WIN32
#define EXPORTED extern "C" __declspec(dllexport)
extern "C" int _fltused = 0;
#else
#define EXPORTED extern "C"
#endif

EXPORTED int run(uint16_t *data, const uint16_t *second, uint16_t *work, int height, int iso, int mode) {
    int n = 0;
    for (int i = 0; i < height; i += block) {
        auto p = data + i*w;
        if (mode == 0) reorder(p);
        if (mode == 1) n += merge(p, second + i*w, iso);
        if (mode == 2) reconstruct(p, work, i, iso, height);
    }
    return n;
}
"""


def compile_helper(folder):
    source = folder / "bridge.cpp"
    source.write_text(BRIDGE, encoding="ascii")
    args = ["-std=c++17", "-O2", "-I", str(SOURCE)]
    if os.name == "nt":
        tools = Path(os.environ["ANDROID_NDK_HOME"]) / "toolchains/llvm/prebuilt/windows-x86_64/bin"
        subprocess.run([tools / "clang++.exe", "--target=x86_64-pc-windows-msvc", *args,
                        "-ffreestanding", "-fno-rtti", "-fno-exceptions", "-c", source,
                        "-o", "bridge.obj"], cwd=folder, check=True)
        subprocess.run([tools / "ld.lld.exe", "-flavor", "link", "/dll", "/noentry", "/nodefaultlib",
                        "/out:raw50.dll", "bridge.obj"], cwd=folder, check=True)
        return folder / "raw50.dll"
    subprocess.run([os.environ.get("CXX", "c++"), *args, "-fPIC", "-shared", source,
                    "-o", "raw50.so"], cwd=folder, check=True)
    return folder / "raw50.so"


def engine(binary):
    native = ct.CDLL(str(binary))
    native.run.argtypes = [ct.c_void_p] * 3 + [ct.c_int] * 3
    native.run.restype = ct.c_int

    def call(frame, mode, second=None, iso=1171):
        h, w = frame.shape
        assert h % 16 == w % 4 == 0 and w <= 8192
        data = np.ascontiguousarray(np.tile(frame, (1, (8192+w-1)//w))[:, :8192], dtype=np.uint16)
        other = None
        if second is not None:
            assert second.shape == frame.shape
            other = np.ascontiguousarray(np.tile(second, (1, (8192+w-1)//w))[:, :8192], dtype=np.uint16)
        assert mode != 1 or other is not None
        work = np.zeros((24, 8192), dtype=np.uint16)
        n = native.run(data.ctypes.data, other.ctypes.data if other is not None else None,
                       work.ctypes.data, h, iso, mode)
        return data[:, :w].astype(np.int32), n

    return native, call

def r22_permute(frame):
    h, w = frame.shape
    quad = frame.reshape(h//4, 4, w//4, 4)
    return quad[:, [0, 2, 1, 3], :, :][:, :, :, [0, 2, 1, 3]].reshape(h, w)


def r22_merge(first, second, iso):
    """Reference for the prior 16x16 motion gate, used only for real-sample comparisons."""
    h, w = first.shape
    a, b = [z.reshape(h//16, 16, w//16, 16).transpose(0, 2, 1, 3) for z in (first, second)]
    delta = (a - b).reshape(h//16, w//16, 4, 4, 4, 4).sum((3, 5))
    floor = 15 if iso >= 3200 else 9 if iso >= 800 else 5
    tol = floor + np.clip((a.sum((2, 3)) // 256 - 64) // 12, 0, 32)
    ok = (np.abs(delta.sum((2, 3))) <= 72 * tol) & (np.abs(delta).sum((2, 3)) <= 128 * tol)
    use = ok[:, :, None, None] & (a < 1000) & (b < 1000) & (np.abs(a-b) <= 3 * tol[:, :, None, None])
    return np.where(use, (a+b+1)//2, a).transpose(0, 2, 1, 3).reshape(h, w)


def mosaic(rgb, reverse=False):
    y, x = np.indices(rgb.shape[:2])
    channels = [2, 1, 1, 0] if reverse else [0, 1, 1, 2]
    # Sample continuous, co-registered reference planes with Quad Bayer and Bayer.
    return [np.take_along_axis(rgb, np.take(channels, (x//k)%2 + 2*((y//k)%2))[:, :, None],
                               axis=-1)[:, :, 0] for k in (2, 1)]


def check_synthetic(call):
    rng = np.random.default_rng(22)
    x = rng.integers(0, 1024, (64, 8192), dtype=np.int32)
    original = call(x, 0)[0]
    assert np.array_equal(original, r22_permute(x))
    assert np.array_equal(call(original, 0)[0], x)
    rgb_quad = np.array([[106, 106, 311, 311], [106, 106, 311, 311],
                         [317, 317, 709, 709], [317, 317, 709, 709]])
    solid = np.tile(rgb_quad, (8, 2048))
    assert np.array_equal(call(solid, 2)[0], r22_permute(solid))  # Includes borders, Gr != Gb.
    assert np.array_equal(call(x, 2)[0].T[::-1, ::-1], call(x[::-1, ::-1], 2)[0].T)

    # Rejected motion remains unchanged in sensor coordinates, even if colour
    # changes cancel. Saturated highlights must never be averaged.
    first = np.full((32, 8192), 290)
    second = first + 4
    second[:4, :4] += [[180, 180, -180, -180]] * 4
    second[-4:, -4:] += 170
    first[4, 4] = second[4, 4] = 1023
    second[4, 4] = 1004
    merged, n = call(first, 1, second)
    assert n == np.count_nonzero(merged != first)
    assert np.all(merged[:4, :4] == 290) and np.all(merged[-4:, -4:] == 290)
    assert merged[4, 4] == 1023 and merged[8, 8] == 292
    clean = np.full((64, 8192), 164)
    noisy = [np.rint(clean + rng.normal(0, 12, clean.shape)) for _ in range(2)]
    merged = call(noisy[0], 1, noisy[1])[0]
    enhanced = call(merged, 2)[0]
    assert np.std(merged) < .76 * np.std(noisy[0])
    assert np.std(enhanced) < np.std(merged) and abs(enhanced.mean() - 164) < .15

    y, x = np.indices((256, 256))
    ramp = np.stack([x+y+128, 2*x+y+90, x+2*y+161], axis=-1)
    edge = np.rint((.5 + .5*np.tanh((x+.27*y-128)/.81))[:, :, None]*[300, 640, 420] + 80)
    fine = np.rint((np.sin(.75*x+.10*y)*210+250)[:, :, None]*[.8, 1.8, 1.1]+64)
    for reverse in (False, True):
        native, target = mosaic(ramp, reverse)
        result = call(native, 2, iso=120)[0]
        assert np.array_equal(result[4:-4, 4:-4], target[4:-4, 4:-4])  # Includes stripe seams.
        for name, scene in [("edge", edge), ("fine lines", fine)]:
            native, target = mosaic(scene, reverse)
            old = r22_permute(native)
            result = call(native, 2, iso=120)[0]
            err = [np.sqrt(np.mean(((v-target)[6:-6, 6:-6])**2)) for v in (old, result)]
            print("BGGR" if reverse else "RGGB", name, "RMSE %.2f -> %.2f" % tuple(err))
            assert err[1] < .60 * err[0]


def check_samples(call, path):
    for group in ("oc08", "oc09"):
        for lens, iso in (("main", 1171), ("tele", 6400)):
            tag = group + "-" + lens
            frames = [np.fromfile(path / f"{tag}-{k}.dat", dtype="<u2") for k in (0, 1)]
            assert all(z.size == 4194304 for z in frames)
            first, second = [z[-1024**2:].reshape(1024, 1024).astype(np.int32) for z in frames]
            merged, _ = call(first, 1, second, iso)
            mask = first != merged
            assert np.all(np.abs(2*merged[mask] - first[mask] - second[mask]) <= 1)
            assert .80 < mask.mean() < 1
            old = r22_permute(r22_merge(first, second, iso))
            result = call(merged, 2, iso=iso)[0]
            # This measures local green-phase disagreement, including scene texture.
            green = [np.std(z[1::2, ::2] - z[::2, 1::2]) for z in (old, result)]
            print(tag, "green phase difference SD %.2f -> %.2f" % tuple(green))
            assert green[1] < .80 * green[0]
            assert abs(result.mean() - old.mean()) < 1.0
            assert result.min() >= 0 and result.max() <= 1023


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--samples", type=Path)
    args = parser.parse_args()
    with TemporaryDirectory() as directory:
        library, run = engine(compile_helper(Path(directory)))
        try:
            check_synthetic(run)
            if args.samples:
                check_samples(run, args.samples)
        finally:
            if os.name == "nt":
                import _ctypes
                _ctypes.FreeLibrary(library._handle)
    print("Raw50 native tests passed")
