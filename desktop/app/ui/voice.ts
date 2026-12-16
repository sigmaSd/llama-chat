// Voice input, as Android's "PC" voice (Voice.kt): the microphone records, and a server's speech-to-text model
// writes it down (POST /api/transcribe → Core.transcribe → the server's /audio/transcriptions). Recorded here as
// 16 kHz mono PCM and sent as a WAV, which every whisper server takes. main.ts puts the text in the composer.

/** A WAV file of 16-bit mono samples. */
export function wav(samples: Float32Array, rate: number): Uint8Array {
  const out = new DataView(new ArrayBuffer(44 + samples.length * 2));
  const text = (at: number, s: string) => {
    for (let i = 0; i < s.length; i++) out.setUint8(at + i, s.charCodeAt(i));
  };
  text(0, "RIFF");
  out.setUint32(4, 36 + samples.length * 2, true);
  text(8, "WAVE");
  text(12, "fmt ");
  out.setUint32(16, 16, true);
  out.setUint16(20, 1, true); // PCM
  out.setUint16(22, 1, true); // mono
  out.setUint32(24, rate, true);
  out.setUint32(28, rate * 2, true);
  out.setUint16(32, 2, true);
  out.setUint16(34, 16, true);
  text(36, "data");
  out.setUint32(40, samples.length * 2, true);
  for (let i = 0; i < samples.length; i++) {
    const s = Math.max(-1, Math.min(1, samples[i]));
    out.setInt16(44 + i * 2, s < 0 ? s * 0x8000 : s * 0x7fff, true);
  }
  return new Uint8Array(out.buffer);
}

const RATE = 16_000;

export class Recorder {
  #stream: MediaStream | null = null;
  #context: AudioContext | null = null;
  #chunks: Float32Array[] = [];
  /** How loud it is now, 0 to 1 (the button's ring). */
  onLevel: (level: number) => void = () => {};

  get recording() {
    return this.#stream !== null;
  }

  async start() {
    this.#chunks = [];
    this.#stream = await navigator.mediaDevices.getUserMedia({
      audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true },
    });
    this.#context = new AudioContext({ sampleRate: RATE });
    const source = this.#context.createMediaStreamSource(this.#stream);
    // a ScriptProcessor: an AudioWorklet would need a module of its own for a few lines
    const node = this.#context.createScriptProcessor(4096, 1, 1);
    node.onaudioprocess = (e) => {
      const data = new Float32Array(e.inputBuffer.getChannelData(0));
      this.#chunks.push(data);
      let sum = 0;
      for (const x of data) sum += x * x;
      this.onLevel(Math.min(1, Math.sqrt(sum / data.length) * 8));
    };
    source.connect(node);
    node.connect(this.#context.destination);
  }

  /** Stops, and gives what was said as a WAV (null when nothing was recorded). */
  async stop(): Promise<Uint8Array | null> {
    for (const t of this.#stream?.getTracks() ?? []) t.stop();
    this.#stream = null;
    const rate = this.#context?.sampleRate ?? RATE;
    await this.#context?.close();
    this.#context = null;
    this.onLevel(0);
    const n = this.#chunks.reduce((s, c) => s + c.length, 0);
    if (n < rate / 4) return null; // under a quarter of a second: a slip
    const all = new Float32Array(n);
    let at = 0;
    for (const c of this.#chunks) {
      all.set(c, at);
      at += c.length;
    }
    this.#chunks = [];
    return wav(all, rate);
  }
}
