#!/usr/bin/env python3
"""Writes whisper-mel.json: the expected log-mel of a fixed signal, from a numpy transcription of openai/whisper audio.py (log_mel_spectrogram) and of
librosa.filters.mel (Slaney scale and norm). The reference packages themselves (torch, librosa) are not installed in the build container, so this file is the
independent check: a second implementation, in another language, of the same published algorithm. Run: python3 gen_whisper_mel.py > whisper-mel.json"""
import json, math
import numpy as np

SR, N_FFT, HOP, N_MELS = 16000, 400, 160, 80
N_SAMPLES = 30 * SR
N_FRAMES = N_SAMPLES // HOP

def signal(n):
    i = np.arange(n, dtype=np.float64)
    return 0.5 * np.sin(2 * math.pi * 440.0 * i / SR) + 0.25 * np.sin(2 * math.pi * 1234.5 * i / SR) + 0.1 * np.sin(2 * math.pi * 3000.0 * i / SR * (1 + i / (2 * n)))

def hz_to_mel(f):
    f = np.asarray(f, dtype=np.float64)
    f_sp = 200.0 / 3
    mel = f / f_sp
    min_log_hz = 1000.0
    min_log_mel = min_log_hz / f_sp
    logstep = math.log(6.4) / 27.0
    return np.where(f >= min_log_hz, min_log_mel + np.log(np.maximum(f, 1e-9) / min_log_hz) / logstep, mel)

def mel_to_hz(m):
    m = np.asarray(m, dtype=np.float64)
    f_sp = 200.0 / 3
    min_log_hz = 1000.0
    min_log_mel = min_log_hz / f_sp
    logstep = math.log(6.4) / 27.0
    return np.where(m >= min_log_mel, min_log_hz * np.exp(logstep * (m - min_log_mel)), f_sp * m)

def mel_filters():
    mel_f = mel_to_hz(np.linspace(hz_to_mel(0.0), hz_to_mel(SR / 2), N_MELS + 2))
    fft = np.linspace(0, SR / 2, 1 + N_FFT // 2)
    fdiff = np.diff(mel_f)
    ramps = np.subtract.outer(mel_f, fft)
    w = np.zeros((N_MELS, 1 + N_FFT // 2))
    for i in range(N_MELS):
        lower = -ramps[i] / fdiff[i]
        upper = ramps[i + 2] / fdiff[i + 1]
        w[i] = np.maximum(0, np.minimum(lower, upper))
    enorm = 2.0 / (mel_f[2:N_MELS + 2] - mel_f[:N_MELS])
    return w * enorm[:, None]

def log_mel(audio):
    a = np.zeros(N_SAMPLES)
    a[:min(len(audio), N_SAMPLES)] = audio[:N_SAMPLES]
    pad = np.concatenate([a[1:N_FFT // 2 + 1][::-1], a, a[-N_FFT // 2 - 1:-1][::-1]])  # reflect, centre=True
    window = np.hanning(N_FFT + 1)[:-1]  # periodic Hann, torch.hann_window
    frames = np.stack([pad[t * HOP:t * HOP + N_FFT] * window for t in range(N_FRAMES + 1)])
    mag = np.abs(np.fft.rfft(frames, axis=1)) ** 2
    mag = mag[:-1].T
    mel = mel_filters() @ mag
    log = np.log10(np.maximum(mel, 1e-10))
    log = np.maximum(log, log.max() - 8.0)
    return (log + 4.0) / 4.0

LEN = 3200
out = log_mel(signal(LEN))
filters = mel_filters()
print(json.dumps({
    "note": "from gen_whisper_mel.py; signal(n) = 0.5 sin(440) + 0.25 sin(1234.5) + 0.1 chirp(3000), 3200 samples",
    "samples": LEN,
    "frames": 24,
    "mel": [[round(float(v), 7) for v in row[:24]] for row in out],
    "tailValue": round(float(out[0, -1]), 7),
    "tailEqualEverywhere": bool(np.all(np.abs(out[:, 100:] - out[0, -1]) < 1e-9)),
    "filterRows": {str(i): [round(float(v), 8) for v in filters[i]] for i in (0, 1, 40, 79)},
}))
