#!/usr/bin/env python3
"""生成「复古打字机」按键音（合成，无版权素材依赖）。

要点是一个「咔哒」两拍，而不是一声闷响：
  咔（第 0ms）—— 字锤撞在色带和压纸滚筒上，短、亮、硬（700Hz~8kHz 宽带冲击，
                 1ms 衰减 + 1.9k/2.6k/3.5k 的短金属振铃）
  哒（第 26ms）—— 字锤回弹、键杆落底，比第一拍低一点、钝一点（400~600Hz 的木质肉感
                 + 短促的金属余音）
  第 58ms 还有一声很轻的擒纵小齿，给机械感收尾。
整体只做 140ms，砍掉 220Hz 以下的浑浊低频——手机外放要的是「咔哒」，
不是「咚」。峰值 -6dB，44.1kHz / 16bit / 单声道。

用法：python tools/gen_typewriter_sound.py [输出目录]
"""

import sys
import wave
from pathlib import Path

import numpy as np

SR = 44100
DUR = 0.14
N = int(SR * DUR)
T = np.arange(N) / SR


def fft_shape(x, lo=None, hi=None, order=2):
    """频域高低通，够用且不留相位上的怪味。"""
    X = np.fft.rfft(x)
    f = np.fft.rfftfreq(len(x), 1.0 / SR)
    H = np.ones_like(f)
    if lo:
        H *= 1.0 / (1.0 + (lo / np.maximum(f, 1e-6)) ** (2 * order))
    if hi:
        H *= 1.0 / (1.0 + (f / hi) ** (2 * order))
    return np.fft.irfft(X * H, len(x))


def burst(rng, start, tau, gain, lo, hi, attack=0.0002):
    """落在 start 附近的噪声冲击。"""
    out = np.zeros(N)
    i0 = int(start * SR)
    n = N - i0
    if n <= 0:
        return out
    tt = np.arange(n) / SR
    e = np.exp(-tt / tau) * (1.0 - np.exp(-tt / attack))
    out[i0:] += rng.standard_normal(n) * e * gain
    return fft_shape(out, lo, hi)


def knock(start, f0, f1, tau, gain, harmonic=0.30, glide=0.006, attack=0.0006):
    """滚筒 / 木质外壳的闷响：频率略微下滑，带一点二次谐波。"""
    out = np.zeros(N)
    i0 = int(start * SR)
    n = N - i0
    tt = np.arange(n) / SR
    f = f1 + (f0 - f1) * np.exp(-tt / glide)
    phase = 2 * np.pi * np.cumsum(f) / SR
    e = np.exp(-tt / tau) * (1.0 - np.exp(-tt / attack))
    out[i0:] += (np.sin(phase) + harmonic * np.sin(2.1 * phase)) * e * gain
    return out


def ring(start, modes, tau_scale=1.0, gain=1.0, rng=None):
    """金属件衰减振铃：一组互不成整数比的模态。"""
    out = np.zeros(N)
    i0 = int(start * SR)
    n = N - i0
    tt = np.arange(n) / SR
    for freq, tau, amp in modes:
        ph = rng.uniform(0, 2 * np.pi) if rng is not None else 0.0
        out[i0:] += amp * np.exp(-tt / (tau * tau_scale)) * np.sin(2 * np.pi * freq * tt + ph)
    return out * gain


def rattle(rng, start, dur, gain):
    """机构松旷的细碎噪声尾巴，带随机幅度起伏，避免像白噪音。"""
    out = np.zeros(N)
    i0 = int(start * SR)
    n = min(int(dur * SR), N - i0)
    tt = np.arange(n) / SR
    mod = 0.55 + 0.45 * np.abs(np.sin(2 * np.pi * rng.uniform(40, 90) * tt))
    out[i0:i0 + n] = rng.standard_normal(n) * np.exp(-tt / (dur / 2.5)) * mod * gain
    return fft_shape(out, 900, 5000)


def room(x, wet=0.07, size=0.06):
    """很短的小房间早期反射：给一点空间，但不能把「咔哒」拖糊。"""
    n_ir = int(size * SR)
    ir = np.zeros(n_ir)
    ir[0] = 1.0
    for delay_ms, g in ((2.7, 0.30), (5.9, 0.18), (10.1, 0.10)):
        idx = int(delay_ms / 1000 * SR)
        if idx < n_ir:
            ir[idx] += g
    tail = np.arange(n_ir) / SR
    ir += np.random.default_rng(11).standard_normal(n_ir) * np.exp(-tail / 0.018) * 0.03
    ir = fft_shape(ir, 200, 6500)
    ir *= 0.5
    y = np.fft.irfft(np.fft.rfft(x, N + n_ir - 1) * np.fft.rfft(ir, N + n_ir - 1))[:N]
    return (1 - wet) * x + wet * y * 1.8


def band_share(x, sr=SR):
    S = np.abs(np.fft.rfft(x)) ** 2
    f = np.fft.rfftfreq(len(x), 1.0 / sr)
    bands = ((0, 300), (300, 1200), (1200, 4000), (4000, 9000))
    return np.array([S[(f >= a) & (f < b)].sum() for a, b in bands])


def eq_to_target(x, target, fit_end=0.045, passes=6):
    """按四段能量占比迭代修 EQ，把音色掰到目标配比上。

    只在起音段配比，滤波器作用到整段，尾巴不会被掰弯。
    """
    y = x.copy()
    fit_n = max(int(fit_end * SR), 512)
    edges = (300, 1200, 4000)
    for _ in range(passes):
        share = band_share(y[:fit_n])
        share = share / (share.sum() + 1e-12)
        gain = np.clip((target / (share + 1e-9)) ** 0.5, 0.3, 3.2)
        X = np.fft.rfft(y)
        f = np.fft.rfftfreq(len(y), 1.0 / SR)
        H = np.zeros_like(f)
        masks = [f < edges[0], (f >= edges[0]) & (f < edges[1]),
                 (f >= edges[1]) & (f < edges[2]), f >= edges[2]]
        for g, m in zip(gain, masks):
            H[m] = g
        H = np.convolve(H, np.ones(31) / 31, mode="same")  # 交叉淡化，避免分段台阶
        y = np.fft.irfft(X * H, len(y))
    return y


def make(seed):
    rng = np.random.default_rng(seed)
    out = np.zeros(N)

    # —— 第一拍「咔」：字锤砸在色带和滚筒上，短而亮 ——
    out += burst(rng, 0.0002, 0.0010, 1.00, 700, 8000)
    out += burst(rng, 0.0000, 0.0006, 0.35, 350, 2200)
    out += knock(0.0003, 760, 620, 0.006, 0.22, harmonic=0.25)
    out += ring(
        0.0002,
        [(1880, 0.010, 0.20), (2620, 0.008, 0.16), (3480, 0.006, 0.12),
         (4620, 0.005, 0.09), (5900, 0.004, 0.06)],
        rng=rng,
    )

    # —— 第二拍「哒」：字锤回弹、键杆落底，稍低稍钝 ——
    t2 = 0.026 + rng.uniform(-0.003, 0.003)
    out += burst(rng, t2, 0.0012, 0.58, 400, 5200)
    out += knock(t2 + 0.0003, 520, 400, 0.010, 0.46, harmonic=0.30)
    out += ring(
        t2,
        [(1420, 0.012, 0.10), (2150, 0.009, 0.08), (3050, 0.006, 0.05)],
        rng=rng,
    )

    # —— 收尾：擒纵小齿的一声细响 ——
    t3 = 0.058 + rng.uniform(-0.003, 0.003)
    out += burst(rng, t3, 0.0005, 0.16, 2600, 8000)
    out += ring(t3, [(4300, 0.006, 0.03)], rng=rng)

    out += rattle(rng, 0.004, 0.06, 0.018)

    # 砍掉浑浊低频（手机外放听不出 100Hz，只会显得闷），再补一点老电影的硬
    out = fft_shape(out, 220, 7600)
    out = eq_to_target(out, np.array([0.08, 0.26, 0.46, 0.20]))
    out = np.tanh(1.4 * out / (np.abs(out).max() + 1e-9)) * 0.95
    out = room(out, wet=0.07)

    # 收尾淡出，避免截断爆音；起音只做 3 个采样的收敛，别把冲击的锐头削掉
    fade = int(0.02 * SR)
    out[-fade:] *= np.linspace(1, 0, fade) ** 1.5
    out[:3] *= np.linspace(0, 1, 3)

    out /= np.abs(out).max() + 1e-9
    return out * 0.50  # 峰值 -6dB


def write_wav(path, x):
    data = (np.clip(x, -1, 1) * 32767).astype("<i2")
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(data.tobytes())


if __name__ == "__main__":
    out_dir = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("app/src/main/res/raw")
    for i, seed in enumerate((20260913,), start=1):
        name = "key_typewriter.wav" if i == 1 else f"key_typewriter{i}.wav"
        write_wav(out_dir / name, make(seed))
        print("wrote", out_dir / name)