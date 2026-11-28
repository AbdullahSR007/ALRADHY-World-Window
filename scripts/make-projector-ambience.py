"""Generate three original, periodic mono ambience samples with the standard library."""
from array import array
from math import exp, pi, sin
from pathlib import Path
import random
import wave

RATE = 24000
SECONDS = 16
LENGTH = RATE * SECONDS
OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/res/raw"

def lowpass(data, frequency):
    alpha = 1 - exp(-2 * pi * frequency / RATE)
    state = 0
    for value in data:
        state += alpha * (value - state)
    result = []
    for value in data:
        state += alpha * (value - state)
        result.append(state)
    return result

def generate(kind, seed):
    rng = random.Random(seed)
    noise = [rng.uniform(-1, 1) for _ in range(LENGTH)]
    low, middle, high = (lowpass(noise, f) for f in (100, 600, 2900))
    output = array("h")
    for i in range(LENGTH):
        phase = 2 * pi * i / LENGTH
        l, m, h = low[i], middle[i], high[i]
        if kind == "rain":
            value = 0.32 * (h - m) + 0.12 * m + 0.05 * l
        elif kind == "surf":
            swell = (0.52 + 0.43 * sin(3 * phase + 0.3 * sin(phase))) ** 2
            value = swell * (0.9 * l + 0.3 * m + 0.16 * h)
        else:
            breeze = 0.62 + 0.27 * sin(2 * phase + 0.7 * sin(phase))
            value = breeze * (0.8 * l + 0.25 * m - 0.07 * h)
        output.append(round(max(-1, min(1, value)) * 32767))
    with wave.open(str(OUTPUT / ("projector_" + kind + ".wav")), "wb") as file:
        file.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        file.writeframes(output.tobytes())

for source, seed in (("rain", 700), ("surf", 710), ("wind", 730)):
    generate(source, seed)
