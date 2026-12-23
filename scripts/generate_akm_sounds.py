import math, os, random, struct, wave
R = 44100
OUT = "app/src/main/res/raw"

def save(name, data):
    path = f"{OUT}/{name}.wav"
    if os.path.exists(path): return  # keeps your own recordings
    with wave.open(path, "wb") as w:
        w.setnchannels(1); w.setsampwidth(2); w.setframerate(R)
        w.writeframes(b"".join(struct.pack("<h", int(max(-1, min(1, s)) * 32000)) for s in data))

def shot():
    out, a, b = [], 0.0, 0.0
    for i in range(int(R * 0.35)):
        t = i / R
        n = random.uniform(-1, 1)
        a += 0.3 * (n - a); b += 0.1 * (n - b)
        s = math.sin(2 * math.pi * 110 * t) * math.exp(-t * 25) * 0.7
        s += (a - b) * math.exp(-t * 30) * 1.8
        if 0.045 < t < 0.06: s += math.sin(2 * math.pi * 3200 * t) * 0.2
        if i > R * 0.09: s += out[i - int(R * 0.09)] * 0.25
        out.append(s)
    return out

def clicks(length, times):
    out = [0.0] * int(R * length)
    for at in times:
        for i in range(int(R * 0.05)):
            out[int(at * R) + i] += (random.uniform(-1, 1) * 0.6 + math.sin(i * 0.3) * 0.4) * math.exp(-i / R * 90)
    return out

os.makedirs(OUT, exist_ok=True)
save("akm_shot", shot())
save("akm_empty", clicks(0.1, [0]))
save("akm_reload", clicks(2.2, [0.2, 1.3, 1.75, 1.95]))
